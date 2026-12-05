package app.sabbaq.core.engine

/** What to do on the other ride app's screen now. */
sealed class TripStep {
    object Done : TripStep()
    object Wait : TripStep()
    /** [menu]: the tap opens Jeeny's menu (only that tap marks the menu opened). */
    class Tap(val node: UiNode, val menu: Boolean = false) : TripStep()
}

/**
 * Trip mode, the driver's own option: with a ride accepted in one app, the other app must stop sending offers.
 * Only Jeeny and Petra are known; a driver can only go offline through words these screens are known to show, so
 * an unknown screen is left alone and the run ends on its deadline.
 */
object TripMode {
    const val SCAN_MS = 240L
    const val ACT_GAP_MS = 380L
    const val TIMEOUT_MS = 12_000L
    const val MAP_MIN_MS = 450L
    const val MAP_MAX_MS = 1_800L
    const val MAP_POLL_MS = 140L
    const val RETURN_CHECK_MS = 700L
    const val MAX_BACKS = 3
    private const val NODE_BUDGET = 220

    val PETRA_GO_OFFLINE = listOf("انتقل إلى وضع عدم الإتاحة", "الانتقال إلى وضع عدم الإتاحة", "go offline")
    val PETRA_CONFIRM = listOf("تأكيد", "confirm")
    val PETRA_OFFLINE = listOf("أنا غير متاح", "انتقل إلى وضع الإتاحة", "الانتقال إلى وضع الإتاحة", "go online")
    val PETRA_PROMPT = listOf("عدم الإتاحة", "unavailable", "offline")
    val JEENY_AVAILABLE = listOf("أنت متاح الآن", "you are available now")
    val JEENY_BUSY = listOf("مشغول", "busy")
    val JEENY_END = listOf("إنهاء الاتصال", "انهاء الاتصال", "end connection")
    val JEENY_OFFLINE = listOf("أنت غير متاح الآن", "انت غير متاح الآن", "you are unavailable")
    val JEENY_MENU = listOf("arrow icon")
    /** Petra's own button back to available, as its offline screen shows it (PETRA_OFFLINE reads that screen by it). */
    val PETRA_GO_ONLINE = listOf("انتقل إلى وضع الإتاحة", "الانتقال إلى وضع الإتاحة", "go online")

    /**
     * Back online in the other app once the trip ended (Gemini 279 #272), the driver's own option (off by default): only
     * a button the policy names as that app's «go online» is tapped. Jeeny's has no built-in word (no field sample shows
     * it): until the policy names one, Jeeny is never turned back on by Sabbaq and the driver is told instead.
     */
    fun canRearm(app: RideApp, policy: EnginePolicy = EnginePolicy.DEFAULT): Boolean = when (app) {
        RideApp.PETRA -> policy.words("trip.petra_go_online").isNotEmpty()
        RideApp.JEENY -> policy.words("trip.jeeny_go_online").isNotEmpty()
        RideApp.BOLT -> false
    }

    /** Petra back online: done once its «go offline» shows (the online screen), else its «go online» is tapped. */
    fun petraOnlineStep(root: UiNode, policy: EnginePolicy = EnginePolicy.DEFAULT): TripStep {
        val nodes = flatten(root)
        if (nodes.any { has(it, policy.words("trip.petra_go_offline")) }) return TripStep.Done
        nodes.firstOrNull { exact(it, policy.words("trip.petra_go_online")) }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        return TripStep.Wait
    }

    /** Jeeny back online: done once «you are available now» shows, else the policy's «go online» word is tapped. */
    fun jeenyOnlineStep(root: UiNode, policy: EnginePolicy = EnginePolicy.DEFAULT): TripStep {
        val nodes = flatten(root)
        if (nodes.any { has(it, policy.words("trip.jeeny_available")) }) return TripStep.Done
        val go = policy.words("trip.jeeny_go_online")
        if (go.isEmpty()) return TripStep.Wait
        nodes.firstOrNull { exact(it, go) }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        return TripStep.Wait
    }

    fun otherApp(accepted: RideApp): RideApp? = when (accepted) {
        RideApp.JEENY -> RideApp.PETRA
        RideApp.PETRA -> RideApp.JEENY
        RideApp.BOLT -> null
    }

    fun petraStep(root: UiNode, policy: EnginePolicy = EnginePolicy.DEFAULT): TripStep {
        val nodes = flatten(root)
        val offline = policy.words("trip.petra_offline")
        val prompt = policy.words("trip.petra_prompt")
        val goOffline = policy.words("trip.petra_go_offline")
        val confirm = policy.words("trip.petra_confirm")
        if (nodes.any { has(it, offline) }) return TripStep.Done
        if (nodes.any { has(it, prompt) && !exact(it, goOffline) }) {
            nodes.firstOrNull { exact(it, confirm) }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        }
        nodes.firstOrNull { has(it, goOffline) }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        return TripStep.Wait
    }

    fun jeenyStep(root: UiNode, menuOpened: Boolean, policy: EnginePolicy = EnginePolicy.DEFAULT): TripStep {
        val nodes = flatten(root)
        val offline = policy.words("trip.jeeny_offline")
        val end = policy.words("trip.jeeny_end")
        val available = policy.words("trip.jeeny_available")
        val busy = policy.words("trip.jeeny_busy")
        val menu = policy.words("trip.jeeny_menu")
        if (nodes.any { has(it, offline) }) return TripStep.Done
        nodes.firstOrNull { has(it, end) }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        if (nodes.any { has(it, available) }) {
            nodes.firstOrNull { exact(it, busy) }?.let { n -> (clickable(n) ?: coveringSibling(n))?.let { return TripStep.Tap(it) } }
            if (!menuOpened) nodes.firstOrNull { it.description?.lowercase()?.let { d -> menu.any { w -> w in d } } == true }?.let { n -> clickable(n)?.let { return TripStep.Tap(it, menu = true) } }
        }
        return TripStep.Wait
    }

    private fun flatten(root: UiNode): List<UiNode> {
        val out = ArrayList<UiNode>()
        val queue = ArrayDeque<UiNode>().apply { addLast(root) }
        while (queue.isNotEmpty() && out.size < NODE_BUDGET) {
            val n = queue.removeFirst()
            out += n
            // Children past the budget are never read: not fetched either (each is a call to the system, audit M-2).
            for (i in 0 until n.childCount) { if (out.size + queue.size >= NODE_BUDGET) break; runCatching { n.child(i) }.getOrNull()?.let { queue.addLast(it) } }
        }
        return out
    }

    private fun label(n: UiNode) = (n.text ?: n.description).orEmpty().lowercase()
    private fun exact(n: UiNode, words: List<String>) = label(n).trim() in words
    private fun has(n: UiNode, words: List<String>) = label(n).let { l -> words.any { it in l } }

    private fun clickable(node: UiNode): UiNode? {
        var current: UiNode? = node
        var hops = 0
        while (current != null && hops++ < 5) {
            if (current.isClickable && current.isEnabled) return current
            current = runCatching { current!!.parent() }.getOrNull()
        }
        return null
    }

    /** A plain label under a see-through clickable sibling, as Jeeny's menu rows are. */
    private fun coveringSibling(node: UiNode): UiNode? {
        val parent = runCatching { node.parent() }.getOrNull() ?: return null
        val b = node.bounds()
        for (i in 0 until parent.childCount) {
            val s = runCatching { parent.child(i) }.getOrNull() ?: continue
            if (!s.isClickable || !runCatching { s.isEnabled }.getOrDefault(true)) continue
            val o = s.bounds()
            if (b.centerX in o.left..o.right && b.centerY in o.top..o.bottom) return s
        }
        return null
    }
}
