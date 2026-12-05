package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * Where a touch on screen coordinates may land, decided on a read of the screen made just before it (owner 2026-11-19:
 * «المشكلة هي نقر غير موضه او في بطاقة غير بطاقة العرض… ولا تضيع بطاقة عرض»). A tap on the button's node goes to that node;
 * a touch on coordinates lands on whatever is there at that instant, and the card may have moved, been rebuilt, or been
 * replaced by another offer since its point was taken (the turbo's saved point, a gesture fallback, a root touch, a point
 * the engine package sends). So:
 * - the point is inside the accept control of the offer on screen now, and it is the offer decided: touched there;
 * - that offer's accept control is on screen elsewhere (the card moved): touched at its visible centre, never lost;
 * - no accept control, a trip screen, or another offer than the one decided: no touch at all (the flow decides what is
 *   on screen now on its own).
 */
object TouchAim {
    /**
     * The last aim a full read made (Gemini 279 #35): a retry or the ladder's next touch of the same decided offer at the
     * same point within the policy's `aim_memo_ms` takes it instead of reading the screen again. Another point or offer, an
     * older answer, or no decided offer (identity 0) reads afresh; no touch is ever remembered.
     */
    class Memo {
        private class Entry(val x: Int, val y: Int, val identity: Int, val atMs: Long, val point: Pair<Int, Int>)
        @app.sabbaq.core.Shared private var last: Entry? = null

        fun get(x: Int, y: Int, identity: Int, nowMs: Long, ttlMs: Long): Pair<Int, Int>? {
            val e = last ?: return null
            if (ttlMs <= 0L || identity == 0 || e.identity != identity || e.x != x || e.y != y) return null
            return if (nowMs - e.atMs in 0 until ttlMs) e.point else null
        }

        fun put(x: Int, y: Int, identity: Int, nowMs: Long, point: Pair<Int, Int>?) {
            last = if (identity != 0 && point != null) Entry(x, y, identity, nowMs, point) else null
        }
    }

    /**
     * The telemetry reason of one full aim read on the main thread (audit 09 P0-5): its time in four bands, so the
     * fleet shows whether it ever costs a touch, before any budget is set on it (a budget nobody measured dropped
     * right touches).
     */
    fun readReason(ms: Long): String = "aim_read." + when {
        ms < 5 -> "lt5"
        ms < 20 -> "5_20"
        ms < 50 -> "20_50"
        else -> "ge50"
    }

    /**
     * [accept] the accept control read now and [readIdentity] its offer; [pendingIdentity] the offer decided (0 = none
     * known, the turbo's instant tap); [screen] the whole screen. Null: no touch.
     */
    fun aim(x: Int, y: Int, accept: Bounds?, activeRide: Boolean, pendingIdentity: Int, readIdentity: Int, screen: Bounds): Pair<Int, Int>? {
        if (accept == null || activeRide) return null
        // An offer decided and a card read without its identity may be another offer: no touch (audit A1-03).
        if (pendingIdentity != 0 && readIdentity != pendingIdentity) return null
        val shown = TapStyle.visible(accept, screen) ?: return null
        if (x >= shown.left && x < shown.right && y >= shown.top && y < shown.bottom) return x to y
        return shown.centerX to shown.centerY
    }

    /**
     * The fast check before a coordinate touch (owner 2026-11-19: «والاسرع ياخذ»: offers are raced by other drivers and
     * other apps, so no full read before every touch): only the nodes under the point are walked, topmost child first, and
     * the point is on an accept control when one of them is the ride app's accept control (Jeeny's ride_offer_btn_accept,
     * a strong accept word, Bolt's and Petra's accept ids and words, the policy's lists included). Under a millisecond;
     * when it says no, the caller reads the screen and aims ([aim]).
     */
    fun acceptAt(root: UiNode, x: Int, y: Int, policy: EnginePolicy, maxDepth: Int = 40, maxNodes: Int = MAX_NODES): Boolean {
        val (words, ids) = listsOf(policy)
        // Every branch under the point, topmost first, within a budget: a transparent layer over the button no longer
        // hides it (the walk went down one child only).
        val stack = ArrayDeque<Pair<UiNode, Int>>()
        stack.addLast(root to 0)
        var seen = 0
        while (stack.isNotEmpty() && seen++ < maxNodes) {
            val (node, depth) = stack.removeLast()
            if (isAccept(node, words, ids)) return true
            if (depth >= maxDepth) continue
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                val c = runCatching { node.child(i) }.getOrNull() ?: continue
                if (runCatching { c.bounds() }.getOrNull()?.let { x >= it.left && x < it.right && y >= it.top && y < it.bottom } == true) stack.addLast(c to depth + 1)
            }
        }
        return false
    }

    private const val MAX_NODES = 60

    /**
     * The accept words and ids of [policy], made once per policy (Gemini 279 #112: they were built again on every touch,
     * on the tap's own path). A policy object is never changed, so its lists stay right until the next one arrives.
     */
    /** An accept control anywhere under [root], by [acceptAt]'s rule (Gemini 279 #247: an unconfirmed tap whose button is
     * still there did nothing; one whose button went met another screen). */
    fun acceptShown(root: UiNode, policy: EnginePolicy, maxNodes: Int = MAX_NODES): Boolean {
        val (words, ids) = listsOf(policy)
        val queue = ArrayDeque<UiNode>()
        queue.add(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < maxNodes) {
            val n = queue.removeFirst()
            seen++
            if (isAccept(n, words, ids)) return true
            val kids = runCatching { n.childCount }.getOrDefault(0)
            for (i in 0 until kids) runCatching { n.child(i) }.getOrNull()?.let(queue::add)
        }
        return false
    }

    private fun listsOf(policy: EnginePolicy): Pair<List<String>, List<String>> {
        lists?.let { (p, l) -> if (p === policy) return l }
        val words = (policy.list("jeeny.strong_accept") + policy.list("bolt.accept_words") + policy.list("petra.accept_words"))
            .map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        // Bolt's generic «button» id names any button (going online, a dialog's OK): it counts only with an accept word
        // on the control or a child of it, as Bolt's reader takes it (audit A1-03).
        val ids = (policy.list("bolt.accept_ids") + policy.list("petra.accept_ids")).filter { it != BoltScreenReader.GENERIC_ID }
        return (words to ids).also { lists = policy to it }
    }
    // One immutable pair written whole: a thread that sees an older one only builds the lists again.
    private var lists: Pair<EnginePolicy, Pair<List<String>, List<String>>>? = null

    private fun isAccept(n: UiNode, words: List<String>, ids: List<String>): Boolean {
        // A disabled control takes no touch (audit A1-03).
        if (!runCatching { n.isEnabled }.getOrDefault(true)) return false
        val desc = runCatching { n.description }.getOrNull()?.trim()?.lowercase().orEmpty()
        // The named button carries no text of its own, as the reader takes it (JeenyScreenReader: names on textless nodes).
        if (desc == JeenyScreenReader.OFFER_ACCEPT && runCatching { n.text }.getOrNull().isNullOrBlank()) return true
        val id = runCatching { n.viewId }.getOrNull().orEmpty()
        if (id.isNotEmpty() && ids.any { id == it || id.endsWith("/$it") }) return true
        if (id == BoltScreenReader.GENERIC_ID || id.endsWith("/${BoltScreenReader.GENERIC_ID}")) {
            if (acceptWord(n, words)) return true
            val kids = runCatching { n.childCount }.getOrDefault(0)
            return (0 until kids).any { i -> runCatching { n.child(i) }.getOrNull()?.let { acceptWord(it, words) } == true }
        }
        return acceptWord(n, words)
    }

    private fun acceptWord(n: UiNode, words: List<String>): Boolean {
        // Folded (direction marks, spaces) as the reader folds; a rules line («قبول الشروط», «acceptance rate») is no
        // accept button (audit N-6).
        val desc = ScreenProfiles.fold(runCatching { n.description }.getOrNull().orEmpty())
        val text = ScreenProfiles.fold(runCatching { n.text }.getOrNull().orEmpty())
        if (RULES.found(text) || RULES.found(desc)) return false
        return words.any { w -> (text.isNotEmpty() && (text == w || text.startsWith("$w "))) || (desc.isNotEmpty() && (desc == w || desc.startsWith("$w "))) }
    }

    private val RULES = JeenyLexicon.anyOf(JeenyLexicon.RULE_WORDS + listOf("الشروط", "terms", "acceptance"))
}
