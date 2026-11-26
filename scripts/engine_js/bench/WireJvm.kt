import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineConfigStore
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.remote.EngineCode
import kotlinx.serialization.json.Json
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
 * The parity file for the remote engine: each field sample as the app sends it (wire tree) with the phone engine's
 * own answer. scripts/engine_js/bench/wire_check.js reads the same trees with the JS engine and compares the text.
 * Usage: WireJvm <samples.json> <policy {"version","body"} json> <out.json>
 */
fun main(args: Array<String>) {
    val policy = java.io.File(args[1]).readText(Charsets.UTF_8)
    // With "conditions": a driver with price, time and destination conditions, so the package's decision is exercised.
    val config = EngineConfigStore.encode(if (args.getOrNull(3) == "conditions") EngineConfig(priceEnabled = true, minPrice = 12.0,
        timeEnabled = true, maxTime = 8, destHomeMode = app.sabbaq.core.engine.DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "مطار,airport") else EngineConfig())
    check(EngineCode.configure(config, policy) == "ok")
    val rows = Json.parseToJsonElement(java.io.File(args[0]).readText(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
    val out = buildJsonArray {
        for (o in rows) {
            val nodes = o["nodes"]!!.jsonArray.mapNotNull { n ->
                val m = n.jsonObject
                if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
                val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
                SampleReplay.Node(m["t"]?.jsonPrimitive?.contentOrNull, m["c"]?.jsonPrimitive?.contentOrNull,
                    m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }, m["k"]?.jsonPrimitive?.boolean ?: false,
                    m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]), m["d"]!!.jsonPrimitive.int)
            }
            val root = SampleReplay.tree(nodes) ?: continue
            // As the phone sends a screen (2000 nodes), of the sample's own ride app, with the minutes settled or not
            // (audit 10 UPG-15: 600 nodes, Jeeny only and unsettled only).
            val (tree, _) = EngineCode.encodeTree(root, 2000)
            val version = o["target_app_version"]?.jsonPrimitive?.contentOrNull
            val app = o["provider"]?.jsonPrimitive?.contentOrNull?.takeIf { it in setOf("jeeny", "bolt", "petra") } ?: "jeeny"
            for (settled in listOf(false, true)) add(buildJsonObject {
                put("id", o["id"]?.jsonPrimitive?.contentOrNull)
                put("app", app)
                put("settled", settled)
                put("version", version)
                put("tree", tree)
                put("jvmVerify", EngineCode.verify(app, version, tree))
                put("jvm", EngineCode.read(app, version, 2400, tree, minutesSettled = settled, collectAddresses = true, elapsedMs = 60L, priceHolds = 0, rereads = 0, waiting = false))
            })
        }
    }
    java.io.File(args[2]).writeText(buildJsonObject { put("config", config); put("policy", policy); put("cases", out) }.toString(), Charsets.UTF_8)
    println("cases ${out.size}")
}
