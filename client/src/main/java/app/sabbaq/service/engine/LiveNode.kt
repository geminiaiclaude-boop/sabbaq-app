package app.sabbaq.service.engine

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.UiNode

/** The engine's view of a live accessibility node; the node read is the node tapped. */
class LiveNode(val info: AccessibilityNodeInfo) : UiNode {
    override val text: String? get() = runCatching { info.text?.toString() }.getOrNull()
    override val description: String? get() = runCatching { info.contentDescription?.toString() }.getOrNull()
    override val className: String? get() = runCatching { info.className?.toString() }.getOrNull()
    override val viewId: String? get() = runCatching { info.viewIdResourceName }.getOrNull()
    override val isClickable: Boolean get() = runCatching { info.isClickable }.getOrDefault(false)
    override val isEnabled: Boolean get() = runCatching { info.isEnabled }.getOrDefault(true)
    override val childCount: Int get() = runCatching { info.childCount }.getOrDefault(0)
    override fun child(index: Int): UiNode? = runCatching { info.getChild(index) }.getOrNull()?.let(::LiveNode)
    override fun parent(): UiNode? = runCatching { info.parent }.getOrNull()?.let(::LiveNode)
    override fun bounds(): Bounds {
        val r = Rect()
        runCatching { info.getBoundsInScreen(r) }
        return Bounds(r.left, r.top, r.right, r.bottom)
    }
    override fun findByViewId(viewId: String): List<UiNode> =
        runCatching { info.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull().orEmpty().map(::LiveNode)
    override fun click(): Boolean = runCatching { info.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
    override fun refresh(): Boolean = runCatching { info.refresh() }.getOrDefault(false)
    val packageName: String? get() = runCatching { info.packageName?.toString() }.getOrNull()

    // The same node whatever wrapper holds it (audit A1-26): every parent() and child() makes a new wrapper, so «is this
    // node under that one» compared wrappers and was never true on a phone. AccessibilityNodeInfo is equal by its window
    // and node ids.
    override fun equals(other: Any?): Boolean = other is LiveNode && runCatching { info == other.info }.getOrDefault(false)
    override fun hashCode(): Int = runCatching { info.hashCode() }.getOrDefault(0)
    override val isCheckable: Boolean get() = runCatching { info.isCheckable }.getOrDefault(false)
    override val isChecked: Boolean get() = runCatching { info.isChecked }.getOrDefault(false)
    override val isSelected: Boolean get() = runCatching { info.isSelected }.getOrDefault(false)
    override val stateText: String? get() =
        if (android.os.Build.VERSION.SDK_INT >= 30) runCatching { info.stateDescription?.toString() }.getOrNull() else null

    /** Scrolls the first scrollable view under this node forward. */
    override fun scrollForward(): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { addLast(info) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 200) {
            val n = queue.removeFirst()
            if (runCatching { n.isScrollable }.getOrDefault(false)) return runCatching { n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }.getOrDefault(false)
            for (i in 0 until runCatching { n.childCount }.getOrDefault(0)) runCatching { n.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
        }
        return false
    }
}
