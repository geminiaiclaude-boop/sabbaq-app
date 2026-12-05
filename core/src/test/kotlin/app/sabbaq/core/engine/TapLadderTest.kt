package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The accept tap when the ride app rebuilds its card under it (abdo hamid, Jeeny 24.0.0, 2026-11-12: a refused
 * click, a gesture on the button's old place, the offer gone). The old ladder tapped the bounds read before the
 * clicks and never clicked again; these tests fail on it.
 */
class TapLadderTest {
    /** A button whose clicks answer in turn, which moves (or vanishes) when it is read again. */
    private class Card(
        var rect: Bounds,
        private val answers: ArrayDeque<TapLadder.Answer>,
        private val afterRefresh: Bounds?,
        val parentNode: UiNode? = null,
    ) : UiNode {
        var refreshes = 0
        override val text: String? = "قبول العرض"
        override val description: String? = null
        override val className: String? = "android.view.View"
        override val viewId: String? = null
        override val isClickable = true
        override val isEnabled = true
        override val childCount = 0
        override fun child(index: Int): UiNode? = null
        override fun parent(): UiNode? = parentNode
        override fun bounds(): Bounds = rect
        override fun findByViewId(viewId: String): List<UiNode> = emptyList()
        override fun click(): Boolean = error("the ladder clicks through its capped click")
        override fun refresh(): Boolean {
            refreshes++
            val next = afterRefresh ?: return false
            rect = next
            return true
        }
        fun answer(): TapLadder.Answer = answers.removeFirstOrNull() ?: TapLadder.Answer.NO
    }

    private val sliding = Bounds(65, 2600, 1159, 2756)
    private val settled = Bounds(65, 2414, 1159, 2570)
    private val all = listOf("semantic", "parent", "gesture")

    private class Gestures { val sent = ArrayList<List<Int>>() }

    /** The nodes the ladder handed to the capped click, in order; a parent reaches it like the button itself. */
    private val capped = ArrayList<UiNode>()

    private fun run(card: Card, methods: List<String> = all, g: Gestures = Gestures(), parentOk: Boolean = false,
                    parentAnswer: TapLadder.Answer = TapLadder.Answer.YES) =
        TapLadder.run(card, null, methods, click = { n -> capped += n; if (n is Card) n.answer() else parentAnswer }, parentOk = { parentOk },
            gesture = { x, y, w, h -> g.sent += listOf(x, y, w, h); true })

    @Test fun a_click_the_button_takes_is_the_tap() {
        val card = Card(settled, ArrayDeque(listOf(TapLadder.Answer.YES)), settled)
        val out = run(card)
        assertEquals("semantic", out.method)
        assertEquals(TapLadder.Answer.YES, out.first)
        assertEquals(0, card.refreshes)
    }

    @Test fun a_refused_click_reads_the_button_again_and_clicks_once_more() {
        val card = Card(sliding, ArrayDeque(listOf(TapLadder.Answer.NO, TapLadder.Answer.YES)), settled)
        val out = run(card)
        assertEquals("semantic_refreshed", out.method)
        assertEquals(TapLadder.Answer.NO, out.first)
        assertTrue(out.refreshed)
    }

    @Test fun a_click_held_past_the_cap_does_not_hold_the_tap_back() {
        val card = Card(sliding, ArrayDeque(listOf(TapLadder.Answer.LATE, TapLadder.Answer.YES)), settled)
        val out = run(card)
        assertEquals("semantic_refreshed", out.method)
        assertEquals(TapLadder.Answer.LATE, out.first)
    }

    /**
     * The refresh after a late click is answered on the same ride-app thread that holds the click: done in place it
     * held Sabbaq's main thread for as long. It goes through the cap, and one that does not answer leaves the gesture
     * on the place read before.
     */
    @Test fun a_refresh_held_past_the_cap_does_not_hold_the_tap_back() {
        val g = Gestures()
        val card = Card(sliding, ArrayDeque(listOf(TapLadder.Answer.LATE)), settled)
        var asked = 0
        val out = TapLadder.run(card, null, all, click = { n -> (n as Card).answer() }, parentOk = { false },
            gesture = { x, y, w, h -> g.sent += listOf(x, y, w, h); true },
            refresh = { asked++; TapLadder.Answer.LATE })
        assertEquals("gesture", out.method)
        assertEquals(1, asked)
        assertEquals(0, card.refreshes)
        assertEquals(listOf(listOf(sliding.centerX, sliding.centerY, sliding.right - sliding.left, sliding.bottom - sliding.top)), g.sent)
    }

    @Test fun the_gesture_lands_where_the_button_is_now_not_where_it_was_read() {
        val g = Gestures()
        val card = Card(sliding, ArrayDeque(listOf(TapLadder.Answer.NO, TapLadder.Answer.NO)), settled)
        val out = run(card, g = g)
        assertEquals("gesture", out.method)
        assertEquals(listOf(listOf(settled.centerX, settled.centerY, settled.right - settled.left, settled.bottom - settled.top)), g.sent)
    }

    @Test fun a_button_that_is_gone_is_never_tapped_blind() {
        val g = Gestures()
        val card = Card(sliding, ArrayDeque(listOf(TapLadder.Answer.NO)), afterRefresh = null)
        val out = run(card, g = g)
        assertEquals(TapLadder.STALE, out.method)
        assertTrue(g.sent.isEmpty())
    }

    @Test fun a_tall_card_is_never_clicked_for_its_button() {
        val parent = FakeNode(isClickable = true, rect = Bounds(0, 1172, 1224, 2700))
        val card = Card(settled, ArrayDeque(listOf(TapLadder.Answer.NO, TapLadder.Answer.NO)), settled, parentNode = parent)
        val out = run(card, parentOk = false)
        assertEquals("gesture", out.method)
        assertEquals(0, parent.clicks)
    }

    @Test fun an_allowed_parent_is_clicked_before_the_gesture() {
        val parent = FakeNode(isClickable = true, rect = Bounds(65, 2414, 1159, 2570))
        val card = Card(settled, ArrayDeque(listOf(TapLadder.Answer.NO, TapLadder.Answer.NO)), settled, parentNode = parent)
        assertEquals("parent", run(card, parentOk = true).method)
        // Through the capped click, never the node's own click, which could hold the main thread.
        assertEquals(listOf<UiNode>(card, card, parent), capped)
        assertEquals(0, parent.clicks)
    }

    /** The ride app holding the parent's click held the tap back for seconds; the cap applies to it as to the button. */
    @Test fun a_parent_click_held_past_the_cap_does_not_hold_the_tap_back() {
        val g = Gestures()
        val parent = FakeNode(isClickable = true, rect = Bounds(65, 2414, 1159, 2570))
        val card = Card(settled, ArrayDeque(listOf(TapLadder.Answer.LATE, TapLadder.Answer.LATE)), settled, parentNode = parent)
        val out = run(card, g = g, parentOk = true, parentAnswer = TapLadder.Answer.LATE)
        assertEquals("gesture", out.method)
        assertEquals(TapLadder.Answer.LATE, out.first)
        assertEquals(listOf<UiNode>(card, card, parent), capped)
        assertEquals(0, parent.clicks)
        assertEquals(1, g.sent.size)
    }

    @Test fun the_blind_point_is_tapped_without_a_node() {
        val g = Gestures()
        val out = TapLadder.run(null, 540 to 1650, all, click = { error("no node") }, parentOk = { false },
            gesture = { x, y, w, h -> g.sent += listOf(x, y, w, h); true })
        assertEquals("gesture", out.method)
        assertNull(out.first)
        assertEquals(listOf(listOf(540, 1650, TapStyle.BLIND_WIDTH, TapStyle.BLIND_HEIGHT)), g.sent)
    }

    @Test fun a_policy_without_the_gesture_never_sends_one() {
        val g = Gestures()
        val card = Card(settled, ArrayDeque(listOf(TapLadder.Answer.NO, TapLadder.Answer.NO)), settled)
        assertEquals("not_dispatched:no_method", run(card, methods = listOf("semantic"), g = g).method)
        assertTrue(g.sent.isEmpty())
    }

    /** Both tap threads held by the ride app: a click still queued when the cap passes is withdrawn, never sent late. */
    @Test fun a_queued_click_past_the_cap_is_never_sent_after_the_ladder_moved_on() {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        val held = java.util.concurrent.CountDownLatch(1)
        pool.submit { held.await() }
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        assertEquals(TapLadder.Answer.LATE, TapLadderThreads.cappedClick(pool, 30) { sent.set(true); true })
        held.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(false, sent.get())
    }

    @Test fun a_click_within_the_cap_answers_and_a_refusing_pool_sends_no_click() {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        assertEquals(TapLadder.Answer.YES, TapLadderThreads.cappedClick(pool, 1000) { true })
        assertEquals(TapLadder.Answer.NO, TapLadderThreads.cappedClick(pool, 1000) { false })
        assertEquals(TapLadder.Answer.NO, TapLadderThreads.cappedClick(pool, 1000) { error("ride app threw") })
        pool.shutdownNow()
        // Audit A1-12: no click on the caller's (the accessibility main) thread, where it waited with no cap.
        val sent = java.util.concurrent.atomic.AtomicBoolean(false)
        assertEquals(TapLadder.Answer.NO, TapLadderThreads.cappedClick(pool, 1000) { sent.set(true); true })
        assertEquals(false, sent.get())
    }

    @Test fun an_empty_button_is_not_tapped() {
        val card = Card(Bounds(0, 0, 0, 0), ArrayDeque(), settled)
        assertEquals("not_dispatched:empty_bounds", run(card).method)
    }
}
