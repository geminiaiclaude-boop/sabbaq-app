import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineConfigStore
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.remote.AcceptHost
import app.sabbaq.core.engine.remote.EngineCode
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
 * Whole sessions of the package's accept cycle (audit 10 UPG-15), on the fleet's own screens of every ride app, under
 * the phone's clock: the screen comes in, the cycle reads, holds, rereads and asks the zones, taps, the tap is answered
 * three ways (taken, refused and read again, gone), the watchdog reads a trip; the gate closes once (reset) and the
 * cycle goes on. Every input and every answer is written to a parity file, which session_check.js replays inside the
 * signed package (V8) to require the very same answers, step by step.
 * Usage: SessionReplay <samples.json> <out.json> [conditions]
 */
val NAME = Regex("^[a-z]+(_[a-z0-9]+)+$")

fun main(args: Array<String>) {
    val cfg = if (args.getOrNull(2) == "conditions") EngineConfig(priceEnabled = true, minPrice = 12.0, timeEnabled = true, maxTime = 8,
        destHomeMode = app.sabbaq.core.engine.DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "مطار,airport",
        destExcludeZonesEnabled = true) else EngineConfig()
    val rows = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
    var taps = 0
    val sessions = buildJsonArray {
        for (o in rows) {
            val nodes = o["nodes"]!!.jsonArray.mapNotNull { n ->
                val m = n.jsonObject
                if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
                val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
                val t = m["t"]?.jsonPrimitive?.contentOrNull
                val named = t != null && NAME.matches(t)
                SampleReplay.Node(if (named) null else t, m["c"]?.jsonPrimitive?.contentOrNull, m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null },
                    m["k"]?.jsonPrimitive?.boolean ?: false, m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]),
                    m["d"]!!.jsonPrimitive.int, if (named) t else null, m["p"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1)
            }
            val root = SampleReplay.tree(nodes) ?: continue
            val (tree, _) = EngineCode.encodeTree(root, 2000)
            val rideApp = when (o["provider"]?.jsonPrimitive?.contentOrNull) { "bolt" -> RideApp.BOLT; "petra" -> RideApp.PETRA; else -> RideApp.JEENY }
            val pkg = RideApps.packagesOf(rideApp).first()
            val version = o["target_app_version"]?.jsonPrimitive?.contentOrNull
            for (answer in listOf("semantic", "not_dispatched:semantic", "not_dispatched:stale")) {
                var mono = 5_000_000L
                val host = AcceptHost({ cfg }, { mono })
                val steps = buildJsonArray {
                    val queue = ArrayDeque<JsonObject>()
                    queue.add(buildJsonObject { put("e", "event"); put("type", 2048); put("pkg", pkg); put("t", mono); put("tm", mono); put("mono", mono) })
                    var n = 0
                    var resetSent = false
                    while (queue.isNotEmpty() && n++ < 60) {
                        val input = queue.removeFirst()
                        val out = host.handle(input)
                        add(buildJsonObject { put("in", input); put("out", out) })
                        for (c in (out["cmds"] as JsonArray).map { it.jsonObject }) {
                            val id = (c["id"] as? JsonPrimitive)?.content
                            when ((c["c"] as JsonPrimitive).content) {
                                "read" -> queue.add(buildJsonObject { put("e", "read"); put("id", id); put("pkg", pkg); put("tree", tree); version?.let { put("ver", it) }; put("mono", mono) })
                                "timer" -> { mono += (c["ms"] as JsonPrimitive).content.toLong(); queue.add(buildJsonObject { put("e", "timer"); put("id", id); put("mono", mono) }) }
                                "zones" -> queue.add(buildJsonObject { put("e", "zones"); put("id", id); put("mono", mono) })
                                "refresh" -> queue.add(buildJsonObject { put("e", "refreshed"); put("id", id); put("ok", answer != "not_dispatched:stale"); put("mono", mono) })
                                "tap" -> {
                                    taps++
                                    queue.add(buildJsonObject { put("e", "tapped"); put("id", id); put("method", answer); put("mono", mono) })
                                    // The gate closes once after the first tap: the cycle must carry on when it opens again.
                                    if (!resetSent) { resetSent = true; queue.add(buildJsonObject { put("e", "reset"); put("mono", mono) }) }
                                }
                            }
                        }
                    }
                }
                add(buildJsonObject { put("id", o["id"]?.jsonPrimitive?.contentOrNull); put("app", rideApp.name.lowercase()); put("answer", answer); put("steps", steps) })
            }
        }
    }
    File(args[1]).writeText(buildJsonObject {
        put("config", EngineConfigStore.encode(cfg)); put("policy", ""); put("sessions", sessions)
    }.toString(), Charsets.UTF_8)
    println("SESSIONS ${sessions.size} taps $taps")
}
