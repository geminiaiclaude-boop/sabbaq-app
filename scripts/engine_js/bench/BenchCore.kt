import app.sabbaq.core.Bounds
import app.sabbaq.core.Platform
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.TargetApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Reads every sample [rounds] times with the real reader; one line per sample, then the time per read. */
fun benchCore(samplesJson: String, policyBodyJson: String, rounds: Int): String {
    val body = Json.parseToJsonElement(policyBodyJson).jsonObject
    val policy = EnginePolicy.parse(buildJsonObject { put("version", 99); put("body", body) }).getOrThrow()
    val cfg = EngineConfig(policy = policy).copy(targetApp = TargetApp.JEENY)
    val rows = Json.parseToJsonElement(samplesJson).jsonArray.map { it.jsonObject }
    val trees = rows.map { o ->
        val nodes = o["nodes"]!!.jsonArray.mapNotNull { n ->
            val m = n.jsonObject
            if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
            val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
            SampleReplay.Node(m["t"]?.jsonPrimitive?.contentOrNull, m["c"]?.jsonPrimitive?.contentOrNull,
                m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }, m["k"]?.jsonPrimitive?.boolean ?: false,
                m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]), m["d"]!!.jsonPrimitive.int)
        }
        o to SampleReplay.tree(nodes)
    }
    val out = StringBuilder()
    fun readOnce(o: JsonObject, root: SampleReplay.Node): String {
        var miss: String? = null
        val r = RideApps.read(RideApp.JEENY, root, 2400, cfg, null, { 0L }, collectAddresses = true, minutesSettled = false,
            onMiss = { m, _ -> miss = m }, appVersion = o["target_app_version"]?.jsonPrimitive?.contentOrNull)
        val kind = when { r?.isActiveRide == true -> "TRIP"; r?.acceptNode != null -> "OFFER"; else -> "none" }
        return "$kind p=${r?.price} m=${r?.minutes} acc=${r?.acceptNode?.text} dest=${r?.destination} miss=$miss"
    }
    for ((o, root) in trees) out.append(o["id"]?.jsonPrimitive?.contentOrNull).append(' ').append(root?.let { readOnce(o, it) } ?: "no-tree").append('\n')
    val start = Platform.nowMs()
    var reads = 0
    repeat(rounds) { for ((o, root) in trees) if (root != null) { readOnce(o, root); reads++ } }
    val ms = Platform.nowMs() - start
    out.append("READS $reads TOTAL_MS $ms PER_READ_US ${if (reads > 0) ms * 1000 / reads else 0}\n")
    return out.toString()
}
