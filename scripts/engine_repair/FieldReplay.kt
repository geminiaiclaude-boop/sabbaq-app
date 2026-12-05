import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.TapLadder
import app.sabbaq.core.engine.TapStyle
import java.io.File
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The accept cycle on the fleet's own screens, judged by what happened in the field and by invariants, not by expected
 * answers written beforehand. Usage: FieldReplay <samples.json> [mutations-per-sample] [seed]
 *
 * Field truth: «manual_*» screens were offers the driver then accepted by hand, «check_*» were offers the engine read and
 * rejected by a condition; «offer_disappeared» and «no_directions» were not offers. Invariants on every screen and on
 * every distortion of it (bounds shifted on or off the screen, nodes dropped, texts cut, zero-size boxes): reading,
 * deciding and placing the tap never throw, and the gesture point Android would receive is on the screen.
 */
data class Row(val id: String, val reason: String, val provider: String, val version: String?, val nodes: List<SampleReplay.Node>)

fun node(n: SampleReplay.Node, text: String? = n.text, b: Bounds = n.bounds(), depth: Int = n.depth) =
    SampleReplay.Node(text, n.className, n.viewId, n.isClickable, n.isEnabled, b, depth, n.description)

/** A sample keeps an element's description in its text slot (ScreenSampler); a Jeeny element name goes back to the description. */
val NAME = Regex("^[a-z]+(_[a-z0-9]+)+$")

val configs = listOf(
    EngineConfig(),
    EngineConfig(priceEnabled = true, minPrice = 15.0),
    EngineConfig(turboModeEnabled = true, stealthGesturesEnabled = true),
)

var failures = 0
var renamed = 0
val failureKinds = HashMap<String, Int>()
fun fail(kind: String, line: String) {
    failures++
    val n = failureKinds.merge(kind, 1, Int::plus)!!
    if (n <= 60) println("FAIL $kind $line")
}

fun where(e: Throwable): String = e.stackTrace.firstOrNull { it.className.startsWith("app.sabbaq") }
    ?.let { "${it.fileName}:${it.lineNumber} ${it.methodName}" } ?: "?"

/** One screen through read, decide and the tap point; returns whether an offer was read. */
fun cycle(row: Row, nodes: List<SampleReplay.Node>, label: String, rnd: Random): Boolean? {
    // A fresh copy each time: tree() links children into the nodes it is given, so reused nodes would grow a tree per call.
    val root = try { SampleReplay.tree(nodes.map { node(it) }) } catch (e: Throwable) { fail("tree:${e.javaClass.simpleName}", "$label ${where(e)}"); return null } ?: return null
    val screenW = 1080
    val screenH = maxOf(root.bounds().bottom, 1)
    val app = when (row.provider) { "bolt" -> RideApp.BOLT; "petra" -> RideApp.PETRA; else -> RideApp.JEENY }
    var offer = false
    for (cfg in configs) {
        val ride = try {
            RideApps.read(app, root, screenH, cfg, null, { 0L }, minutesSettled = true, collectAddresses = true, appVersion = row.version)
        } catch (e: Throwable) { fail("read:${e.javaClass.simpleName}", "$label ${where(e)}"); return null }
        val accept = ride?.acceptNode ?: continue
        if (ride.isActiveRide) continue
        offer = true
        // SABBAQ_PRINT=1 prints what was read, to check a sample's fare and minutes, not only that it reads as an offer.
        if (System.getenv("SABBAQ_PRINT") != null && label.count { it == ':' } == 1)
            println("READ $label price=${ride.price} minutes=${ride.minutes}")
        try { DecisionEngine.decide(ride, cfg, app == RideApp.BOLT) } catch (e: Throwable) { fail("decide:${e.javaClass.simpleName}", "$label ${where(e)}") }
        // The app aims at the button's visible part (TapStyle.visible), as EngineHost does with the physical screen.
        val b = TapStyle.visible(accept.bounds(), Bounds(0, 0, screenW, screenH))
        // No visible part: the ladder clicks through accessibility and sends no touch (TapLadder.OFF_SCREEN) — checked here.
        if (b == null) {
            val out = TapLadder.run(accept, null, listOf("gesture"), click = { TapLadder.Answer.NO },
                parentOk = { false }, gesture = { x, y, _, _ -> if (x < 0 || y < 0 || x >= screenW || y >= screenH) { fail("gesture_off_screen", "$label ladder ($x,$y)"); }; true },
                screen = Bounds(0, 0, screenW, screenH))
            if (out.method == "gesture") fail("ladder_off_screen_sent", "$label ${out.method}")
            continue
        }
        val x = (b.left + b.right) / 2f; val y = (b.top + b.bottom) / 2f
        val t = try {
            TapStyle.tap(x, y, b.right - b.left, b.bottom - b.top, cfg.stealthGesturesEnabled, cfg.turboModeEnabled,
                { rnd.nextDouble() * 2 - 1 }, { rnd.nextDouble() })
        } catch (e: Throwable) { fail("tap:${e.javaClass.simpleName}", "$label ${where(e)}"); continue }
        val (px, py) = TapStyle.onScreen(t.x, t.y)
        // Android: a negative or non-finite stroke throws; one beyond the screen lands on nothing.
        if (!(px.isFinite() && py.isFinite()) || px < 0 || py < 0) fail("gesture_throws", "$label p=($px,$py) b=$b")
        else if (px >= screenW || py >= screenH) fail("gesture_off_screen", "$label p=($px,$py) b=$b screenH=$screenH")
        else if (px < b.left || px > b.right || py < b.top || py > b.bottom) fail("gesture_off_button", "$label p=($px,$py) b=$b")
    }
    return offer
}

fun mutate(nodes: List<SampleReplay.Node>, rnd: Random): Pair<String, List<SampleReplay.Node>> = when (rnd.nextInt(7)) {
    0 -> { val dy = rnd.nextInt(-900, 900); "shift_y=$dy" to nodes.map { n -> val b = n.bounds(); node(n, b = Bounds(b.left, b.top + dy, b.right, b.bottom + dy)) } }
    1 -> { val dx = rnd.nextInt(-600, 600); "shift_x=$dx" to nodes.map { n -> val b = n.bounds(); node(n, b = Bounds(b.left + dx, b.top, b.right + dx, b.bottom)) } }
    2 -> "drop" to nodes.filterIndexed { i, _ -> i == 0 || rnd.nextInt(5) != 0 }
    3 -> "cut_text" to nodes.map { n -> node(n, text = n.text?.let { it.take(rnd.nextInt(0, it.length + 1)) }) }
    4 -> "zero_size" to nodes.map { n -> if (rnd.nextInt(4) == 0) node(n, b = Bounds(n.bounds().left, n.bounds().top, n.bounds().left, n.bounds().top)) else n }
    5 -> "inverted" to nodes.map { n -> if (rnd.nextInt(6) == 0) { val b = n.bounds(); node(n, b = Bounds(b.right, b.bottom, b.left, b.top)) } else n }
    else -> "edge" to nodes.map { n -> val b = n.bounds(); if (rnd.nextInt(5) == 0) node(n, b = Bounds(b.left - 2000, b.top, b.right, b.bottom + 3000)) else n }
}

fun main(args: Array<String>) {
    val rows = Json.parseToJsonElement(File(args[0]).readText(Charsets.UTF_8)).jsonArray.mapNotNull { r ->
        val o = r.jsonObject
        val nodes = o["nodes"]?.jsonArray?.mapNotNull { n ->
            val m = n.jsonObject
            if (m["c"]?.jsonPrimitive?.contentOrNull == "SabbaqRead") return@mapNotNull null
            val b = m["b"]!!.jsonArray.map { it.jsonPrimitive.int }
            val t = m["t"]?.jsonPrimitive?.contentOrNull
            val named = t != null && NAME.matches(t)
            SampleReplay.Node(if (named) null else t, m["c"]?.jsonPrimitive?.contentOrNull,
                m["v"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }, m["k"]?.jsonPrimitive?.boolean ?: false,
                m["e"]?.jsonPrimitive?.boolean ?: true, Bounds(b[0], b[1], b[2], b[3]), m["d"]!!.jsonPrimitive.int, if (named) t else null, m["p"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: -1)
        } ?: return@mapNotNull null
        Row(o["id"]!!.jsonPrimitive.content, o["reason"]?.jsonPrimitive?.contentOrNull ?: "", o["provider"]?.jsonPrimitive?.contentOrNull ?: "jeeny",
            o["target_app_version"]?.jsonPrimitive?.contentOrNull, nodes)
    }
    val mutations = args.getOrNull(1)?.toInt() ?: 50
    val rnd = Random(args.getOrNull(2)?.toLong() ?: 17L)
    val truth = HashMap<String, IntArray>()  // reason -> [screens, read as offer]
    for (row in rows) {
        val offer = cycle(row, row.nodes, "${row.id}:${row.reason}", rnd)
        truth.getOrPut(row.reason) { IntArray(2) }.also { it[0]++; if (offer == true) it[1]++ }
        if (offer != true && (row.reason.startsWith("manual_") || row.reason.startsWith("check_"))) fail("field_offer_unread", "${row.id}:${row.reason} v=${row.version}")
        if (offer == true && (row.reason == "offer_disappeared" || row.reason == "no_directions")) fail("field_not_offer_read", "${row.id}:${row.reason} v=${row.version}")
        repeat(mutations) { val (what, m) = mutate(row.nodes, rnd); cycle(row, m, "${row.id}:${row.reason}:$what", rnd) }
        // A new word on the accept button (Jeeny changes its labels): on a sheet Jeeny names as its offer, still an offer.
        if (offer == true && row.nodes.any { it.description == "ride_offer_screen_root" }) {
            renamed++
            val m = row.nodes.map { n -> if (n.text == "قبول العرض" || n.text?.lowercase() == "accept") node(n, text = "انطلق") else n }
            if (cycle(row, m, "${row.id}:${row.reason}:new_button_word", rnd) != true) fail("new_button_word_unread", "${row.id} v=${row.version}")
        }
        // A chat message whose text is an element name stays a chat (security review 2026-11-17).
        if (row.nodes.any { it.description == "chat_screen_root" }) {
            val m = row.nodes.mapIndexed { i, n -> if (i == row.nodes.size - 1) node(n, text = "ride_offer_screen_root") else if (n.text != null && i % 7 == 0) node(n, text = "ride_offer_btn_accept") else n }
            if (cycle(row, m, "${row.id}:${row.reason}:forged_names", rnd) == true) fail("forged_names_read", "${row.id}")
        }
    }
    println("FIELD (reason: screens / read as offer)")
    truth.toSortedMap().forEach { (k, v) -> println("  $k: ${v[0]} / ${v[1]}") }
    println("FAILURES $failures " + failureKinds.toSortedMap())
    // A failing replay fails its run (audit A8-09: it ended 0 whatever it found).
    if (failures > 0) kotlin.system.exitProcess(1)
    println("SCREENS ${rows.size} DISTORTIONS ${rows.size * mutations} RENAMED_BUTTONS $renamed")
}
