package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * One live node of a ride app's accessibility tree. The service wraps the platform node and the
 * tests use plain fakes, so the reader, the decision and the flow are pure and unit-testable while
 * the node that gets tapped is the very node that was read (never a re-resolved copy). Two wrappers of the same
 * platform node are equal: parent() and child() may return new wrappers (LiveNode, audit A1-26).
 */
interface UiNode {
    val text: String?
    val description: String?
    val className: String?
    val viewId: String?
    val isClickable: Boolean
    val isEnabled: Boolean
    val childCount: Int
    fun child(index: Int): UiNode?
    fun parent(): UiNode?
    fun bounds(): Bounds

    /** Every node whose resource id equals [viewId], searched from this node. */
    fun findByViewId(viewId: String): List<UiNode>

    /** Accessibility click on this node itself. */
    fun click(): Boolean

    /** Reads this node again from the live window; false when it no longer exists. A node with nothing live behind it stays valid. */
    fun refresh(): Boolean = true

    /** Switch and selection state, for reading the phone's own settings screens (DeviceSetup). */
    val isCheckable: Boolean get() = false
    val isChecked: Boolean get() = false
    val isSelected: Boolean get() = false
    val stateText: String? get() = null
    fun scrollForward(): Boolean = false
}
