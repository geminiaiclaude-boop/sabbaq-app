package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit report 09 (the accept cycle, tapping and the host): the app-side items, held by what the code says. */
class AuditReport09Test {
    private fun src(path: String) = File("src/main/java/app/sabbaq/$path").readText().replace("\r\n", "\n")

    /** P0-2: an offer decided from Jeeny's notification is counted seen, then matched or rejected, like a window offer. */
    @Test fun p02_notification_offers_are_counted() {
        val s = src("service/SabbaqNotificationService.kt")
        val decide = s.indexOf("val decision = DecisionEngine.decide(ride, cfg, false, zones)")
        assertTrue(decide > 0)
        val after = s.substring(decide, s.indexOf("heldByPackage(ride", decide))
        assertTrue("OfferStatsStore.recordVisibleCounted()" in after)
        assertTrue("OfferStatsStore.recordRejectedCounted(reason)" in after)
        assertTrue("OfferStatsStore.recordMatchedCounted()" in after)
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
}
