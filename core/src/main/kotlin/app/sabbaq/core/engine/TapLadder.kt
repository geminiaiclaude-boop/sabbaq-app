package app.sabbaq.core.engine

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
    const val OFF_SCREEN = "not_dispatched:off_screen"

    /** What one accessibility click returned within the cap. */
    enum class Answer { YES, NO, LATE }

    /**
     * [method] what was sent ("semantic", "semantic_refreshed", "parent", "gesture" or "not_dispatched:<why>");
     * [first] the first click's answer (null when the policy has no click step); [refreshed] whether the node was
     * read again before the tap that was sent.
     */
    data class Outcome(val method: String, val first: Answer? = null, val refreshed: Boolean = false)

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
        /** The screen: a touch aims at the button's visible part only, and none is sent to a button off the screen. */
        screen: app.sabbaq.core.Bounds? = null,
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
        val now = if (point == null) node!!.bounds().takeUnless { it.isEmpty }
            ?.let { b -> if (screen == null) b else TapStyle.visible(b, screen) ?: return Outcome(OFF_SCREEN, first, refreshed) }
            ?: return Outcome(STALE, first, refreshed) else null
        val x = point?.first ?: now!!.centerX
        val y = point?.second ?: now!!.centerY
        // A blind point has no node: the reference sizes its jitter box 200 × 120.
        val w = if (now != null) now.right - now.left else TapStyle.BLIND_WIDTH
        val h = if (now != null) now.bottom - now.top else TapStyle.BLIND_HEIGHT
        return Outcome(if (gesture(x, y, w, h)) "gesture" else "not_dispatched:gesture_refused", first, refreshed)
    }
}
