package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 09 (the accept cycle, tapping and the host): the app-side items, held by what the code says. */
class AuditReport09Test {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$path").replace("\r\n", "\n")

    /** P0-2: an offer decided from Jeeny's notification is counted seen, then matched or rejected, like a window offer. */
    @Test fun p02_notification_offers_are_counted() {
        val s = src("service/SabbaqNotificationService.kt")
        val decide = s.indexOf("val decision = DecisionEngine.decide(ride, cfg, false, zones)")
        assertTrue(decide > 0)
        val hold = s.indexOf("heldByPackage(ride", decide)
        val after = s.substring(decide, hold)
        assertTrue("OfferStatsStore.recordVisibleCounted()" in after)
        assertTrue("OfferStatsStore.recordRejectedCounted(reason)" in after)
        // Matched when the accept goes out, after the package's hold, as the window path counts it (Gemini 279 #109).
        assertTrue(s.indexOf("OfferStatsStore.recordMatchedCounted()", hold) in hold until s.indexOf("send(accept)", hold))
    }

    /** P1-4: the hold after a notification accept stops Jeeny's window only, never a Bolt or Petra offer. */
    @Test fun p14_the_notification_hold_is_jeenys_only() {
        val s = src("service/SabbaqA11yService.kt")
        assertTrue("lastRideApp == RideApp.JEENY && NotificationAccepts.holdsWindowTaps" in s)
        assertFalse("EngineGate.open(this) && !NotificationAccepts.holdsWindowTaps" in s)
    }

    /** P1-2: one manual-accept watch per ride app: a Petra reject no longer hides a Jeeny offer taken by hand. */
    @Test fun p12_one_missed_offer_watch_per_ride_app() {
        val s = src("service/SabbaqA11yService.kt")
        assertTrue("missedWatches.getOrPut(provider) { MissedOfferWatch() }" in s)
        assertFalse("private val missedOffers = MissedOfferWatch()" in s)
        assertFalse(Regex("""missedOffers\.(offerSeen|tapped|rejected|failed|screen|tripScreen)""").containsMatchIn(s))
    }

    /** P1-2: the diagnosis counts the ledger's offers, once each, not every frame of a sliding card. */
    @Test fun p12_the_diagnosis_counts_ledger_offers() {
        val s = src("service/SabbaqA11yService.kt")
        assertFalse("funnel.offer(fingerprint(ride))" in s)
        val counted = s.substringAfter("private fun offerCounted(").substringBefore("\n    }")
        assertTrue("DiagnosisRepository.funnel.offer()" in counted)
    }

    /** P1-3: a retry never sends a gesture while the last one still holds its finger down (it would cancel it). */
    @Test fun p13_a_held_gesture_is_not_cancelled_by_a_retry() {
        val s = (src("service/engine/EngineHost.kt") + "\n" + src("service/engine/EngineHostRemote.kt"))
        // The gesture holds the finger from the moment it is sent; a cancel by Android frees it (audit 32-01).
        assertTrue(".also { if (it) gestureHeldUntil = held }" in s)
        assertTrue("PostClickRetry.usesGesture(attempt) && gestureFree &&" in s)
    }

    /** P1-5: a destination's place lookup ending wakes its wait at once; the hold's delay is only the longest wait. */
    @Test fun p15_the_zone_wait_ends_with_the_lookup() {
        val host = (src("service/engine/EngineHost.kt") + "\n" + src("service/engine/EngineHostRemote.kt"))
        assertTrue("app.sabbaq.service.zones.ZoneStore.onSettled = { text ->" in host)
        assertTrue("bookRootRead(w.before.afterZoneHold(waited))" in host)
        assertTrue("if (wake != null && zoneWake !== wake) return@postSafe" in host)
        assertTrue("app.sabbaq.service.zones.ZoneStore.onSettled = null" in host)
        val store = src("service/zones/ZoneServices.kt")
        // Both ends of a lookup (found or failed, and «exists nowhere») tell the engine.
        assertTrue(Regex("""settled\(text\)""").findAll(store).count() >= 2)
    }

    /** P1-5: the part read gives way to the full read when the fare is missing and the decision needs it, the bypass too. */
    @Test fun p15_the_part_read_waits_for_a_fare_the_bypass_needs() {
        val host = (src("service/engine/EngineHost.kt") + "\n" + src("service/engine/EngineHostRemote.kt"))
        assertTrue("parsed?.price == null && FramePlan.fareMatters(cfg)" in host)
        assertFalse("parsed?.price == null && cfg.priceFilterOn && cfg.policy.switches.partialReread" in host)
    }

    /** P1-5: a pause the remote package asks for alone is counted as no fare wait. */
    @Test fun p15_a_package_pause_is_no_fare_wait() {
        val host = (src("service/engine/EngineHost.kt") + "\n" + src("service/engine/EngineHostRemote.kt"))
        // One call with each part's hold since audit 12 (the price and the destination wait apart).
        assertTrue("frame.afterPriceHold(pricePart, destinationPart)" in host)
    }

    /** P1-6: the phone's default map and home apps are asked again, not once for the process's life. */
    @Test fun p16_default_map_and_home_apps_are_asked_again() {
        val s = src("service/engine/MapApps.kt")
        assertTrue("resolved?.takeIf { now - it.atMs in 0 until FRESH_MS }" in s)
        assertFalse("resolved ?: run {" in s)
    }

    /** P2-3: a package's tap is never fresher than the phone's own read it names. */
    @Test fun p23_the_phone_dates_the_package_decision() {
        val s = (src("service/engine/EngineHost.kt") + "\n" + src("service/engine/EngineHostRemote.kt"))
        assertTrue("HostOffer(identity, if (read != null) minOf(read, told) else told)" in s)
        assertTrue("hostReadAt[id] = SystemClock.elapsedRealtime()" in s)
        assertFalse("synchronized(hostReads) { hostReads.clear() }" in s)
    }

    /** P1-1: the work beside an offer's read has its own threads; the read, its retries and the smart delay keep theirs. */
    @Test fun p11_secondary_work_off_the_reader_threads() {
        val host = src("service/engine/EngineHost.kt")
        assertTrue("internal val auxPool: ExecutorService" in host)
        assertTrue("auxPool.execute { runCatching { app.sabbaq.core.engine.ReaderWarmup.run(config()) } }" in host)
        assertTrue("auxPool.shutdownNow()" in host)
        for (work in listOf("private fun lateCapture(", "internal fun openDirections(")) {
            val body = host.substringAfter(work).substringBefore("\n    }\n")
            assertTrue(work, "auxPool.execute" in body && "readerPool.execute" !in body)
        }
        for (hot in listOf("private fun afterSmartDelay(")) {
            val body = host.substringAfter(hot).substringBefore("\n    }\n")
            assertTrue(hot, "readerPool.execute" in body)
        }
        assertTrue("readerPool.execute { runBookedRead(booked, abort, cfg, height) }" in host)
        // The zone wait's decision goes to the flow with the read it was made for.
        assertTrue("decided = pre?.let { app.sabbaq.core.engine.PreDecision(ride, decideCfg, ride.provider == \"bolt\", it) }" in host)
        assertTrue("decided = decided," in host)
    }
}
