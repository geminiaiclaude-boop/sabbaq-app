package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jeeny 24.1.0 (2026-11-17, a driver's complaint): a card with «قبول العرض» and its fare but «يبعُد دقائق» without a
 * number stayed a miss, because every map redraw started a new read frame at zero re-reads and the minutes never
 * «settled». The wait is now counted in time across frames.
 */
class MinutesSettleTest {
    private val wait = EnginePolicy.Timing().rereadDelaysMs.sum()

    @Test fun a_card_without_minutes_settles_after_the_re_reads_time_even_on_fresh_frames() {
        // A redraw's frame: no re-read yet, the card first seen without minutes 650 ms ago.
        assertTrue(PartialFrame.minutesSettled(rereads = 0, maxRereads = 3, missingSinceMs = 1_000L, nowMs = 1_650L, waitMs = wait))
        assertFalse("not before the re-reads' time", PartialFrame.minutesSettled(0, 3, 1_000L, 1_500L, wait))
        assertFalse("nothing missing yet", PartialFrame.minutesSettled(0, 3, 0L, 9_999L, wait))
        assertTrue("the frame's own re-reads still settle it", PartialFrame.minutesSettled(3, 3, 0L, 0L, wait))
    }

    /** Jeeny 24.1.0's chat with the passenger (field sample 320): a trip, never an offer to tap. */
    @Test fun the_passenger_chat_is_a_trip_not_an_offer() {
        val chat = FakeNode(className = "android.view.View", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode("Hanan habtoor", rect = Bounds(352, 168, 728, 241)),
            FakeNode("مرحبا! معك ABDULLAH MUDLIJ، أنا في الطريق، وبكون عندك خلال 7 دقائق، خلّك جاهز!", rect = Bounds(234, 789, 792, 974)),
            FakeNode("هذه رسالة آلية.", rect = Bounds(330, 986, 792, 1043)),
            FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(660, 1269, 960, 1413),
                children = listOf(FakeNode("عرض الترجمة", rect = Bounds(660, 1269, 960, 1413)))),
            FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(0, 1971, 507, 2115),
                children = listOf(FakeNode("زحمة مواصلات. هتأخر 10 دقائق", rect = Bounds(60, 2004, 435, 2083)))),
            FakeNode("أرسل رسالة إلى العميل", rect = Bounds(631, 2203, 984, 2262)),
        ))
        var miss: String? = null
        val ride = RideApps.read(RideApp.JEENY, chat, 2400, EngineConfig(), null, { 0L }, minutesSettled = true, onMiss = { r, _ -> miss = r })
        assertTrue("read as a trip: $ride / $miss", ride?.isActiveRide == true)
        assertEquals("no accept control on a chat", null, ride?.acceptNode)
    }

    @Test fun the_wait_starts_once_and_ends_when_the_card_reads_or_goes() {
        val missing = "p=1,m=0,a=1,aw=9,as=1,t=0,n=63"
        val first = PartialFrame.minutesMissingSince(0L, "no_minutes", missing, 1_000L)
        assertEquals(1_000L, first)
        assertEquals("a later redraw keeps the first time", 1_000L, PartialFrame.minutesMissingSince(first, "no_minutes", missing, 1_400L))
        assertEquals("the home screen ends it", 0L, PartialFrame.minutesMissingSince(first, "online_screen", null, 1_500L))
        assertEquals("no accept seen is no such card", 0L, PartialFrame.minutesMissingSince(first, "no_minutes", "p=1,m=0,a=0", 1_500L))
        assertEquals("a trip screen is no offer", 0L, PartialFrame.minutesMissingSince(first, "no_minutes", "p=1,m=0,a=1,t=1", 1_500L))
    }
}
