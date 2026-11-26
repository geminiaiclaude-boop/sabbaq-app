import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.FlowAction
import app.sabbaq.core.engine.OfferFlow
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.remote.AcceptHost
import app.sabbaq.core.engine.remote.EngineCode
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The package's whole accept cycle (AcceptHost) on the fleet's own screens, against the phone's cycle on the same
 * screen: each screen ends in a tap, a rejection or nothing on both, with the same accept button tapped.
 * Usage: HostReplay <samples.json> — with no conditions and with price, time and destination conditions.
 */
val NAME = Regex("^[a-z]+(_[a-z0-9]+)+$")

fun main(args: Array<String>) {
    val rows = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
    val configs = listOf("plain" to EngineConfig(), "conditions" to EngineConfig(priceEnabled = true, minPrice = 12.0, timeEnabled = true, maxTime = 8,
        destHomeMode = app.sabbaq.core.engine.DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "مطار,airport"))
    var same = 0; var differ = 0; var taps = 0; var rejects = 0
    for ((label, cfg) in configs) for (o in rows) {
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
        val (tree, wire) = EngineCode.encodeTree(root, 2000)
        val version = o["target_app_version"]?.jsonPrimitive?.contentOrNull
        val height = root.bounds().bottom.coerceAtLeast(1)
        var clock = 1_000_000L

        // The sample's own ride app (audit 10 UPG-15: every sample was replayed as Jeeny's).
        val rideApp = when (o["provider"]?.jsonPrimitive?.contentOrNull) { "bolt" -> RideApp.BOLT; "petra" -> RideApp.PETRA; else -> RideApp.JEENY }
        val pkg = RideApps.packagesOf(rideApp).first()
        // The phone's cycle on this screen, its waits over: one settled read and the flow's verdict.
        val wireRoot = wire.first()
        val ride = RideApps.read(rideApp, wireRoot, height, cfg, null, { clock }, minutesSettled = true, appVersion = version)
        val phone = OfferFlow({ clock }).onFrame(ride, cfg, fromRoot = true, isJeeny = rideApp == RideApp.JEENY, parseMs = 0L, frameDetectedMs = clock,
            isBolt = rideApp == RideApp.BOLT, verify = {
            app.sabbaq.core.engine.PostAcceptOutcome.Inconclusive }, onPendingOutcome = {})
        val phoneKind = when (phone) { is FlowAction.Tap -> "tap:" + wire.indexOf(phone.ride.acceptNode); is FlowAction.Rejected -> "rejected:" + phone.decision.reason; else -> "none" }

        // The package's cycle: events, reads of the same screen, its timers fired at once, until it taps or stops.
        val host = AcceptHost({ cfg }, { clock })
        var input: JsonObject = buildJsonObject { put("e", "event"); put("type", 2048); put("pkg", pkg); put("t", clock) }
        var hostKind = "none"
        val queue = ArrayDeque<JsonObject>().apply { add(input) }
        var steps = 0
        while (queue.isNotEmpty() && steps++ < 40) {
            val cmds = host.handle(queue.removeFirst())["cmds"]!!.jsonArray.map { it.jsonObject }
            for (c in cmds) when ((c["c"] as JsonPrimitive).content) {
                "read" -> queue.add(buildJsonObject { put("e", "read"); put("id", c["id"]!!.jsonPrimitive.content); put("pkg", pkg); put("tree", tree); version?.let { put("ver", it) } })
                "timer" -> { val id = c["id"]!!.jsonPrimitive.content; if (!id.startsWith("wd") && !id.startsWith("retry")) { clock += c["ms"]!!.jsonPrimitive.content.toLong(); queue.add(buildJsonObject { put("e", "timer"); put("id", id) }) } }
                "tap" -> if (hostKind == "none") hostKind = "tap:" + c["node"]!!.jsonPrimitive.content
                "report" -> if (c["kind"]?.jsonPrimitive?.content == "rejected" && hostKind == "none")
                    hostKind = "rejected:" + (c["decision"] as? JsonObject)?.get("reason")?.jsonPrimitive?.contentOrNull
            }
        }
        if (hostKind.startsWith("tap")) taps++
        if (hostKind.startsWith("rejected")) rejects++
        if (hostKind == phoneKind) same++ else { differ++; if (differ <= 12) println("DIFFER $label ${o["id"]} ${o["reason"]} phone=$phoneKind host=$hostKind") }
    }
    println("HOST same $same differ $differ taps $taps rejects $rejects")
    if (differ > 0) kotlin.system.exitProcess(1)
}
