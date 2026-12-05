package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * One frame of the tree read once (audit 08 UPG-07, 12 §2.3): with a live screen profile the profile and the built-in
 * reader both walked the live tree, and every property of every node is a call to the system (a node seen twice was
 * read twice, and the two walks could see two moments of a card being drawn). Each node's properties and children are
 * read the first time they are asked for and kept for this frame only; a tap goes to the node itself ([inner]), and
 * [refresh] reads the live node again.
 */
class SnapshotNode private constructor(val inner: UiNode, private val parentNode: SnapshotNode?) : UiNode {
    override val text: String? by lazy { inner.text }
    override val description: String? by lazy { inner.description }
    override val className: String? by lazy { inner.className }
    override val viewId: String? by lazy { inner.viewId }
    override val isClickable: Boolean by lazy { inner.isClickable }
    override val isEnabled: Boolean by lazy { inner.isEnabled }
    override val childCount: Int by lazy { inner.childCount }
    private val bounds: Bounds by lazy { inner.bounds() }
    private val children = HashMap<Int, SnapshotNode?>()

    override fun child(index: Int): UiNode? = children.getOrPut(index) { inner.child(index)?.let { SnapshotNode(it, this) } }
    override fun parent(): UiNode? = parentNode ?: inner.parent()?.let { SnapshotNode(it, null) }
    override fun bounds(): Bounds = bounds
    override fun findByViewId(viewId: String): List<UiNode> = inner.findByViewId(viewId)
    override fun click(): Boolean = inner.click()
    override fun refresh(): Boolean = inner.refresh()
    override val isCheckable: Boolean get() = inner.isCheckable
    override val isChecked: Boolean get() = inner.isChecked
    override val isSelected: Boolean get() = inner.isSelected
    override val stateText: String? get() = inner.stateText
    override fun scrollForward(): Boolean = inner.scrollForward()

    override fun equals(other: Any?): Boolean = other is SnapshotNode && other.inner == inner
    override fun hashCode(): Int = inner.hashCode()

    companion object {
        fun of(root: UiNode): SnapshotNode = root as? SnapshotNode ?: SnapshotNode(root, null)

        /** The live node behind a node read from a snapshot, so the tap and the host's own checks see the real node. */
        fun live(node: UiNode?): UiNode? = (node as? SnapshotNode)?.inner ?: node
    }
}
