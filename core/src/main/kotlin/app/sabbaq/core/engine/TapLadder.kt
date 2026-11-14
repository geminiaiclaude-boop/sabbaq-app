package app.sabbaq.core.engine

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The accept tap's ladder (`executeFallbackClicks`, §8): the accessibility click on the node that was read, then its
 * parent within the tap rules, then a gesture at its centre, in the order the policy gives.
 *
 * A Compose ride app rebuilds the offer card while it slides in and while the route is drawn, so the node that was
 * read can refuse the click, or hold it while the app is busy (Jeeny 24.0.0, 2026-11-12: a refused click, then a
 * gesture 1.6 s after the offer, and the offer gone). A refused or late click therefore refreshes the node and clicks
 * it once more at once; the gesture takes the node's bounds after that refresh, never the ones read before the card
 * moved; and a node that no longer exists is not tapped blind: the host reads the screen afresh ([STALE]). The parent's
 * click goes through the same capped click: it is the same ride app holding the same thread, so it may not hold the
 * tap back either.
 */
object TapLadder {
    /** How long the click may hold before the ladder moves on (policy timing "semantic_cap_ms"). */
    const val SEMANTIC_CAP_MS = 150L

    /** The ladder stopped because the node it read is gone: the caller reads the window again and taps that. */
    const val STALE = "not_dispatched:stale"

    /** What one accessibility click returned within the cap. */
    enum class Answer { YES, NO, LATE }

    /**
     * [method] what was sent ("semantic", "semantic_refreshed", "parent", "gesture" or "not_dispatched:<why>");
     * [first] the first click's answer (null when the policy has no click step); [refreshed] whether the node was
     * read again before the tap that was sent.
     */
    data class Outcome(val method: String, val first: Answer? = null, val refreshed: Boolean = false)

    /**
     * One accessibility [click] run on [pool] that holds the caller at most [capMs]. A click still waiting for a pool
     * thread when the cap passes is withdrawn: both threads can be held by the ride app (the click and the refreshed
     * click), and the parent's click queued behind them would otherwise land seconds later, after the ladder had
     * moved on to the gesture. A click already running is left to the ride app. A pool that refuses work (the service
     * is closing) clicks on the caller's thread, as before the cap.
     */
    fun cappedClick(pool: ExecutorService, capMs: Long, click: () -> Boolean): Answer {
        val task = try {
            pool.submit(Callable { click() })
        } catch (_: RejectedExecutionException) {
            return if (click()) Answer.YES else Answer.NO
        }
        return try {
            if (task.get(capMs, TimeUnit.MILLISECONDS)) Answer.YES else Answer.NO
        } catch (_: TimeoutException) {
            task.cancel(false)
            Answer.LATE
        } catch (_: Exception) {
            Answer.NO
        }
    }

    /**
     * Taps [node] (or the blind [point]). [click] performs one capped accessibility click, on the node or on its parent;
     * [parentOk] says whether a parent may be clicked for its child (never a card taller than the policy's share); [gesture] sends a tap at a
     * centre inside a box of the given size and answers whether the system took it.
     */
    fun run(
        node: UiNode?,
        point: Pair<Int, Int>?,
        methods: List<String>,
        click: (UiNode) -> Answer,
        parentOk: (UiNode?) -> Boolean,
        gesture: (x: Int, y: Int, w: Int, h: Int) -> Boolean,
        refresh: (UiNode) -> Answer = { if (it.refresh()) Answer.YES else Answer.NO },
    ): Outcome {
        val read = node?.bounds()
        if (point == null && (read == null || read.isEmpty)) return Outcome("not_dispatched:empty_bounds")
        var first: Answer? = null
        var refreshed = false
        var gone = false
        for (method in methods) when (method) {
            "semantic" -> if (node != null && !gone) {
                val answer = click(node)
                if (first == null) first = answer
                if (answer == Answer.YES) return Outcome("semantic", first, refreshed)
                // Reading the node again is a call the ride app answers on its own main thread, the one holding a late
                // click: it is capped like a click, and one that does not answer in time leaves the button's place as read.
                when (refresh(node)) {
                    Answer.NO -> { gone = true; continue }
                    Answer.LATE -> continue
                    Answer.YES -> Unit
                }
                refreshed = true
                if (click(node) == Answer.YES) return Outcome("semantic_refreshed", first, true)
            }
            "parent" -> if (node != null && !gone) {
                val parent = runCatching { node.parent() }.getOrNull()
                if (parent != null && parentOk(parent) && runCatching { click(parent) }.getOrNull() == Answer.YES) return Outcome("parent", first, refreshed)
            }
            "gesture" -> break
        }
        if ("gesture" !in methods) return Outcome("not_dispatched:no_method", first, refreshed)
        if (point == null && gone) return Outcome(STALE, first, refreshed)
        val now = if (point == null) node!!.bounds().takeUnless { it.isEmpty } ?: return Outcome(STALE, first, refreshed) else null
        val x = point?.first ?: now!!.centerX
        val y = point?.second ?: now!!.centerY
        // A blind point has no node: the reference sizes its jitter box 200 × 120.
        val w = if (now != null) now.right - now.left else TapStyle.BLIND_WIDTH
        val h = if (now != null) now.bottom - now.top else TapStyle.BLIND_HEIGHT
        return Outcome(if (gesture(x, y, w, h)) "gesture" else "not_dispatched:gesture_refused", first, refreshed)
    }
}
