package app.sabbaq.core.engine

/** What to do on the other ride app's screen now. */
sealed class TripStep {
    object Done : TripStep()
    object Wait : TripStep()
    class Tap(val node: UiNode) : TripStep()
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

    private val PETRA_GO_OFFLINE = listOf("انتقل إلى وضع عدم الإتاحة", "الانتقال إلى وضع عدم الإتاحة", "go offline")
    private val PETRA_CONFIRM = listOf("تأكيد", "confirm")
    private val PETRA_OFFLINE = listOf("أنا غير متاح", "انتقل إلى وضع الإتاحة", "الانتقال إلى وضع الإتاحة", "go online")
    private val PETRA_PROMPT = listOf("عدم الإتاحة", "unavailable", "offline")
    private val JEENY_AVAILABLE = listOf("أنت متاح الآن", "you are available now")
    private val JEENY_BUSY = listOf("مشغول", "busy")
    private val JEENY_END = listOf("إنهاء الاتصال", "انهاء الاتصال", "end connection")
    private val JEENY_OFFLINE = listOf("أنت غير متاح الآن", "انت غير متاح الآن", "you are unavailable")
    private const val JEENY_ARROW = "arrow icon"

    fun otherApp(accepted: RideApp): RideApp? = when (accepted) {
        RideApp.JEENY -> RideApp.PETRA
        RideApp.PETRA -> RideApp.JEENY
        RideApp.BOLT -> null
    }

    fun petraStep(root: UiNode): TripStep {
        val nodes = flatten(root)
        if (nodes.any { label(it).let { l -> PETRA_OFFLINE.any { w -> w in l } } }) return TripStep.Done
        if (nodes.any { label(it).let { l -> PETRA_PROMPT.any { w -> w in l } } && exact(it, PETRA_GO_OFFLINE).not() }) {
            nodes.firstOrNull { exact(it, PETRA_CONFIRM) }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        }
        nodes.firstOrNull { label(it).let { l -> PETRA_GO_OFFLINE.any { w -> w in l } } }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        return TripStep.Wait
    }

    fun jeenyStep(root: UiNode, menuOpened: Boolean): TripStep {
        val nodes = flatten(root)
        if (nodes.any { label(it).let { l -> JEENY_OFFLINE.any { w -> w in l } } }) return TripStep.Done
        nodes.firstOrNull { label(it).let { l -> JEENY_END.any { w -> w in l } } }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        if (nodes.any { label(it).let { l -> JEENY_AVAILABLE.any { w -> w in l } } }) {
            nodes.firstOrNull { exact(it, JEENY_BUSY) }?.let { n -> (clickable(n) ?: coveringSibling(n))?.let { return TripStep.Tap(it) } }
            if (!menuOpened) nodes.firstOrNull { it.description?.lowercase()?.contains(JEENY_ARROW) == true }?.let { n -> clickable(n)?.let { return TripStep.Tap(it) } }
        }
        return TripStep.Wait
    }

    private fun flatten(root: UiNode): List<UiNode> {
        val out = ArrayList<UiNode>()
        val queue = ArrayDeque<UiNode>().apply { addLast(root) }
        while (queue.isNotEmpty() && out.size < NODE_BUDGET) {
            val n = queue.removeFirst()
            out += n
            for (i in 0 until n.childCount) runCatching { n.child(i) }.getOrNull()?.let { queue.addLast(it) }
        }
        return out
    }

    private fun label(n: UiNode) = (n.text ?: n.description).orEmpty().lowercase()
    private fun exact(n: UiNode, words: List<String>) = label(n).trim() in words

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
            if (!s.isClickable) continue
            val o = s.bounds()
            if (b.centerX in o.left..o.right && b.centerY in o.top..o.bottom) return s
        }
        return null
    }
}
