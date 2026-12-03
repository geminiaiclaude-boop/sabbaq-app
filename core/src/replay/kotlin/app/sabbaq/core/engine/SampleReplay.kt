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
        override val description: String? = null,
        /** The parent's index in the sample (audit A1-22), -1 when the sample does not say (samples before it). */
        // Not «parent»: in the engine package (JavaScript) it would clash with parent().
        val parentIndex: Int = -1,
    ) : UiNode {
        internal var parentNode: Node? = null
        internal val kids = ArrayList<Node>()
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

    /**
     * What one read gave: the accept control, the minutes and fare (its bonus included), the destination and payment it
     * read, or why it was not an offer. A draft that changed any of them shows as a change (audit 08 UPG-12: a profile
     * that broke the destination or the payment passed the replay unseen).
     */
    data class Outcome(
        val accept: Boolean, val minutes: Int?, val price: Double?, val trip: Boolean, val miss: String?, val profile: String? = null,
        val destination: String? = null, val payment: Payment = Payment.UNKNOWN,
        /** The accept control's bounds and the screen's height, for the tap-target gate. */
        val acceptBounds: app.sabbaq.core.Bounds? = null, val height: Int = 0,
        /** What the screen was taken for and why (ScreenClassifier), for the replay's report. */
        val screen: ScreenClassifier.ScreenVerdict? = null,
    ) {
        val offer: Boolean get() = accept
    }

    /**
     * Why a screen profile must not be published, from one sample read without it ([before]) and with it ([after]);
     * null when it does no harm there (audit 11 UPG-09: the replay passed a profile that made a trip screen an offer).
     * A screen the built-in reads as no offer and no miss is not an offer (a trip, a chat, a home screen); the profile
     * may not make it one. An offer the built-in reads keeps being an offer at its fare. The tap target stays on the
     * screen and no taller than [maxShare] of it, as the phone's tap rule.
     */
    fun harm(before: Outcome, after: Outcome, maxShare: Double = TapRules().maxTargetShare): String? {
        if (after.offer && (before.trip || after.trip || (!before.offer && before.miss == null))) return "not_an_offer_made_offer"
        if (before.offer && !after.offer) return "offer_lost"
        if (before.offer && after.offer && before.price != null && after.price != null && kotlin.math.abs(before.price - after.price) > 0.001) return "fare_changed"
        val b = after.acceptBounds
        if (after.offer && b != null && after.height > 0) {
            if (b.right <= b.left || b.bottom <= b.top || b.top < 0 || b.bottom > after.height) return "target_off_screen"
            if ((b.bottom - b.top).toDouble() / after.height > maxShare) return "target_too_tall"
        }
        return null
    }

    /**
     * The tree from breadth-first nodes: each node's parent is a node one level up, in order, that
     * contains it (siblings come grouped under their parent in breadth-first order); the first
     * node is the root. Null when the list is empty or does not start at depth 0.
     */
    fun tree(nodes: List<Node>): Node? {
        val root = nodes.firstOrNull()?.takeIf { it.depth == 0 } ?: return null
        // The sample names each node's parent (audit A1-22): the tree as the phone walked it, not guessed from the bounds,
        // which a card sliding off the screen or a container of no size made wrong.
        if (nodes.size > 1 && nodes.drop(1).withIndex().all { (i, n) -> n.parentIndex in 0..i }) {
            for (i in 1 until nodes.size) {
                val n = nodes[i]
                val p = nodes[n.parentIndex]
                p.kids += n
                n.parentNode = p
            }
            return root
        }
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
    /**
     * A field sample's nodes ({t, c, v, k, e, b, d, p}) as the phone wrote them: the read-back summary node
     * («SabbaqRead») left out, and a Compose name in the text is the node's description, as FieldReplay reads it
     * (audit A8-09). One parser for the repair tool and the tests.
     */
    fun nodesOf(nodes: kotlinx.serialization.json.JsonArray): List<Node> = nodes.mapNotNull { n ->
        val m = n as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
        fun s(k: String) = (m[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        fun prim(k: String) = m[k] as? kotlinx.serialization.json.JsonPrimitive
        if (s("c") == "SabbaqRead") return@mapNotNull null
        val b = (m["b"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }
            ?.takeIf { it.size == 4 } ?: return@mapNotNull null
        val t = s("t")
        val named = t != null && Regex("^[a-z]+(_[a-z0-9]+)+$").matches(t)
        Node(if (named) null else t, s("c"), s("v")?.ifEmpty { null }, prim("k")?.content == "true", prim("e")?.content != "false",
            Bounds(b[0], b[1], b[2], b[3]), prim("d")?.content?.toIntOrNull() ?: return@mapNotNull null,
            // The description apart since Gemini 279 #135 («cd»); before it, a tag in «t» was the description.
            s("cd") ?: if (named) t else null, prim("p")?.content?.toIntOrNull() ?: -1)
    }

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
        return Outcome(ride?.acceptNode != null, ride?.minutes, ride?.price, ride?.isActiveRide == true, miss, profile,
            ride?.destination?.takeIf { ride.acceptNode != null }, ride?.payment ?: Payment.UNKNOWN,
            ride?.acceptNode?.let { runCatching { it.bounds() }.getOrNull() }, height, ScreenClassifier.classify(ride, miss))
    }

    /**
     * Reads a notification sample's lines ([ScreenSampler.captureLines]) as the phone's notification path does
     * ([JeenyNotificationReader]) with [config]: an offer has no accept control to tap, so [Outcome.accept] means «an
     * offer the notification path would decide». A trip or online line is [Outcome.trip].
     */
    fun readNotification(lines: List<String>, config: EngineConfig): Outcome {
        val reader = JeenyNotificationReader(config)
        val ride = runCatching { reader.read(lines) }.getOrNull()
        val miss = if (ride == null) reader.lastMiss ?: "error" else reader.lastGap
        return Outcome(ride != null, ride?.minutes, ride?.price, ride == null && reader.lastMiss == "not_offer_screen", miss)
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
