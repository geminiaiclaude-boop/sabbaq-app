import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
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
 * would read them (.claude/skills/engine-repair). Usage: ProfileReplay <samples.json> <profile.json>
 * samples.json: [{id, reason, provider, target_app_version, nodes}]; profile.json: one profile object.
 * Exits 2 when the phones' parser refuses the profile.
 */
fun main(args: Array<String>) {
    val samples = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray
    val profile = Json.parseToJsonElement(File(args[1]).readText(Charsets.UTF_8)).jsonObject
    val live = JsonObject(profile + ("mode" to JsonPrimitive("live")))
    val parsed = EnginePolicy.parse(buildJsonObject {
        put("version", 1)
        put("body", buildJsonObject { put("schema", 5); put("profiles", buildJsonArray { add(live) }) })
    })
    val policy = parsed.getOrElse {
        println("REFUSED by the phones' parser: " + ((it as? EnginePolicy.Invalid)?.errors ?: listOf(it.message)))
        kotlin.system.exitProcess(2)
    }
    var applied = 0; var offers = 0
    for (row in samples) {
        val o = row.jsonObject
        val nodes = o["nodes"]!!.jsonArray.mapNotNull { n ->
            val m = n.jsonObject
            if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
            val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
            // A Compose name is the node's description on the phone, as FieldReplay reads it (audit A8-09), and the
            // parent is the sample's own (A1-22).
            val t = m["t"]?.jsonPrimitive?.contentOrNull
            val named = t != null && Regex("^[a-z]+(_[a-z0-9]+)+$").matches(t)
            SampleReplay.Node(if (named) null else t, m["c"]?.jsonPrimitive?.contentOrNull,
                m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }, m["k"]?.jsonPrimitive?.boolean ?: false,
                m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]), m["d"]!!.jsonPrimitive.int,
                if (named) t else null, m["p"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1)
        }
        val root = SampleReplay.tree(nodes) ?: continue
        val provider = o["provider"]?.jsonPrimitive?.contentOrNull ?: "jeeny"
        val version = o["target_app_version"]?.jsonPrimitive?.contentOrNull
        val before = SampleReplay.read(root, provider, EngineConfig())
        val after = SampleReplay.read(root, provider, EngineConfig(policy = policy), version)
        if (after.profile != null) applied++
        if (after.offer) offers++
        println("${o["id"]?.jsonPrimitive?.contentOrNull}\t${o["reason"]?.jsonPrimitive?.contentOrNull}\tbuilt-in: offer=${before.offer} price=${before.price} min=${before.minutes} miss=${before.miss}" +
            "\tprofile: ${after.profile ?: "-"} offer=${after.offer} price=${after.price} min=${after.minutes} miss=${after.miss}")
    }
    println("SUMMARY samples=${samples.size} profile_applied=$applied offers_with_profile=$offers")
}
