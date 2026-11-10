package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/** A place to touch when the control has no view of its own: every click fails, so the ladder ends in a gesture there. */
class PointTarget(private val area: Bounds) : UiNode {
    override val text: String? = null
    override val description: String? = null
    override val className: String? = null
    override val viewId: String? = null
    override val isClickable = false
    override val isEnabled = true
    override val childCount = 0
    override fun child(index: Int): UiNode? = null
    override fun parent(): UiNode? = null
    override fun bounds(): Bounds = area
    override fun findByViewId(viewId: String): List<UiNode> = emptyList()
    override fun click() = false
}
