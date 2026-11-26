import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.ProfileDraft
import app.sabbaq.core.engine.SampleReplay
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Replays field screen samples with the built-in reader and with one screen profile made live, exactly as a phone
 * would read them (.claude/skills/engine-repair). Usage: ProfileReplay <samples.json> <profile.json> [policy.json]
 * samples.json: [{id, reason, provider, target_app_version, nodes}]; profile.json: one profile object; policy.json:
 * the active engine policy's body (engine_policies.body), the profile tried on top of it as the phones would run it.
 * Exits 2 when the phones' parser refuses the profile, 3 when it harms a sample ([SampleReplay.harm]: a trip or chat
 * screen made an offer, an offer lost or its fare changed, a tap target off the screen or taller than the tap rule),
 * 4 when it applies to no sample at all (audit 11 UPG-09). With `--draft` in place of profile.json a first profile is
 * written from the samples ([ProfileDraft]: the missed screens of the one ride-app version, against the negative set),
 * printed, and replayed through the same gates (audit 11 UPG-13); exit 5 when no draft can be written.
 */
fun main(args: Array<String>) {
    val samples = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray
    val profile = if (args[1] == "--draft") draftFrom(samples) else Json.parseToJsonElement(File(args[1]).readText(Charsets.UTF_8)).jsonObject
    val live = JsonObject(profile + ("mode" to JsonPrimitive("live")))
    val active = args.getOrNull(2)?.let { Json.parseToJsonElement(File(it).readText(Charsets.UTF_8)).jsonObject }
    // On top of the active policy: its own profiles kept, one with the same id replaced.
    val others = (active?.get("profiles") as? JsonArray).orEmpty().filter { (it as? JsonObject)?.get("id") != live["id"] }
    val body = JsonObject((active ?: JsonObject(mapOf("schema" to JsonPrimitive(5)))) + ("profiles" to JsonArray(others + live)))
    val parsed = EnginePolicy.parse(buildJsonObject { put("version", 1); put("body", body) })
    val base = active?.let { EnginePolicy.parse(buildJsonObject { put("version", 1); put("body", it) }).getOrNull() }
    val policy = parsed.getOrElse {
        println("REFUSED by the phones' parser: " + ((it as? EnginePolicy.Invalid)?.errors ?: listOf(it.message)))
        kotlin.system.exitProcess(2)
    }
    var applied = 0; var offers = 0
    val harms = ArrayList<String>()
    // The fixed negative set (audit 11 UPG-14): screens that are never offers, replayed with every profile whatever
    // samples were given; a profile that makes one of them an offer is harm (exit 3).
    val negatives = File("scripts/engine_repair/negatives").listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        .flatMap { Json.parseToJsonElement(it.readText(Charsets.UTF_8)).jsonArray }
    for (row in samples + negatives) {
        val o = row.jsonObject
        val nodes = SampleReplay.nodesOf(o["nodes"]!!.jsonArray)
        val root = SampleReplay.tree(nodes) ?: continue
        val provider = o["provider"]?.jsonPrimitive?.contentOrNull ?: "jeeny"
        val version = o["target_app_version"]?.jsonPrimitive?.contentOrNull
        val before = SampleReplay.read(root, provider, base?.let { EngineConfig(policy = it) } ?: EngineConfig(), version)
        val after = SampleReplay.read(root, provider, EngineConfig(policy = policy), version)
        val negative = o["negative"]?.jsonPrimitive?.contentOrNull == "true"
        (if (negative && after.offer) "negative_made_offer" else SampleReplay.harm(before, after, policy.tap.maxTargetShare))
            ?.let { harms += "${o["id"]?.jsonPrimitive?.contentOrNull}:$it" }
        // The fixed set only guards: it never counts as a sample the profile applied to.
        if (negative) continue
        if (after.profile != null) applied++
        if (after.offer) offers++
        println("${o["id"]?.jsonPrimitive?.contentOrNull}\t${o["reason"]?.jsonPrimitive?.contentOrNull}\tbuilt-in: offer=${before.offer} price=${before.price} min=${before.minutes} miss=${before.miss}" +
            "\tprofile: ${after.profile ?: "-"} offer=${after.offer} price=${after.price} min=${after.minutes} miss=${after.miss}")
    }
    println("SUMMARY samples=${samples.size} profile_applied=$applied offers_with_profile=$offers harms=${harms.size}")
    if (harms.isNotEmpty()) { println("HARM: " + harms.joinToString(" ")); kotlin.system.exitProcess(3) }
    if (applied == 0) { println("NOT APPLIED: the profile matches no sample"); kotlin.system.exitProcess(4) }
}

/** The draft for the samples' one broken version: its missed screens against the negative set and its non-offer screens. */
fun draftFrom(samples: JsonArray): JsonObject {
    val rows = samples.map { it.jsonObject }
    val missedReasons = Regex("^(manual_)?(no_accept|no_price|no_minutes|partial|fare_check)")
    val missed = rows.filter { missedReasons.containsMatchIn(it["reason"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
    val target = missed.groupBy { (it["provider"]?.jsonPrimitive?.contentOrNull ?: "jeeny") to it["target_app_version"]?.jsonPrimitive?.contentOrNull }
        .maxByOrNull { it.value.size } ?: run { println("NO DRAFT: no missed sample"); kotlin.system.exitProcess(5) }
    val (app, version) = target.key
    fun root(o: JsonObject) = SampleReplay.tree(SampleReplay.nodesOf(o["nodes"]!!.jsonArray))
    val negatives = File("scripts/engine_repair/negatives").listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .flatMap { Json.parseToJsonElement(it.readText(Charsets.UTF_8)).jsonArray.map { r -> r.jsonObject } }
    val others = (negatives + (rows - missed.toSet())).mapNotNull { root(it) }
    val draft = ProfileDraft.draft(app, version ?: "", target.value.mapNotNull { root(it) }, others)
        ?: run { println("NO DRAFT: the missed screens share no accept control"); kotlin.system.exitProcess(5) }
    println("DRAFT " + draft)
    return draft
}
