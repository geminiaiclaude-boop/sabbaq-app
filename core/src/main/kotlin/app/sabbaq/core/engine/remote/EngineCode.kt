package app.sabbaq.core.engine.remote

import app.sabbaq.core.Bounds
import app.sabbaq.core.Platform
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineConfigStore
import app.sabbaq.core.engine.FramePlan
import app.sabbaq.core.engine.LearnedOfferIds
import app.sabbaq.core.engine.OfferFlow
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.PostAcceptOutcome
import app.sabbaq.core.engine.PostAcceptVerifier
import app.sabbaq.core.engine.Payment
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.ReaderWarmup
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.UiNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The remote engine's boundary (docs/REMOTE_ENGINE_CODE.md; owner 2026-11-17: «المحرك يصلح عن بعد في جميع الجوانب»).
 * The same Kotlin runs built into the app and, compiled to JavaScript, in the phone's V8 sandbox where a signed newer
 * version replaces it with no update. Between the two only data passes:
 *
 * - the app sends the ride app's screen as a node list ([encodeTree]): each node with its parent's index, so the
 *   engine works on the very tree the app read, never a guess at its shape;
 * - the engine answers with its reading ([read]): the offer's fields and the INDEX of the node to tap, so the app taps
 *   the live node that was read ([decodeRide]), never a re-resolved copy.
 *
 * [API] is the contract's version: an engine built for another one is refused by the app.
 */
object EngineCode {
    const val API = 1

    private val json = Json { ignoreUnknownKeys = true }

    // ---- The app's side: the screen out, the answer in.

    /** The screen as the engine reads it: every node to [maxNodes], parents before children; the nodes in the same order. */
    fun encodeTree(root: UiNode, maxNodes: Int): Pair<String, List<UiNode>> {
        val nodes = ArrayList<UiNode>()
        val parents = ArrayList<Int>()
        val queue = ArrayDeque<Pair<UiNode, Int>>()
        queue.addLast(root to -1)
        while (queue.isNotEmpty() && nodes.size < maxNodes) {
            val (n, parent) = queue.removeFirst()
            val index = nodes.size
            nodes += n; parents += parent
            for (i in 0 until n.childCount) { if (nodes.size + queue.size >= maxNodes) break; n.child(i)?.let { queue.addLast(it to index) } }
        }
        // Written as text in one pass (audit 10 UPG-06): the same characters a JSON tree of 2000 objects printed, without
        // building those objects for every screen.
        val out = StringBuilder(nodes.size * 96)
        out.append('[')
        nodes.forEachIndexed { i, n ->
            if (i > 0) out.append(',')
            out.append("{\"p\":").append(parents[i])
            n.text?.let { out.append(",\"t\":").append(quoted(it)) }
            n.description?.let { out.append(",\"ds\":").append(quoted(it)) }
            n.className?.let { out.append(",\"c\":").append(quoted(it)) }
            n.viewId?.let { out.append(",\"v\":").append(quoted(it)) }
            if (n.isClickable) out.append(",\"k\":1")
            if (!n.isEnabled) out.append(",\"e\":0")
            if (n.isCheckable) out.append(",\"ck\":1")
            if (n.isChecked) out.append(",\"cd\":1")
            if (n.isSelected) out.append(",\"se\":1")
            n.stateText?.let { out.append(",\"st\":").append(quoted(it)) }
            val b = n.bounds()
            out.append(",\"b\":[").append(b.left).append(',').append(b.top).append(',').append(b.right).append(',').append(b.bottom).append("]}")
        }
        out.append(']')
        return out.toString() to nodes
    }

    /** A JSON string literal, escaped as the serializer escapes it. */
    private fun quoted(s: String): String = JsonPrimitive(s).toString()

    /** The engine's answer as the app uses it: the accept node is the app's own live node at the index the engine named. */
    fun decodeRide(answer: String, nodes: List<UiNode>): Answer {
        val o = json.parseToJsonElement(answer).jsonObject
        val api = o.int("api")
        if (api != API) return Answer(null, "api_mismatch", "api=$api", emptyList())
        val r = o["ride"] as? JsonObject
        val ride = r?.let { rideFrom(it, nodes) }
        val miss = o["miss"] as? JsonObject
        val profiles = (o["profiles"] as? JsonArray).orEmpty().mapNotNull { p -> (p as? JsonArray)?.let { a -> a.str(0) to a.str(1) } }
        val plan = o["plan"] as? JsonObject
        return Answer(ride, miss?.str("reason"), miss?.str("detail"), profiles,
            holdMs = plan?.let { it.dbl("hold")?.toLong() }, reread = plan?.let { (it["reread"] as? JsonPrimitive)?.booleanOrNull },
            priceHoldMs = plan?.dbl("ph")?.toLong(), destinationHoldMs = plan?.dbl("dh")?.toLong())
    }

    /** A ride as [read] writes it; its "accept" is an index into [nodes], the read's own nodes. */
    fun rideFrom(it: JsonObject, nodes: List<UiNode>): ParsedRide {
            val accept = it.int("accept")?.takeIf { i -> i in nodes.indices }?.let { i -> nodes[i] }
            return ParsedRide(
                price = it.dbl("price"), minutes = it.int("minutes"), destination = it.str("destination"), acceptNode = accept,
                addressAmbiguous = it.bool("addressAmbiguous"), clickX = it.int("clickX") ?: 0, clickY = it.int("clickY") ?: 0,
                isActiveRide = it.bool("isActiveRide"), addresses = it.strings("addresses"), pickup = it.str("pickup"),
                payment = runCatching { Payment.valueOf(it.str("payment") ?: "UNKNOWN") }.getOrDefault(Payment.UNKNOWN),
                // An older package sends no «paymentSeen»: its unknown payment then never refuses (the safe side).
                paymentSeen = it.bool("paymentSeen"),
                rating = it.dbl("rating"), waitAndSave = it.bool("waitAndSave"), acceptViewId = it.str("acceptViewId"),
                priceViewId = it.str("priceViewId"), timeViewId = it.str("timeViewId"), fromFastIds = it.bool("fromFastIds"),
                aborted = it.bool("aborted"), nodesVisited = it.int("nodesVisited") ?: 0,
                markers = (it["markers"] as? JsonArray).orEmpty().mapNotNull { m -> (m as? JsonArray)?.let { a -> intArrayOf(a.int(0), a.int(1)) } },
                acceptWord = it.int("acceptWord") ?: -1, provider = it.str("provider") ?: "jeeny", priceSource = it.str("priceSource").orEmpty(),
                minutesSource = it.str("minutesSource").orEmpty(), profileId = it.str("profileId"),
                // The card's distances and its «no destination» (reports 31-04, 32-04): an older package sends none.
                pickupKm = it.dbl("pickupKm"), tripMinutes = it.int("tripMinutes"), tripKm = it.dbl("tripKm"),
                explicitNoDestination = it.bool("explicitNoDestination"),
                decided = (it["decided"] as? JsonObject)?.let(::decisionFrom),
            )
    }

    /** A decision as the package writes it: {"accept","price","time","dest","reason","diag","zones"}. */
    fun decisionFrom(d: JsonObject): Decision =
        Decision(d.bool("accept"), d.bool("price"), d.bool("time"), d.bool("dest"), d.str("reason"), d.str("diag"), zoneStage = d.bool("zones"))

    /** A pending tap as the package's host writes it (EngineHooks.HOST). */
    fun pendingFrom(p: JsonObject): app.sabbaq.core.engine.PendingRide = app.sabbaq.core.engine.PendingRide(
        price = p.dbl("price"), minutes = p.int("minutes"), destination = p.str("destination"), identity = p.int("identity") ?: 0,
        detectedAtMs = p.dbl("detectedAtMs")?.toLong() ?: 0L, clickedAtMs = p.dbl("clickedAtMs")?.toLong() ?: 0L,
        delayMs = p.dbl("delayMs")?.toLong() ?: 0L, tapX = p.int("tapX") ?: 0, tapY = p.int("tapY") ?: 0, provider = p.str("provider") ?: "jeeny",
    ).apply {
        // What the package's late capture read after the tap (AcceptHost.lateCapture); an older package sends none.
        latePrice = p.dbl("latePrice")
        lateDestination = p.str("lateDestination")
    }

    /** What the engine read: the offer (or trip screen), else the miss it reported; and each screen profile's outcome. */
    /** The host protocol this engine's AcceptHost speaks: 2 numbers its answers ("seq") and reads the phone's clock ("mono"). */
    const val HOST_PROTOCOL = 2

    /** What the phone may use with this engine (the phone sends what it speaks; the answer is the engine's own). */
    val FEATURES = listOf("mono_clock", "answer_seq", "background_window", "root_first", "refresh_click", "late_capture",
        "instant_turbo", "plan_parts", "self_test")

    /** The handshake's answer: the bridge, the newest policy schema, the host protocol and the features (engineHandshake). */
    fun handshake(hostJson: String): String {
        val host = runCatching { json.parseToJsonElement(hostJson).jsonObject }.getOrNull()
        val hostFeatures = (host?.get("features") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
        return buildJsonObject {
            put("api", API)
            put("schema", EnginePolicy.SCHEMA)
            put("host", HOST_PROTOCOL)
            // Only what both speak when the phone said what it speaks; everything this engine has otherwise.
            put("features", buildJsonArray { FEATURES.filter { hostFeatures == null || it in hostFeatures }.forEach { add(JsonPrimitive(it)) } })
        }.toString()
    }

    /** The hook points this package answers, comma-separated (EngineHooks.points). */
    fun hookPoints(): String = app.sabbaq.core.engine.EngineHooks.points.sorted().joinToString(",")

    /** The package's answer at one of the cycle's decision points (EngineHooks); "null" keeps the phone's decision. */
    fun hook(point: String, inputJson: String): String {
        val input = runCatching { json.parseToJsonElement(inputJson).jsonObject }.getOrNull() ?: return "null"
        // The whole cycle, when this package runs it (EngineHooks.HOST in EngineHooks.points).
        if (point == app.sabbaq.core.engine.EngineHooks.HOST && point in app.sabbaq.core.engine.EngineHooks.points)
            return runCatching { host.handle(input).toString() }.getOrDefault("null")
        return app.sabbaq.core.engine.EngineHooks.answer(point, input, config)?.toString() ?: "null"
    }

    /** The package's accept cycle (EngineHooks.HOST), on the settings and policy configured here. */
    var host: AcceptHost = AcceptHost({ config })
        private set

    /** A fresh accept cycle, for a replayed session (scripts/engine_repair/session_check.js); the phone never calls it. */
    fun resetHost(): String { host = AcceptHost({ config }); return "ok" }

    /** After a tap: whether the screen confirms the trip, still shows the offer, or says nothing (PostAcceptVerifier). */
    fun verify(app: String, appVersion: String?, treeJson: String): String {
        val nodes = decodeTree(treeJson)
        val rideApp = RideApp.entries.firstOrNull { it.name.equals(app, ignoreCase = true) }
        val outcome = nodes.firstOrNull()?.let { PostAcceptVerifier.verify(it, config.policy, rideApp, appVersion) } ?: PostAcceptOutcome.Inconclusive
        return buildJsonObject {
            put("api", API)
            when (outcome) {
                is PostAcceptOutcome.Confirmed -> { put("outcome", "confirmed"); outcome.pickupAddress?.let { put("pickup", it) } }
                PostAcceptOutcome.StillOffer -> put("outcome", "still_offer")
                else -> put("outcome", "inconclusive")
            }
        }.toString()
    }

    /** [verify]'s answer on the phone; null when the package answered for another boundary. */
    fun decodeVerify(answer: String): PostAcceptOutcome? {
        val o = json.parseToJsonElement(answer).jsonObject
        if (o.int("api") != API) return null
        return when (o.str("outcome")) {
            "confirmed" -> PostAcceptOutcome.Confirmed(o.str("pickup"))
            "still_offer" -> PostAcceptOutcome.StillOffer
            else -> PostAcceptOutcome.Inconclusive
        }
    }

    data class Answer(val ride: ParsedRide?, val missReason: String?, val missDetail: String?, val profiles: List<Pair<String, String>>,
                      /** The package's plan for this frame; null from a package without one, and the phone's FramePlan applies. */
                      val holdMs: Long? = null, val reread: Boolean? = null,
                      /**
                       * The fare's and the destination's parts of [holdMs] (audit 10 UPG-10): the phone told them apart from
                       * its own plan, so a wait only the package's newer rules make was counted as neither. Null from an
                       * older package.
                       */
                      val priceHoldMs: Long? = null, val destinationHoldMs: Long? = null)

    // ---- The engine's side.

    private var config: EngineConfig = EngineConfig()
    // The offer's ids learnt from this package's own reads, by OfferFlow's rule, so the fast read works here as on the
    // phone (audit A2-07: the package always read without them). Forgotten with every new configuration.
    private var learnedIds: LearnedOfferIds? = null
    private var fastPathMisses = 0

    /** The driver's settings ([EngineConfigStore] JSON) and the engine policy ({"version", "body"}, or empty for none). */
    fun configure(configJson: String, policyJson: String): String {
        val base = EngineConfigStore.decode(configJson) ?: return "bad_config"
        val policy = if (policyJson.isBlank()) EnginePolicy.DEFAULT
            else EnginePolicy.parse(json.parseToJsonElement(policyJson).jsonObject).getOrElse { return "bad_policy" }
        config = base.copy(policy = policy)
        learnedIds = null
        fastPathMisses = 0
        // The package's own copy of the ride-app routing: a policy's «apps.*_packages» are known to AcceptHost too
        // (RideApps.of, trip mode's packages), as the phone's runtime knows them.
        RideApps.usePolicy(policy)
        return "ok"
    }

    private fun learn(parsed: ParsedRide?) {
        val a = parsed?.acceptViewId
        val p = parsed?.priceViewId
        val t = parsed?.timeViewId
        if (!a.isNullOrBlank() && !p.isNullOrBlank() && !t.isNullOrBlank()) {
            fastPathMisses = 0
            learnedIds = LearnedOfferIds(a, p, t)
            return
        }
        if (learnedIds != null && parsed?.acceptNode == null && ++fastPathMisses >= OfferFlow.FAST_PATH_MISS_LIMIT) {
            learnedIds = null
            fastPathMisses = 0
        }
    }

    /** One screen of [app] read with the configured settings; the answer [decodeRide] takes. */
    fun read(app: String, appVersion: String?, screenHeight: Int, treeJson: String, minutesSettled: Boolean, collectAddresses: Boolean,
             elapsedMs: Long = 0L, priceHolds: Int = 0, rereads: Int = 0, waiting: Boolean = false): String {
        val nodes = decodeTree(treeJson)
        val index = NodeIndex(nodes)
        var missReason: String? = null
        var missDetail: String? = null
        val profiles = ArrayList<Pair<String, String>>()
        val rideApp = RideApp.entries.firstOrNull { it.name.equals(app, ignoreCase = true) } ?: RideApp.JEENY
        val ride = nodes.firstOrNull()?.let { root ->
            RideApps.read(rideApp, root, screenHeight, config, learnedIds.takeIf { rideApp == RideApp.JEENY }, { Platform.nowMs() },
                collectAddresses = collectAddresses, minutesSettled = minutesSettled,
                onMiss = { r, d -> missReason = r; missDetail = d }, appVersion = appVersion,
                onProfile = { id, what -> profiles += id to what })
        }
        if (rideApp == RideApp.JEENY) learn(ride)
        return buildJsonObject {
            put("api", API)
            put("ride", ride?.let { encodeRide(it, index) } ?: JsonNull)
            if (missReason != null) put("miss", buildJsonObject { put("reason", missReason); put("detail", missDetail) })
            // The frame's next step (FramePlan): wait for a fare or destination, or read a half-read offer again.
            put("plan", buildJsonObject {
                val (priceHold, destinationHold) = FramePlan.holdParts(ride, config, elapsedMs, priceHolds, waiting)
                put("hold", maxOf(priceHold, destinationHold))
                put("ph", priceHold)
                put("dh", destinationHold)
                put("reread", FramePlan.reread(ride, missReason, missDetail, rereads, config, waiting))
            })
            put("profiles", buildJsonArray { profiles.forEach { (id, what) -> add(buildJsonArray { add(JsonPrimitive(id)); add(JsonPrimitive(what)) }) } })
        }.toString()
    }

    /**
     * The phone's load check run where the package is signed (audit 10 UPG-11): each made-up offer of ReaderWarmup goes
     * through the wire as the phone sends a screen and is read with the default settings; "ok", else the first ride app
     * whose screen did not read as an offer with its fare (the phone's own self-test fails the package the same way).
     */
    fun selfTest(): String {
        val saved = config
        return try {
            config = EngineConfig()
            for ((app, screen) in ReaderWarmup.screens) {
                val (tree, _) = encodeTree(screen, 2000)
                val answer = json.parseToJsonElement(read(app.name.lowercase(), null, 2400, tree, minutesSettled = true, collectAddresses = false)).jsonObject
                val ride = answer["ride"] as? JsonObject
                if (ride == null || (ride.int("accept") ?: -1) < 0 || ride.dbl("price") == null) return "selftest_${app.name.lowercase()}"
            }
            "ok"
        } finally {
            config = saved
        }
    }

    // The caller's own conditions and, when it already decided, its decision (Gemini 279 #13: the package's host read the
    // global config and decided every offer again for each report).
    /**
     * A node's place in the screen it was read from, without a table built for every frame (Gemini 279 #123): a node
     * decoded from the wire carries its own index; any other node is looked up only when asked.
     */
    class NodeIndex(private val nodes: List<UiNode>) : AbstractMap<UiNode, Int>() {
        override fun get(key: UiNode): Int? =
            (key as? WireNode)?.wireIndex?.takeIf { it in nodes.indices && nodes[it] === key }
                ?: nodes.indexOfFirst { it === key }.takeIf { it >= 0 }
        override fun containsKey(key: UiNode): Boolean = get(key) != null
        override val entries: Set<Map.Entry<UiNode, Int>> by lazy {
            nodes.mapIndexed { i, n -> object : Map.Entry<UiNode, Int> { override val key = n; override val value = i } }.toSet()
        }
    }

    internal fun encodeRide(r: ParsedRide, index: Map<UiNode, Int>, cfg: EngineConfig = config, known: Decision? = null): JsonObject = buildJsonObject {
        r.price?.let { put("price", it) }
        r.minutes?.let { put("minutes", it) }
        r.destination?.let { put("destination", it) }
        put("accept", r.acceptNode?.let { index[it] } ?: -1)
        put("addressAmbiguous", r.addressAmbiguous); put("clickX", r.clickX); put("clickY", r.clickY)
        put("isActiveRide", r.isActiveRide)
        put("addresses", buildJsonArray { r.addresses.forEach { add(JsonPrimitive(it)) } })
        r.pickup?.let { put("pickup", it) }
        put("payment", r.payment.name)
        put("paymentSeen", r.paymentSeen)
        r.rating?.let { put("rating", it) }
        put("waitAndSave", r.waitAndSave)
        r.acceptViewId?.let { put("acceptViewId", it) }
        r.priceViewId?.let { put("priceViewId", it) }
        r.timeViewId?.let { put("timeViewId", it) }
        put("fromFastIds", r.fromFastIds); put("aborted", r.aborted); put("nodesVisited", r.nodesVisited)
        put("markers", buildJsonArray { r.markers.forEach { m -> add(buildJsonArray { add(JsonPrimitive(m[0])); add(JsonPrimitive(m[1])) }) } })
        put("acceptWord", r.acceptWord); put("provider", r.provider); put("priceSource", r.priceSource); put("minutesSource", r.minutesSource)
        r.profileId?.let { put("profileId", it) }
        r.pickupKm?.let { put("pickupKm", it) }
        r.tripMinutes?.let { put("tripMinutes", it) }
        r.tripKm?.let { put("tripKm", it) }
        put("explicitNoDestination", r.explicitNoDestination)
        // The driver's conditions decided here, with the code that read the offer: a fix to them is a fix to this package.
        if (r.acceptNode != null && !r.isActiveRide) (known ?: runCatching { DecisionEngine.conditions(r, cfg, r.provider == "bolt") }.getOrNull())?.let { d ->
            put("decided", buildJsonObject {
                put("accept", d.accept); put("price", d.matchedPrice); put("time", d.matchedTime); put("dest", d.matchedDestination)
                d.reason?.let { put("reason", it) }; d.diagnostic?.let { put("diag", it) }; put("zones", d.zoneStage)
            })
        }
    }

    /** The app's node list back to a tree the readers walk; a node's parent always comes before it. */
    /**
     * The screen [encodeTree] wrote. In the package the interpreter's own JSON reader builds it (TreeDecode, audit 10
     * UPG-06: the engine's own reader in JavaScript was about ten times slower); elsewhere the serializer's.
     */
    fun decodeTree(treeJson: String): List<WireNode> =
        TreeDecode.fast(treeJson) ?: decodeTree(json.parseToJsonElement(treeJson).jsonArray)

    /** The same screen already parsed: a host input that carries it as an array (EngineHost, audit 10 UPG-06). */
    fun decodeTree(arr: JsonArray): List<WireNode> {
        val out = ArrayList<WireNode>(arr.size)
        for (el in arr) {
            val o = el.jsonObject
            val b = o["b"]?.jsonArray
            val parent = o.int("p")?.takeIf { it in out.indices }?.let { out[it] }
            val node = WireNode(
                text = o.str("t"), description = o.str("ds"), className = o.str("c"), viewId = o.str("v"),
                isClickable = o.int("k") == 1, isEnabled = o.int("e") != 0, isCheckable = o.int("ck") == 1,
                isChecked = o.int("cd") == 1, isSelected = o.int("se") == 1, stateText = o.str("st"),
                rect = if (b != null && b.size == 4) Bounds(b.int(0), b.int(1), b.int(2), b.int(3)) else Bounds(0, 0, 0, 0),
                parentNode = parent, wireIndex = out.size,
            )
            parent?.kids?.add(node)
            out += node
        }
        return out
    }

    /** One node of the app's screen inside the engine: read only; a tap is the app's, on its own live node. */
    class WireNode(
        override val text: String?, override val description: String?, override val className: String?, override val viewId: String?,
        override val isClickable: Boolean, override val isEnabled: Boolean, override val isCheckable: Boolean,
        override val isChecked: Boolean, override val isSelected: Boolean, override val stateText: String?,
        private val rect: Bounds, internal val parentNode: WireNode?,
        /** Its place in the screen it was read with: the index the phone taps by, with no search (audit 10 UPG-06). */
        val wireIndex: Int = -1,
    ) : UiNode {
        internal val kids = ArrayList<WireNode>()
        override val childCount: Int get() = kids.size
        override fun child(index: Int): UiNode? = kids.getOrNull(index)
        override fun parent(): UiNode? = parentNode
        override fun bounds(): Bounds = rect
        override fun click(): Boolean = false
        override fun findByViewId(viewId: String): List<UiNode> {
            val found = ArrayList<UiNode>()
            val stack = ArrayDeque<WireNode>().apply { addLast(this@WireNode) }
            while (stack.isNotEmpty()) { val n = stack.removeLast(); if (n.viewId == viewId) found += n; n.kids.asReversed().forEach { stack.addLast(it) } }
            return found
        }
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.dbl(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.strings(k: String) = (this[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    // A short array from a package reads as missing, never as an error that counts against the package (audit 01 M-2).
    private fun JsonArray.int(i: Int): Int = (getOrNull(i) as? JsonPrimitive)?.intOrNull ?: 0
    private fun JsonArray.str(i: Int): String = (getOrNull(i) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
