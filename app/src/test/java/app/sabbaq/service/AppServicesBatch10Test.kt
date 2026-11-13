package app.sabbaq.service

import app.sabbaq.fleet.ApkUpdater
import app.sabbaq.fleet.BubbleLanguage
import app.sabbaq.fleet.KeepAlive
import app.sabbaq.fleet.SingleRun
import app.sabbaq.service.maps.KeyedMemo
import app.sabbaq.service.zones.CacheMerge
import app.sabbaq.service.zones.DriverLocationTracker
import app.sabbaq.service.zones.LatestWriter
import app.sabbaq.service.zones.LoadOnce
import app.sabbaq.telemetry.TelemetryQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The app-service items of the batch-10 review (S1–S16); each test fails on the code before its fix. */
class AppServicesBatch10Test {
    /** S1: what a writer stored while the cache was loading survives the load; a burst of stores writes once. */
    @Test fun s1_the_address_cache_load_keeps_what_was_stored_and_writes_off_thread() {
        val disk = JsonObject(mapOf("a" to JsonPrimitive(1), "b" to JsonPrimitive(2)))
        val memory = JsonObject(mapOf("b" to JsonPrimitive(3), "c" to JsonPrimitive(4)))
        val merged = CacheMerge.loaded(disk, memory, 10)
        assertEquals(setOf("a", "b", "c"), merged.keys)
        assertEquals(JsonPrimitive(3), merged["b"])
        assertEquals(listOf("b", "c"), CacheMerge.loaded(disk, memory, 2).keys.toList())

        val queued = ArrayList<Runnable>()
        val written = ArrayList<Int>()
        val writer = LatestWriter<Int>({ queued += it }) { written += it }
        writer.submit(1); writer.submit(2); writer.submit(3)
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertEquals(listOf(3), written)
        writer.submit(4)
        assertEquals(1, queued.size)
        val refusing = LatestWriter<Int>({ error("closed") }) { written += it }
        refusing.submit(5)
        refusing.submit(6) // a refused run does not leave the writer stuck
        assertEquals(listOf(3), written)
    }

    /** S4: a second update while one runs answers at once and never runs beside it. */
    @Test fun s4_one_update_at_a_time() = runBlocking {
        val single = SingleRun()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        val first = async { single.run(busy = "busy") { runs.incrementAndGet(); gate.await(); "done" } }
        while (runs.get() == 0) yield()
        assertTrue(single.busy)
        assertEquals("busy", single.run(busy = "busy") { runs.incrementAndGet(); "second" })
        gate.complete(Unit)
        assertEquals("done", first.await())
        assertEquals(1, runs.get())
        assertEquals("again", single.run(busy = "busy") { "again" })
    }

    /** S5: an unreachable server inside the paid period keeps monitoring on; only its end pauses it. */
    @Test fun s5_an_unreachable_server_never_pauses_a_paying_driver() {
        val now = 1_000_000L
        assertEquals(KeeperLicense.Action.RUN, KeeperLicense.unconfirmed(null, now + 60_000, now))
        assertEquals(KeeperLicense.Action.PAUSE, KeeperLicense.unconfirmed(null, now - 1, now))
        assertEquals(KeeperLicense.Action.PAUSE, KeeperLicense.unconfirmed(null, 0L, now))
        assertEquals(KeeperLicense.Action.STOP, KeeperLicense.unconfirmed(false, now + 60_000, now))
        assertEquals(KeeperLicense.Action.RUN, KeeperLicense.unconfirmed(true, 0L, now))
    }

    /** S6: a provider switched off at connect is registered too, so location starts when it is turned on. */
    @Test fun s6_location_providers_are_registered_on_or_off() {
        assertEquals(listOf("network", "gps", "passive"), DriverLocationTracker.providersToWatch(listOf("passive", "gps", "network", "fused")))
        assertEquals(listOf("gps"), DriverLocationTracker.providersToWatch(listOf("gps")))
    }

    /** S8: a clock set back neither stalls the uploads nor drops the events stamped ahead of it. */
    @Test fun s8_a_clock_set_back_does_not_stall_telemetry() {
        val now = 10_000_000_000L
        assertTrue(TelemetryQueue.retryDue(now - 1, now))
        assertFalse("inside the backoff", TelemetryQueue.retryDue(now + 60_000, now))
        assertTrue("further ahead than any backoff: the clock went back", TelemetryQueue.retryDue(now + 3 * 60 * 60_000L, now))
        assertTrue("stamped an hour ahead", TelemetryQueue.kept(now + 60 * 60_000L, now))
        assertTrue(TelemetryQueue.kept(now - 60_000, now))
        assertFalse(TelemetryQueue.kept(now - TelemetryQueue.RETENTION_MS - 1, now))
    }

    /** S9: the city is computed again only when the position or the city list changes. */
    @Test fun s9_the_city_is_remembered_between_settings_merges() {
        val memo = KeyedMemo<Pair<Double, Double>, String?>()
        var reads = 0
        repeat(5) { memo.get(24.7 to 46.7) { reads++; "riyadh" } }
        assertEquals(1, reads)
        assertEquals("jeddah", memo.get(21.5 to 39.2) { reads++; "jeddah" })
        memo.clear()
        memo.get(21.5 to 39.2) { reads++; "jeddah" }
        assertEquals(3, reads)
    }

    /** S10: the watchdog finding the service running clears the restart backoff. */
    @Test fun s10_a_running_service_clears_the_restart_backoff() {
        assertEquals(KeepAlive.WatchdogStep.RESET_RETRIES, KeepAlive.watchdogStep(true))
        assertEquals(KeepAlive.WatchdogStep.RESTART, KeepAlive.watchdogStep(false))
    }

    /** S11: the count of zones waiting is atomic. */
    @Test fun s11_zones_waiting_is_atomic() {
        val type = Class.forName("app.sabbaq.service.zones.ZoneWarmer", false, javaClass.classLoader).getDeclaredField("zonesWaiting").type
        assertEquals(AtomicInteger::class.java, type)
    }

    /** S12: a second reader waits for the one read instead of seeing nothing. */
    @Test fun s12_the_stored_city_file_is_read_once_and_every_reader_waits_for_it() {
        val once = LoadOnce<String>()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        var loads = 0
        val first = Thread { once.get { loads++; inside.countDown(); release.await(5, TimeUnit.SECONDS); "names" } }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        var second: String? = "unset"
        val reader = Thread { second = once.get { loads++; "again" } }.apply { start() }
        Thread.sleep(100)
        release.countDown()
        first.join(5_000); reader.join(5_000)
        assertEquals("names", second)
        assertEquals(1, loads)
        once.set("downloaded")
        assertEquals("downloaded", once.get { "never" })
    }

    /** S13: SCREEN_ON then USER_PRESENT checks the licence once. */
    @Test fun s13_waking_the_screen_checks_once() {
        assertTrue(KeeperLicense.screenCheckDue(running = false, lastAtMs = 0L, nowMs = 5_000L))
        assertFalse("a check runs", KeeperLicense.screenCheckDue(running = true, lastAtMs = 0L, nowMs = 5_000L))
        assertFalse("USER_PRESENT right after SCREEN_ON", KeeperLicense.screenCheckDue(false, 5_000L, 5_400L))
        assertTrue(KeeperLicense.screenCheckDue(false, 5_000L, 5_000L + KeeperLicense.SCREEN_CHECK_GAP_MS))
    }

    /** S14: a nudge Android could not show is reported as blocked, with a reason the server accepts. */
    @Test fun s14_a_nudge_with_notifications_off_is_reported_as_blocked() {
        assertEquals("kill_nudge", KeepAlive.nudgeReason(true))
        assertEquals("kill_nudge_blocked", KeepAlive.nudgeReason(false))
        assertTrue(Regex("^[a-z0-9_.:-]{1,48}$").matches(KeepAlive.nudgeReason(false)))
        assertTrue(app.sabbaq.admin.AdminDiagnostics.reasonLabel("PAUSED", "kill_nudge_blocked") != "kill_nudge_blocked")
    }

    /** S15: a language change redraws the floating control. */
    @Test fun s15_the_floating_control_follows_the_language() {
        assertTrue(BubbleLanguage.rebuild(builtArabic = true, nowArabic = false))
        assertFalse(BubbleLanguage.rebuild(builtArabic = true, nowArabic = true))
        assertFalse("not drawn yet", BubbleLanguage.rebuild(builtArabic = null, nowArabic = false))
    }

    /** S16: once the new version runs, the APKs it came from are removed; a newer download stays. */
    @Test fun s16_old_update_files_are_removed() {
        assertEquals(listOf("sabbaq-100.apk", "sabbaq-90.apk", "partial.tmp"),
            ApkUpdater.staleFiles(listOf("sabbaq-100.apk", "sabbaq-90.apk", "sabbaq-120.apk", "partial.tmp"), 100L))
    }
}
