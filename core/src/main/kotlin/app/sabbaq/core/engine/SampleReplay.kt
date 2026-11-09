package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * Reads a screen sample the phones sent (ScreenSampler: redacted, breadth-first, with depths) with
 * the real readers, so the administration sees what a draft engine policy changes on screens from
 * the field before any phone gets it. Words the sampler redacted (addresses, names) stay shapes;
 * numbers, known words and button labels are as they were.
 */
object SampleReplay {
    class Node(
        override val text: String?,
        override val className: String?,
        override val viewId: String?,
        override val isClickable: Boolean,
        override val isEnabled: Boolean,
        private val rect: Bounds,
        val depth: Int,
    ) : UiNode {
        internal var parentNode: Node? = null
        internal val kids = ArrayList<Node>()
        override val description: String? get() = null
        override val childCount: Int get() = kids.size
        override fun child(index: Int): UiNode? = kids.getOrNull(index)
        override fun parent(): UiNode? = parentNode
        override fun bounds(): Bounds = rect
        override fun click(): Boolean = false
        override fun findByViewId(viewId: String): List<UiNode> {
            val out = ArrayList<UiNode>()
            val queue = ArrayDeque<Node>().apply { addLast(this@Node) }
            while (queue.isNotEmpty()) { val n = queue.removeFirst(); if (n.viewId == viewId) out += n; queue.addAll(n.kids) }
            return out
        }
    }

    /** What one read gave: the accept control, the minutes and fare, or why it was not an offer. */
    data class Outcome(val accept: Boolean, val minutes: Int?, val price: Double?, val trip: Boolean, val miss: String?, val profile: String? = null) {
        val offer: Boolean get() = accept
    }

    /**
     * The tree from breadth-first nodes: each node's parent is a node one level up, in order, that
     * contains it (siblings come grouped under their parent in breadth-first order); the first
     * node is the root. Null when the list is empty or does not start at depth 0.
     */
    fun tree(nodes: List<Node>): Node? {
        val root = nodes.firstOrNull()?.takeIf { it.depth == 0 } ?: return null
        val byDepth = nodes.groupBy { it.depth }
        for (d in 1..(byDepth.keys.maxOrNull() ?: 0)) {
            val parents = byDepth[d - 1].orEmpty()
            if (parents.isEmpty()) break
            var p = 0
            for (n in byDepth[d].orEmpty()) {
                // Move on to a later parent only when it holds this node and the current one does not.
                var q = p
                while (q < parents.size && !contains(parents[q].bounds(), n.bounds())) q++
                if (q < parents.size && !contains(parents[p].bounds(), n.bounds())) p = q
                parents[p].kids += n
                n.parentNode = parents[p]
            }
        }
        return root
    }

    /** Reads [root] as the [provider]'s reader would with [config] (its engine policy, and the screen profiles for [appVersion]). */
    fun read(root: Node, provider: String, config: EngineConfig, appVersion: String? = null): Outcome {
        val app = when (provider) { "bolt" -> RideApp.BOLT; "petra" -> RideApp.PETRA; else -> RideApp.JEENY }
        val height = maxOf(heightOf(root), 1600)
        var miss: String? = null
        var profile: String? = null
        val ride = runCatching {
            RideApps.read(app, root, height, config.copy(targetApp = TargetApp.entries.first { it.name == app.name }), null, { 0L },
                collectAddresses = true, minutesSettled = true, onMiss = { r, _ -> miss = r },
                appVersion = appVersion, onProfile = { id, what -> profile = "$id:$what" })
        }.getOrElse { miss = "error"; null }
        return Outcome(ride?.acceptNode != null, ride?.minutes, ride?.price, ride?.isActiveRide == true, miss, profile)
    }

    private fun heightOf(root: Node): Int {
        var h = 0
        val queue = ArrayDeque<Node>().apply { addLast(root) }
        while (queue.isNotEmpty()) { val n = queue.removeFirst(); h = maxOf(h, n.bounds().bottom); queue.addAll(n.kids) }
        return h
    }

    private fun contains(outer: Bounds, inner: Bounds): Boolean =
        inner.left >= outer.left && inner.top >= outer.top && inner.right <= outer.right && inner.bottom <= outer.bottom
}
