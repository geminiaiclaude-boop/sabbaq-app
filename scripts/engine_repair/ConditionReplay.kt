import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.DestinationMode
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.LogicMode
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.PaymentMode
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.WaitSaveMode
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Every driver condition, one at a time, on the fleet's real Jeeny offer cards, with the live engine policy (owner
 * 2026-11-24: «نقص من سباق لماذا لم يعرف»). For each card it compares what the card shows (its own texts) with what the
 * reader took, and lists every case where the card shows a field the reader did not take, with the sample id, so each
 * one can be traced to its cause. Usage: ConditionReplay <samples.json> <policy.json>
 */
data class Card(val id: String, val reason: String, val version: String?, val app: String, val nodes: List<SampleReplay.Node>, val texts: List<String>)

val NAME = Regex("^[a-z]+(_[a-z0-9]+)+$")
val FARE = Regex("⃁\\s*[0-9٠-٩]+([.,٫][0-9٠-٩]+)?|[0-9]+([.,][0-9]+)?\\s*(ر\\.س|SAR)")
val MINUTES_NUMBER = Regex("يبعُد\\s*[0-9٠-٩]+\\s*(دقائق|دقيقة|د)|[0-9]+\\s*mins?\\s+away")
val MINUTES_WORD_ONLY = Regex("^يبعُد\\s*دقائق$")

/** A fresh copy each read: tree() links children into the nodes it is given (FieldReplay keeps the same rule). */
fun fresh(nodes: List<SampleReplay.Node>) = nodes.map { n ->
    SampleReplay.Node(n.text, n.className, n.viewId, n.isClickable, n.isEnabled, n.bounds(), n.depth, n.description, n.parent)
}

fun main(args: Array<String>) {
    val cards = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray.mapNotNull { r ->
        val o = r.jsonObject
        val texts = mutableListOf<String>()
        val nodes = o["nodes"]?.jsonArray?.mapNotNull { n ->
            val m = n.jsonObject
            if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
            val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
            val t = m["t"]?.jsonPrimitive?.contentOrNull
            t?.let { texts += it }
            val named = t != null && NAME.matches(t)
            SampleReplay.Node(if (named) null else t, m["c"]?.jsonPrimitive?.contentOrNull,
                m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }, m["k"]?.jsonPrimitive?.boolean ?: false,
                m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]), m["d"]!!.jsonPrimitive.int, if (named) t else null,
                m["p"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1)
        } ?: return@mapNotNull null
        Card(o["id"]!!.jsonPrimitive.content, o["reason"]?.jsonPrimitive?.contentOrNull ?: "", o["target_app_version"]?.jsonPrimitive?.contentOrNull,
            o["app_version"]?.jsonPrimitive?.contentOrNull ?: "", nodes, texts)
    }
    val policy = EnginePolicy.parse(Json.parseToJsonElement(File(args[1]).readText(Charsets.UTF_8)) as JsonObject).getOrThrow()
    val base = EngineConfig(policy = policy)
    // Every condition the driver can switch on, each alone, with a value that makes it decide on a real card.
    val conditions: List<Pair<String, EngineConfig>> = listOf(
        "none" to base,
        "price_min_15" to base.copy(priceEnabled = true, minPrice = 15.0),
        "price_max_10" to base.copy(priceEnabled = true, maxPrice = 10.0),
        "time_max_5" to base.copy(timeEnabled = true, maxTime = 5),
        "time_min_3" to base.copy(timeEnabled = true, minTime = 3),
        "price_or_time" to base.copy(priceEnabled = true, minPrice = 15.0, timeEnabled = true, maxTime = 5, logicMode = LogicMode.OR),
        "bypass_time_by_price" to base.copy(timeEnabled = true, maxTime = 3, bypassTimeEnabled = true, bypassTimePrice = 15.0),
        "dest_include_word" to base.copy(destCheckEnabled = true, destKeywords = "مطار,airport", destHomeMode = DestinationMode.INCLUDE),
        "dest_include_reject_unknown" to base.copy(destCheckEnabled = true, destKeywords = "مطار,airport", destIncludeRejectOnUnknown = true),
        "dest_exclude_word" to base.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "مطار,airport"),
        "dest_exclude_reject_unknown" to base.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "مطار,airport", destExcludeRejectOnUnknown = true),
        "no_dest_sniping_off" to base.copy(snipingNoDest = false, priceEnabled = true, minPrice = 1.0),
        "payment_cash" to base.copy(paymentFilterMode = PaymentMode.CASH),
        "payment_cash_reject_unknown" to base.copy(paymentFilterMode = PaymentMode.CASH, paymentRejectOnUnknown = true),
        "payment_card_reject_unknown" to base.copy(paymentFilterMode = PaymentMode.CARD, paymentRejectOnUnknown = true),
        "rating_4_5_reject_unknown" to base.copy(ratingFilterEnabled = true, minRating = 4.5, ratingRejectOnUnknown = true),
        "wait_save_exclude" to base.copy(waitSaveFilterMode = WaitSaveMode.EXCLUDE),
    )
    val offers = cards.filter { c -> c.texts.any { it.startsWith("قبول العرض") } || c.texts.any { it == "ride_offer_btn_accept" } }
    println("samples ${cards.size}, offer cards ${offers.size}")
    val misses = LinkedHashMap<String, MutableList<String>>()
    fun miss(kind: String, c: Card, note: String) { misses.getOrPut(kind) { mutableListOf() } += "${c.id}(${c.reason},${c.app.takeLast(9)},${c.version}) $note" }
    val outcome = LinkedHashMap<String, LinkedHashMap<String, Int>>()
    for (c in offers) {
        val root = SampleReplay.tree(fresh(c.nodes)) ?: run { miss("no_tree", c, ""); null } ?: continue
        val h = maxOf(root.bounds().bottom, 1)
        val showsFare = c.texts.any { FARE.containsMatchIn(it) }
        val showsMinutes = c.texts.any { MINUTES_NUMBER.containsMatchIn(it) }
        val showsMinutesWord = c.texts.any { MINUTES_WORD_ONLY.matches(it.trim()) }
        val showsDropoff = c.texts.any { it == "ride_offer_icon_dropoff" }
        val showsBonus = c.texts.any { "مكافأة" in it }
        var full: ParsedRide? = null
        for ((name, cfg) in conditions) {
            var why: String? = null
            val ride = RideApps.read(RideApp.JEENY, SampleReplay.tree(fresh(c.nodes))!!, h, cfg, null, { 0L },
                collectAddresses = true, minutesSettled = true, appVersion = c.version, onMiss = { r, d -> why = "$r ${d.orEmpty()}" })
            val o = outcome.getOrPut(name) { LinkedHashMap() }
            if (ride == null || ride.acceptNode == null || ride.isActiveRide) { o.merge("not_offer:${why ?: "-"}".take(60), 1, Int::plus); continue }
            if (name == "none") full = ride
            val d = DecisionEngine.decide(ride, cfg)
            o.merge(if (d.accept) "accept" else "reject:${d.reason}", 1, Int::plus)
            if (cfg.priceFilterOn && d.accept && ride.price == null) miss("accepted_without_fare_under_price_condition", c, "cond=$name pf=${ride.profileId}")
            if (cfg.timeFilterOn && d.accept && ride.minutes == null) miss("accepted_without_minutes_under_time_condition", c, "cond=$name src=${ride.minutesSource}")
            if (name == "no_dest_sniping_off" && !d.accept) miss("destination_not_taken", c,
                "price=${ride.price} src=${ride.priceSource} min=${ride.minutes} pf=${ride.profileId} addrs=${ride.addresses} amb=${ride.addressAmbiguous} texts=${c.texts.filter { it.length > 6 && !NAME.matches(it) }.take(12)}")
        }
        val r = full
        if (r == null) { miss("offer_not_read", c, ""); continue }
        if (showsFare && r.price == null) miss("fare_shown_not_read", c, "")
        if (showsMinutes && r.minutes == null) miss("minutes_shown_not_read", c, "src=${r.minutesSource}")
        if (!showsMinutes && showsMinutesWord && r.minutes != null) miss("minutes_invented", c, "m=${r.minutes}")
        if (showsDropoff && r.destination.isNullOrBlank()) miss("dropoff_shown_not_read", c, "addrs=${r.addresses.size} amb=${r.addressAmbiguous}")
        if (showsBonus) miss("bonus_beside_fare", c, "price=${r.price} texts=${c.texts.filter { "⃁" in it }}")
    }
    for ((name, o) in outcome) println("COND $name: " + o.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key}=${it.value}" })
    for ((k, v) in misses) { println("MISS $k: ${v.size}"); v.take(12).forEach { println("   $it") } }
}
