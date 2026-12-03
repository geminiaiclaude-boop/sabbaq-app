package app.sabbaq.service

import app.sabbaq.service.engine.HostGate
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The services review (2026-11-20, review\verified_services.md); each test fails on the code before its fix. */
class ServicesReviewTest {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$path").replace("\r\n", "\n")
    private val host by lazy { src("service/engine/EngineHost.kt") }
    private fun body(source: String, signature: String) = source.substringAfter(signature).substringBefore("\n    }\n")

    /** #1: a host command that acts (tap, refresh, launch…) re-checks the gate; a package timer firing after a stop is dropped. */
    @Test fun s01_host_commands_recheck_the_gate() {
        for (c in listOf("tap", "refresh", "launch", "global", "directions", "trip_mode")) {
            assertFalse(c, HostGate.mayRun(c, allowed = false))
            assertTrue(c, HostGate.mayRun(c, allowed = true))
        }
        for (c in listOf("report", "telemetry", "forget", "cancel"))
            assertTrue("a report or a letting go still runs: $c", HostGate.mayRun(c, allowed = false))
        // Audit 10 UPG-03: a read, a timer, a zone question or a new watch waits for the gate too; ending a watch does not.
        for (c in listOf("read", "timer", "zones", "watch"))
            assertFalse("refused with the gate closed: $c", HostGate.mayRun(c, allowed = false))
        assertTrue(HostGate.mayRun("watch", allowed = false, endsWatch = true))
        assertEquals("reset", (HostGate.refusal("timer", "x")!!["e"] as JsonPrimitive).content)
        assertEquals("reset", (HostGate.refusal("zones", "z")!!["e"] as JsonPrimitive).content)
        assertEquals("no unreadable-screen report while stopped", "reset", (HostGate.refusal("read", "r1")!!["e"] as JsonPrimitive).content)
        val tapped = HostGate.refusal("tap", "t1")!!
        assertEquals("tapped", (tapped["e"] as JsonPrimitive).content)
        assertEquals("t1", (tapped["id"] as JsonPrimitive).content)
        assertEquals("not_dispatched:gate", (tapped["method"] as JsonPrimitive).content)
        assertEquals("false", (HostGate.refusal("refresh", "r")!!["ok"] as JsonPrimitive).content)
        assertNull(HostGate.refusal("global", "g"))
        assertFalse(HostGate.timerFires(allowed = false))
        val command = host.substringAfter("internal fun EngineHost.hostCommand(").substringBefore("\n}\n")
        assertTrue("the check runs before any command", command.indexOf("HostGate.mayRun(c.s(\"c\"), allowed(), endsWatch)") in 0 until command.indexOf("\"read\" ->"))
        assertTrue("HostGate.timerFires(allowed())" in command)
        assertTrue("clearHostTimers()" in command)
    }

    /** #2: a package plan that asks for a reread past the policy's list or a hold out of bounds is bounded; posts are guarded. */
    @Test fun s02_a_remote_plan_cannot_overflow_the_reread_list() {
        assertFalse("rereads == delays.size threw IndexOutOfBounds", app.sabbaq.service.engine.RemotePlan.reread(true, { true }, 3, 3))
        assertTrue(app.sabbaq.service.engine.RemotePlan.reread(true, { false }, 2, 3))
        assertFalse(app.sabbaq.service.engine.RemotePlan.reread(null, { true }, 0, 0))
        assertTrue("the phone's own plan without a package plan", app.sabbaq.service.engine.RemotePlan.reread(null, { true }, 0, 3))
        assertEquals(600L, app.sabbaq.service.engine.RemotePlan.hold(60_000L, 0L))
        assertEquals(0L, app.sabbaq.service.engine.RemotePlan.hold(-5L, 120L))
        assertEquals(120L, app.sabbaq.service.engine.RemotePlan.hold(null, 120L))
        val finish = body(host, "private fun finishBookedRead(")
        assertTrue("RemotePlan.reread(" in finish && "RemotePlan.hold(" in finish)
        assertFalse("main.postDelayed({ if (allowed()" in finish)
        assertTrue("postSafe(\"booked\")" in body(host, "private fun runBookedRead("))
        assertTrue("EnginePolicyRepository.readerFailed(e)" in body(host, "private fun safe("))
    }

    /** #3: every built-in read off the booked path counts a throw against the live policy (readerFailed), with its path. */
    @Test fun s03_every_reader_path_feeds_the_policy_fallback() {
        val safeRead = body(host, "internal fun <T> safeRead(")
        assertTrue("EnginePolicyRepository.readerFailed(e)" in safeRead && "reader_throw:\$path" in safeRead)
        assertTrue("return safeRead(path, builtIn)" in body(host, "private fun readScreen("))
        for (path in listOf("subtree", "root", "delay", "retry", "late")) assertTrue(path, "path = \"$path\"" in host)
        assertTrue("safeRead(\"follow_up\")" in host && "safeRead(\"aim\")" in host)
    }

    /** #4: the offer flow and the frame times run on the elapsed clock; the wall clock is left in the host event only. */
    @Test fun s04_the_offer_flow_ignores_wall_clock_corrections() {
        assertTrue("OfferFlow({ SystemClock.elapsedRealtime() }" in host)
        assertEquals("only the package's event time stays wall time", 1, Regex("System\\.currentTimeMillis\\(\\)").findAll(host).count())
        assertTrue("put(\"t\", System.currentTimeMillis())" in host)
    }

    /** #5: samples are taken of the window the cycle reads, not the active window (the keyguard over the lock screen). */
    @Test fun s05_samples_follow_the_window_the_cycle_reads() {
        val service = src("service/SabbaqA11yService.kt")
        assertTrue("host.sampleRoot(confirmation)" in service)
        assertFalse("runCatching { rootInActiveWindow }.getOrNull()?.let { root ->" in service)
        assertTrue("sampleActiveWindow(\"offer_disappeared\", confirmation = true)" in service)
        assertTrue("rideAppRoot(cfg)?.first else null) ?: activeOrFrontRideRoot(cfg)" in body(host, "fun sampleRoot("))
    }

    /** #6: the late capture reads through the live package and the screen profiles, not the bare Jeeny reader. */
    @Test fun s06_late_capture_uses_the_profiles() {
        val late = body(host, "private fun lateCapture(")
        assertTrue("readScreen(RideApp.JEENY, root" in late && "collectAddresses = true" in late && "appVersion = profileVersion(" in late)
        assertFalse("JeenyScreenReader(" in late)
    }

    /** #8: the fallback screen is the display's own height; doubled, points below the screen counted as visible. */
    @Test fun s08_the_fallback_screen_is_not_doubled() {
        val bounds = body(host, "internal fun screenBounds(")
        assertFalse("heightPixels * 2" in host)
        assertTrue("displayMetrics.let { app.sabbaq.core.Bounds(0, 0, it.widthPixels, it.heightPixels) }" in bounds)
    }

    /** #10: a notification accept is proven only by a new Jeeny trip: no trip before, posted after the send, Jeeny's screen. */
    @Test fun s10_only_a_new_jeeny_trip_proves_a_notification_accept() {
        val titles = NotificationProof.titles(listOf("الرحلة الحالية"))
        assertTrue(NotificationProof.byNotification("Current Ride", 2_000L, 1_000L, tripBefore = false, titles))
        assertTrue("the policy's localized title", NotificationProof.byNotification("الرحلة الحالية", 2_000L, 1_000L, false, titles))
        assertFalse("a trip already showing re-posts its notification", NotificationProof.byNotification("Current Ride", 2_000L, 1_000L, tripBefore = true, titles))
        assertFalse("posted before the accept", NotificationProof.byNotification("Current Ride", 900L, 1_000L, false, titles))
        assertFalse("another title", NotificationProof.byNotification("Ride request", 2_000L, 1_000L, false, titles))
        assertTrue(NotificationProof.byTripScreen(app.sabbaq.core.engine.RideApp.JEENY, tripBefore = false))
        assertFalse("Bolt's trip screen", NotificationProof.byTripScreen(app.sabbaq.core.engine.RideApp.BOLT, false))
        assertFalse("the package said no app", NotificationProof.byTripScreen(null, false))
        assertFalse(NotificationProof.byTripScreen(app.sabbaq.core.engine.RideApp.JEENY, tripBefore = true))
        val service = src("service/SabbaqA11yService.kt")
        assertFalse("NotificationAccepts.confirm(\"trip_screen\")" in service)
        assertTrue("NotificationAccepts.tripScreen(app)" in service)
        val notif = src("service/SabbaqNotificationService.kt")
        assertTrue("NotificationAccepts.tripNotification(titleOf(notification), sbn.postTime" in notif)
        assertTrue("NotificationAccepts.sent(now, ride.price, wall, tripShowing)" in notif)
        assertTrue("private fun confirm(how: String)" in src("service/NotificationAccepts.kt"))
    }

    /** #11: a removed offer notification releases its claim; the next offer with the same fare under its key is decided. */
    @Test fun s11_a_removed_notification_releases_its_claim() {
        val keys = SabbaqNotificationService.Companion.ActedKeys()
        assertTrue(keys.claim("k1|12.0|5", 1_000L))
        assertFalse("a re-post is still deduplicated", keys.claim("k1|12.0|5", 2_000L))
        keys.claim("k10|12.0|5", 2_000L)
        keys.release("k1")
        assertTrue("old: false for 2 minutes", keys.claim("k1|12.0|5", 3_000L))
        assertFalse("another key's claim stays", keys.claim("k10|12.0|5", 3_000L))
        assertTrue("override fun onNotificationRemoved(" in src("service/SabbaqNotificationService.kt"))
    }

    /** #12: a lost listener asks for a rebind, traces the loss and its return, and the keeper re-asks every minute. */
    @Test fun s12_a_lost_notification_listener_is_rebound() {
        val notif = src("service/SabbaqNotificationService.kt")
        val lost = body(notif, "override fun onListenerDisconnected()")
        assertTrue("requestRebind(" in lost && "notif_listener_lost" in lost)
        assertTrue("notif_listener_back" in body(notif, "override fun onListenerConnected()"))
        assertTrue("SabbaqNotificationService.rebindIfLost(this@KeeperService)" in src("service/KeeperService.kt"))
    }

    /** #14: a root shell lost to a timeout or a dead process is opened again after 1, 5, then 30 minutes, and traced. */
    @Test fun s14_a_lost_root_shell_reopens_after_a_backoff() {
        val b = app.sabbaq.service.engine.RootBackoff
        assertFalse(b.due(0, Long.MAX_VALUE))
        assertFalse(b.due(1, 59_000L)); assertTrue(b.due(1, 60_000L))
        assertFalse(b.due(2, 4 * 60_000L)); assertTrue(b.due(2, 5 * 60_000L))
        assertFalse(b.due(5, 29 * 60_000L)); assertTrue(b.due(5, 30 * 60_000L))
        val shell = src("service/engine/RootShell.kt")
        val lost = body(shell, "private fun lost(why: String)")
        assertTrue("checked = false" in lost && "root_shell_lost:\$why" in lost)
        assertTrue("root_shell_back" in shell)
        assertFalse("old: one timeout closed it for good", "close(); rooted = false" in shell)
        assertTrue("RootBackoff.due(losses, SystemClock.elapsedRealtime() - lostAtMs)) checkAsync()" in shell)
    }

    /** #15: a throw in one step of the keeper's minute loop is traced and the loop goes on. */
    @Test fun s15_the_keeper_loop_survives_a_throwing_step() = kotlinx.coroutines.runBlocking {
        val errors = ArrayList<Throwable>()
        assertTrue(KeeperLoop.step({ errors += it }) { throw IllegalStateException("boom") })
        assertEquals(1, errors.size)
        assertFalse(KeeperLoop.step({ errors += it }) { false })
        var cancelled = false
        try { KeeperLoop.step({ errors += it }) { throw kotlinx.coroutines.CancellationException() } } catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue("a cancellation still ends the loop", cancelled)
        val keeper = src("service/KeeperService.kt")
        assertTrue("if (!KeeperLoop.step(::loopError) { checkStillAllowed() }) break" in keeper)
        assertTrue("CoroutineExceptionHandler" in keeper)
    }

    /** #16: the network coming back while paused for the outage checks the licence at once. */
    @Test fun s16_the_network_back_resumes_at_once() {
        assertTrue(KeeperLoop.resumeNow(online = true, pausedForOutage = true, monitoringLive = true))
        assertFalse(KeeperLoop.resumeNow(online = true, pausedForOutage = false, monitoringLive = true))
        assertFalse(KeeperLoop.resumeNow(online = false, pausedForOutage = true, monitoringLive = true))
        val connectivity = body(src("service/KeeperService.kt"), "private fun onConnectivity(")
        assertTrue("KeeperLoop.resumeNow(online, pausedForOutage, monitoringLive)" in connectivity)
        assertTrue("KeeperLicense.screenCheckDue(" in connectivity && "checkStillAllowed()" in connectivity)
    }

    /** #17: a start the safety policy refused is labelled as such, not as a missing disclosure. */
    @Test fun s17_a_policy_refused_start_says_so() {
        val start = body(src("service/KeeperService.kt"), "override fun onStartCommand(")
        assertTrue("\"keeper_start_no_disclosure\"" in start)
        assertTrue("\"keeper_start_not_wanted\"" in start)
    }

    /** #18: a foreground start without the location type is traced. */
    @Test fun s18_the_missing_location_type_is_traced() {
        val types = body(src("service/KeeperService.kt"), "private fun startForegroundWithTypes(")
        assertEquals(2, Regex("keeper_no_location_type").findAll(types).count())
    }

    /** #19: a start Android refused after the restart leaves an alert that starts monitoring. */
    @Test fun s19_a_refused_boot_start_is_said() {
        val alert = src("service/BootStartAlert.kt")
        assertTrue("boot_start_refused" in alert && "KeeperService.ALERT_CHANNEL_ID" in alert && "PausedOfferReminder.ROUTE_START" in alert)
        assertTrue("BootStartAlert.cancel(this)" in src("service/KeeperService.kt"))
    }

    /** #20: concurrent kicks start one geocode worker; one queued during the end of a run starts the next. */
    @Test fun s20_one_geocode_worker_at_a_time() {
        var queue = 1
        val flight = app.sabbaq.service.zones.SingleFlight { synchronized(this) { queue > 0 } }
        val active = java.util.concurrent.atomic.AtomicInteger()
        var most = 0
        var runs = 0
        val pending = ArrayList<() -> Unit>()
        val launch: (() -> Unit) -> Unit = { finished ->
            synchronized(this) { runs++; most = maxOf(most, active.incrementAndGet()); pending += { active.decrementAndGet(); finished() } }
        }
        val threads = (1..50).map { Thread { flight.start(launch) } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals("old: a check-then-act job could start two", 1, runs)
        assertEquals(1, most)
        synchronized(this) { queue = 1 }
        pending.removeAt(0)()
        assertEquals("work left when the run ended starts one more", 2, runs)
        synchronized(this) { queue = 0 }
        pending.removeAt(0)()
        assertEquals(2, runs)
    }

    /** #21: a server «not found» is asked again after 30 days, as the server forgets its own. */
    @Test fun s21_a_not_found_address_is_asked_again_after_30_days() {
        val day = 24L * 60 * 60 * 1000
        fun entry(at: Long?, points: Int = 0, name: Boolean = false) = kotlinx.serialization.json.buildJsonObject {
            put("points", kotlinx.serialization.json.buildJsonArray { repeat(points) { add(kotlinx.serialization.json.buildJsonObject { put("lat", kotlinx.serialization.json.JsonPrimitive(1.0)) }) } })
            at?.let { put("nf_at", kotlinx.serialization.json.JsonPrimitive(it)) }
            if (name) put("name", kotlinx.serialization.json.JsonPrimitive("x"))
        }
        val t = 1_000L * day
        assertFalse(app.sabbaq.service.zones.NotFoundAge.expired(entry(t), t + 29 * day))
        assertTrue("old: never", app.sabbaq.service.zones.NotFoundAge.expired(entry(t), t + 31 * day))
        assertTrue("an empty entry saved before the rule", app.sabbaq.service.zones.NotFoundAge.expired(entry(null), t))
        assertFalse("a placed address", app.sabbaq.service.zones.NotFoundAge.expired(entry(null, points = 1), t))
        assertFalse("a warmed name", app.sabbaq.service.zones.NotFoundAge.expired(entry(null, name = true), t))
        assertTrue("NotFoundAge.expired(known, System.currentTimeMillis())" in src("service/zones/ZoneServices.kt"))
    }

    /** #22: a refresh dropped inside the 2 s gap runs once at its end, so the burst's last state shows. */
    @Test fun s22_the_diagnosis_refresh_has_a_trailing_run() {
        var now = 10_000L
        val scheduled = ArrayList<Pair<Long, () -> Unit>>()
        val throttle = TrailingThrottle(2_000L, { now }) { d, r -> scheduled += d to r }
        var runs = 0
        throttle.call { runs++ }
        now += 500; throttle.call { runs++ }
        now += 100; throttle.call { runs++ }
        assertEquals(1, runs)
        assertEquals("one trailing run for the burst", 1, scheduled.size)
        assertEquals("the end of the gap after the first run", 1_500L, scheduled[0].first)
        now += 1_400; scheduled[0].second()
        assertEquals("old: the last state waited for the next event", 2, runs)
        assertTrue("TrailingThrottle(REFRESH_MS" in src("service/DiagnosisRepository.kt"))
    }

    /** #23: a policy-added accept word reminds, and the ride app's window is looked at when the source shows none. */
    @Test fun s23_the_paused_reminder_knows_the_policy_words() {
        val builtIn = listOf("قبول", "accept")
        assertTrue(ReminderWords.isAccept("Take ride", builtIn, listOf("take ride")))
        assertFalse("a policy word inside another word", ReminderWords.isAccept("Retake rides", builtIn, listOf("take ride")))
        assertTrue(ReminderWords.isAccept("قبول العرض", builtIn, emptyList()))
        assertFalse(ReminderWords.isAccept("Map", builtIn, listOf("ok")))
        assertTrue("PausedOfferReminder.onBlockedEvent(this, event.source) { sampleRoot() }" in src("service/SabbaqA11yService.kt"))
    }

    /** #24: the warmer's and map store's throttles run on the elapsed clock; a backward jump no longer suspends them. */
    @Test fun s24_service_throttles_ignore_wall_clock_jumps() {
        assertTrue("never run", ElapsedGate.due(0L, 5_000L, 30 * 60_000L))
        assertFalse(ElapsedGate.due(5_000L, 6_000L, 30 * 60_000L))
        assertTrue("last in the future (old: skipped for the jump)", ElapsedGate.due(5_000L + 3_600_000L, 5_000L, 30 * 60_000L))
        assertTrue("ElapsedGate.due(lastPendingRetry, now, 30 * 60_000L)" in src("service/zones/ZoneWarmer.kt"))
        assertTrue("ElapsedGate.due(lastCheck, now, 10 * 60_000L)" in src("service/maps/MapPackStore.kt"))
    }

    /** #25: a confirmed notification accept plays the tone and buzz itself, also with accessibility off. */
    @Test fun s25_the_notification_accept_has_its_own_feedback() {
        val accepts = src("service/NotificationAccepts.kt")
        assertTrue("AcceptFeedback.play()" in accepts)
        assertFalse("old: instance?.playAcceptFeedback() did nothing without the service", "SabbaqA11yService.acceptFeedback()" in accepts)
        assertTrue("AcceptFeedback.attach(this)" in src("service/SabbaqNotificationService.kt"))
        assertEquals(86, AcceptFeedback.ACCEPT_TONE)
        assertTrue("AcceptFeedback.play(service)" in host)
    }

    /** #13: profiles see the version of the window's package; trip mode knows the policy's packages. */
    @Test fun s13_the_version_is_the_read_windows_package() {
        val looked = ArrayList<String>()
        val versions = app.sabbaq.service.engine.WindowVersion { pkg -> looked += pkg; if (pkg == "com.jeeny.new") "25.0" else null }
        assertEquals("25.0", versions.of("com.jeeny.new", 1_000L) { "24.1.0" })
        assertEquals("cached within its minute", "25.0", versions.of("com.jeeny.new", 2_000L) { "24.1.0" })
        assertEquals(1, looked.size)
        assertEquals("an unreadable package falls back", "24.1.0", versions.of("com.other", 1_000L) { "24.1.0" })
        assertEquals("no window: the installed version", "24.1.0", versions.of(null, 1_000L) { "24.1.0" })
        assertFalse("profileVersion(app, cfg))" in host)
        val trip = src("service/engine/TripModeRunner.kt")
        assertFalse("setOf(RideApps.JEENY_PACKAGE)" in trip)
        assertTrue("RideApps.packages(TargetApp.valueOf(app.name), \"\")" in trip)
    }

    /** Gemini 279 #244: one pull of Jeeny to the front in three seconds at most. */
    @Test fun g244_ride_app_pulled_to_front_once_in_three_seconds() {
        assertTrue(RideForegroundAssist.coolingDown(now = 10_000L, last = 8_000L))
        assertFalse(RideForegroundAssist.coolingDown(now = 11_000L, last = 8_000L))
        assertFalse(RideForegroundAssist.coolingDown(now = 0L, last = Long.MIN_VALUE / 2))
    }
}
