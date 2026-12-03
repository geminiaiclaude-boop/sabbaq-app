import app.sabbaq.core.engine.ProfileDraft
import app.sabbaq.core.engine.ProfileGate
import app.sabbaq.core.engine.SampleReplay
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Replays field screen samples with the built-in reader and with one screen profile made live, exactly as a phone
 * would read them (.claude/skills/engine-repair). Usage: ProfileReplay <samples.json> <profile.json> [policy.json]
 * samples.json: [{id, reason, provider, target_app_version, nodes}]; profile.json: one profile object; policy.json:
 * the active engine policy's body (engine_policies.body), the profile tried on top of it as the phones would run it.
 * The gate is [ProfileGate], the same one the server's writer runs from the engine package. Exits 2 when the phones'
 * parser refuses the profile, 3 when it harms a sample ([SampleReplay.harm], or a fixed negative screen made an offer),
 * 4 when it applies to no sample at all (audit 11 UPG-09/UPG-14). With `--draft` in place of profile.json a first
 * profile is written from the samples ([ProfileDraft]) and replayed through the same gate (UPG-13); exit 5 when no
 * draft can be written.
 */
fun main(args: Array<String>) {
    val samples = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray
    val negatives = negatives()
    val profile = if (args[1] == "--draft") draftFrom(samples, negatives) else Json.parseToJsonElement(File(args[1]).readText(Charsets.UTF_8)).jsonObject
    val active = args.getOrNull(2)?.let { Json.parseToJsonElement(File(it).readText(Charsets.UTF_8)).jsonObject }
    val result = ProfileGate.check(samples, profile, active, negatives)
    result.refused?.let { println("REFUSED by the phones' parser: $it"); kotlin.system.exitProcess(2) }
    for (r in result.rows) {
        val b = r.before; val a = r.after
        println("${r.id}\t${r.reason}\tbuilt-in: offer=${b.offer} price=${b.price} min=${b.minutes} miss=${b.miss}" +
            "\tprofile: ${a.profile ?: "-"} offer=${a.offer} price=${a.price} min=${a.minutes} miss=${a.miss}" + (r.harm?.let { "\tHARM=$it" } ?: ""))
    }
    println("SUMMARY samples=${samples.size} negatives=${negatives.size} profile_applied=${result.applied} offers_with_profile=${result.offers} harms=${result.harms.size}")
    if (result.harms.isNotEmpty()) { println("HARM: " + result.harms.joinToString(" ")); kotlin.system.exitProcess(3) }
    if (result.applied == 0) { println("NOT APPLIED: the profile matches no sample"); kotlin.system.exitProcess(4) }
    // Gemini 279 #138: a repair must read most of the broken screens it matches as offers.
    if (!result.recovers) { println("NOT A REPAIR: ${result.recovered} of ${result.broken} broken screens read as offers (at least ${ProfileGate.MIN_RECOVERY_PCT}%)"); kotlin.system.exitProcess(3) }
}

/** The fixed negative set: screens that are never offers, replayed with every profile whatever samples were given. */
fun negatives(): JsonArray = JsonArray(File("scripts/engine_repair/negatives").listFiles { f -> f.name.endsWith(".json") }.orEmpty()
    .sortedBy { it.name }.flatMap { Json.parseToJsonElement(it.readText(Charsets.UTF_8)).jsonArray })

/** The draft for the samples' one broken version: its missed screens against the negative set and its non-offer screens. */
fun draftFrom(samples: JsonArray, negatives: JsonArray): JsonObject {
    val rows = samples.map { it.jsonObject }
    val missedReasons = Regex("^(manual_)?(no_accept|no_price|no_minutes|partial|fare_check)")
    val missed = rows.filter { missedReasons.containsMatchIn(it["reason"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
    val target = missed.groupBy { (it["provider"]?.jsonPrimitive?.contentOrNull ?: "jeeny") to it["target_app_version"]?.jsonPrimitive?.contentOrNull }
        .maxByOrNull { it.value.size } ?: run { println("NO DRAFT: no missed sample"); kotlin.system.exitProcess(5) }
    val (app, version) = target.key
    fun root(o: JsonObject) = SampleReplay.tree(SampleReplay.nodesOf(o["nodes"]!!.jsonArray))
    val others = (negatives.map { it.jsonObject } + (rows - missed.toSet())).mapNotNull { root(it) }
    val draft = ProfileDraft.draft(app, version ?: "", target.value.mapNotNull { root(it) }, others)
        ?: run { println("NO DRAFT: the missed screens share no accept control"); kotlin.system.exitProcess(5) }
    println("DRAFT $draft")
    return draft
}
