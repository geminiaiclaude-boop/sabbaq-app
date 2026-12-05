package app.sabbaq.core.engine.remote

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineConfigStore
import app.sabbaq.core.engine.FakeNode
import app.sabbaq.core.engine.PendingRide
import app.sabbaq.core.engine.RideApps
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit report 10 (the remote engine and the host protocol), each test failing on the code before its fix: the package's
 * accept cycle (AcceptHost) after the phone's reset, its one confirmation read at a time, the window behind another app,
 * the phone's tap ladder (root first, a refused click read again, a moved button tapped again at once), the late capture,
 * the instant turbo tap, the trip's own timers and launches, the phone's steady clock, the answers' order, the package's
 * own wait parts, its self-test where it is signed, and a second publisher key.
 */
class AuditReport10Test {
    private var wall = 1_000_000L

    private fun host(cfg: EngineConfig = EngineConfig()) = AcceptHost({ cfg }, { wall })
    private fun AcceptHost.send(input: JsonObject): List<JsonObject> = (handle(input)["cmds"] as JsonArray).map { it as JsonObject }
    private fun AcceptHost.send(input: String): List<JsonObject> = send(Json.parseToJsonElement(input) as JsonObject)
    private fun List<JsonObject>.of(c: String) = filter { (it["c"] as? JsonPrimitive)?.content == c }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content

    private fun tree(root: FakeNode) = EngineCode.encodeTree(root, 2000).first
    private fun offer(): String {
        var top = 1000
        fun line(text: String) = FakeNode(text = text, rect = Bounds(60, top, 1020, top + 60).also { top += 70 })
        return tree(FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق"), line("25.50 ر.س"),
            line("حي النرجس"), line("حي الملقا"), FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280)))))
    }
    private fun trip() = tree(FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(FakeNode(text = "Pickup location", rect = Bounds(60, 1500, 1020, 1560)))))

    private fun AcceptHost.answer(read: JsonObject, tree: String, bg: Boolean = false) = send(buildJsonObject {
        put("e", "read"); put("id", read.s("id")); put("pkg", RideApps.JEENY_PACKAGE); put("tree", tree); if (bg) put("bg", true)
    })

    /** An offer read and its first tap command; [event] the event's own keys. */
    private fun AcceptHost.toTap(event: String = """{"e":"event","t":1}"""): Pair<List<JsonObject>, JsonObject> {
        val read = send(event).of("read").single()
        val out = answer(read, offer())
        return out to out.of("tap").single()
    }

    private fun AcceptHost.tapped(tap: JsonObject, method: String) = send(buildJsonObject { put("e", "tapped"); put("id", tap.s("id")); put("method", method) })

    // UPG-03: the phone's reset left trip mode on, and every later event was ignored for the life of the service.
    @Test fun upg03_a_reset_ends_trip_mode_and_the_next_offer_is_read() {
        val h = host(EngineConfig(tripModeEnabled = true))
        val (out, tap) = h.toTap()
        val wd = out.of("timer").first { it.s("id")!!.startsWith("wd") }
        h.tapped(tap, "semantic")
        val watchdogRead = h.send(buildJsonObject { put("e", "timer"); put("id", wd.s("id")) }).of("read").single()
        val confirmed = h.answer(watchdogRead, trip())
        assertTrue("the accept starts trip mode: $confirmed", confirmed.of("watch").isNotEmpty())
        assertTrue("trip mode reads no offer", h.send("""{"e":"event","t":5}""").of("read").isEmpty())
        val reset = h.send("""{"e":"reset"}""")
        assertTrue("the other app is no longer watched", reset.of("watch").any { (it["pkgs"] as JsonArray).isEmpty() })
        assertTrue(reset.of("report").any { it.s("kind") == "trip_finished" })
        assertEquals("the next offer is read", 1, h.send("""{"e":"event","t":6}""").of("read").size)
    }

    // UPG-03: a tap waiting for its smart delay when the gate closed stayed planned for ever.
    @Test fun upg03_a_reset_closes_a_tap_not_sent_yet() {
        val h = host(EngineConfig(smartDelayEnabled = true, smartDelayMinMs = 500, smartDelayMaxMs = 500))
        val read = h.send("""{"e":"event","t":1}""").of("read").single()
        val out = h.answer(read, offer())
        assertTrue("the tap waits for its delay: $out", out.of("tap").isEmpty() && out.of("timer").any { it.s("id")!!.startsWith("delay") })
        val reset = h.send("""{"e":"reset"}""")
        assertTrue("closed as the gate refused it: $reset", reset.of("report").any { it.s("kind") == "tap" && it.s("method") == "not_dispatched:gate" })
        assertEquals("the next event reads a frame", 1, h.send("""{"e":"event","t":2}""").of("read").size)
    }

    // UPG-03: a sent tap keeps waiting for its confirmation, its watchdog set again when events come back.
    @Test fun upg03_a_sent_tap_gets_its_watchdog_back() {
        val h = host()
        val (_, tap) = h.toTap()
        h.tapped(tap, "semantic")
        h.send("""{"e":"reset"}""")
        val back = h.send("""{"e":"event","t":3}""")
        assertTrue("its watchdog is set again: $back", back.of("timer").any { it.s("id")!!.startsWith("wd") })
    }

    // UPG-02: every event while a tap waited asked for a whole window read of its own.
    @Test fun upg02_one_confirmation_read_at_a_time() {
        val h = host()
        val (_, tap) = h.toTap()
        h.tapped(tap, "semantic")
        val first = h.send("""{"e":"event","t":2}""").of("read")
        assertEquals(1, first.size)
        repeat(5) { assertTrue("no second read while one is out", h.send("""{"e":"event","t":3}""").of("read").isEmpty()) }
        val after = h.answer(first.single(), offer())
        assertEquals("the events meanwhile read once more after it", 1, after.of("read").size)
    }

    // UPG-05: an offer read in the ride app's window behind another app's was decided and tapped.
    @Test fun upg05_the_window_behind_another_app_is_never_tapped() {
        val h = host()
        val read = h.send("""{"e":"event","t":1}""").of("read").single()
        val out = h.answer(read, offer(), bg = true)
        assertTrue("no tap of a window behind another app: $out", out.of("tap").isEmpty())
        assertTrue(out.of("report").none { it.s("kind") == "offer" })
    }

    // UPG-05: the package never sent a root touch, the phone's first try on a rooted phone.
    @Test fun upg05_a_rooted_phone_writes_the_touch_first() {
        val h = host()
        val (_, tap) = h.toTap("""{"e":"event","t":1,"root":true}""")
        assertEquals("root", tap.s("method"))
        val next = h.tapped(tap, "not_dispatched:root").of("tap").single()
        assertEquals("the ladder after a refused root touch", "semantic", next.s("method"))
    }

    // UPG-05: a refused click went on to the next step at once; the phone reads the node again and clicks once more.
    @Test fun upg05_a_refused_click_is_read_again_and_clicked_once_more() {
        val h = host()
        val (_, tap) = h.toTap()
        val refresh = h.tapped(tap, "not_dispatched:semantic").of("refresh").single()
        val again = h.send(buildJsonObject { put("e", "refreshed"); put("id", refresh.s("id")); put("ok", true) }).of("tap").single()
        assertEquals("semantic", again.s("method"))
        assertEquals(tap.s("node"), again.s("node"))
    }

    // UPG-05 (RETRY_NOW): a button gone under the tap closed the offer; the phone reads the window at once and taps it there.
    @Test fun upg05_a_moved_button_is_read_and_tapped_again_at_once() {
        val h = host()
        val (_, tap) = h.toTap()
        val refresh = h.tapped(tap, "not_dispatched:semantic").of("refresh").single()
        val gone = h.send(buildJsonObject { put("e", "refreshed"); put("id", refresh.s("id")); put("ok", false) })
        assertTrue("no touch where the button was: $gone", gone.of("tap").isEmpty())
        assertTrue(gone.of("report").any { it.s("kind") == "tap" && it.s("method") == "not_dispatched:stale" })
        val retry = gone.of("timer").single { it.s("id")!!.startsWith("retry") }
        assertEquals("read again at once", "0", retry.s("ms"))
        val read = h.send(buildJsonObject { put("e", "timer"); put("id", retry.s("id")) }).of("read").single()
        assertEquals("active", read.s("window"))
        val tapAgain = h.answer(read, offer()).of("tap").single()
        val first = h.tapped(tapAgain, "gesture").of("report").single { it.s("kind") == "retry" }
        assertEquals("the first tap that went out", "true", first.s("first"))
    }

    // UPG-05: the late capture filled no destination for a Jeeny offer tapped before its destination was drawn.
    @Test fun upg05_the_late_capture_fills_the_report() {
        val h = host()
        var top = 1000
        fun line(text: String) = FakeNode(text = text, rect = Bounds(60, top, 1020, top + 60).also { top += 70 })
        val noDestination = tree(FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق"), line("25.50 ر.س"),
            FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280)))))
        val read = h.send("""{"e":"event","t":1}""").of("read").single()
        val tap = h.answer(read, noDestination).of("tap").single()
        val late = h.tapped(tap, "semantic").of("timer").single { it.s("id")!!.startsWith("late") }
        val lateRead = h.send(buildJsonObject { put("e", "timer"); put("id", late.s("id")) }).of("read").single()
        h.answer(lateRead, offer())
        val wd = h.send("""{"e":"event","t":2}""")
        // The pending tap now carries what the late read saw: its outcome report says it.
        val confirm = wd.of("read").single()
        val outcome = h.answer(confirm, trip()).of("report").single { it.s("kind") == "outcome" }
        assertEquals("حي الملقا", ((outcome["pending"] as JsonObject)["lateDestination"] as JsonPrimitive).content)
    }

    // UPG-05: the instant turbo tap never ran in the package.
    @Test fun upg05_the_instant_turbo_tap() {
        val h = host(EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200))
        val out = h.send("""{"e":"event","t":1,"pkg":"${RideApps.JEENY_PACKAGE}","lit":true,"seen":true}""")
        val tap = out.of("tap").single()
        assertEquals("gesture", tap.s("method"))
        assertEquals("540", tap.s("x"))
        assertTrue("no frame read before it", out.of("read").isEmpty())
        val report = h.tapped(tap, "gesture").of("report").single { it.s("kind") == "tap" }
        assertEquals("turbo", report.s("method"))
        assertTrue("a dark screen gets no blind tap", host(EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200))
            .send("""{"e":"event","t":1,"lit":false,"seen":true}""").of("tap").isEmpty())
    }

    // UPG-05: the trip screen's report named no ride app.
    @Test fun upg05_the_trip_screen_names_its_ride_app() {
        val h = host()
        val read = h.send("""{"e":"event","t":1}""").of("read").single()
        val idle = h.answer(read, trip()).of("report").firstOrNull { it.s("kind") == "idle" }
        assertEquals("JEENY", idle?.s("app"))
    }

    // UPG-01: a failed launch of an earlier trip ended this one.
    @Test fun upg01_a_launch_of_another_trip_ends_nothing() {
        val h = host(EngineConfig(tripModeEnabled = true))
        val (out, tap) = h.toTap()
        val wd = out.of("timer").first { it.s("id")!!.startsWith("wd") }
        h.tapped(tap, "semantic")
        h.answer(h.send(buildJsonObject { put("e", "timer"); put("id", wd.s("id")) }).of("read").single(), trip())
        val stale = h.send("""{"e":"launched","id":"l999","ok":false}""")
        assertTrue("another launch's failure ends nothing: $stale", stale.of("report").none { it.s("kind") == "trip_finished" })
        assertTrue("an earlier trip's timer reads nothing", h.send("""{"e":"timer","id":"after999"}""").of("read").isEmpty())
    }

    // UPG-07: a wall clock moved forward by the network ended the frame's wait at once.
    @Test fun upg07_the_phones_steady_clock_is_used() {
        val h = host()
        assertEquals(1, h.send("""{"e":"event","t":1,"mono":5000,"tm":5000}""").of("read").size)
        wall += 3_600_000L
        val later = h.send("""{"e":"event","t":2,"mono":6000,"tm":6000}""")
        assertTrue("one second later the read still waits: $later", later.of("read").isEmpty() && later.none { it.s("reason") == "host_frame_lease" })
    }

    // UPG-07: the answers carry their order.
    @Test fun upg07_every_answer_is_numbered() {
        val h = host()
        val a = h.handle(Json.parseToJsonElement("""{"e":"event","t":1}""") as JsonObject)
        val b = h.handle(Json.parseToJsonElement("""{"e":"event","t":2}""") as JsonObject)
        assertEquals((a["seq"] as JsonPrimitive).content.toLong() + 1, (b["seq"] as JsonPrimitive).content.toLong())
    }

    // UPG-01: the replaced tap's timers are cancelled on the phone.
    @Test fun upg01_a_closed_tap_cancels_its_timers() {
        val h = host()
        val (out, tap) = h.toTap()
        val wd = out.of("timer").first { it.s("id")!!.startsWith("wd") }.s("id")
        h.tapped(tap, "semantic")
        val confirm = h.send("""{"e":"event","t":2}""").of("read").single()
        val done = h.answer(confirm, trip())
        assertTrue("its watchdog is cancelled: $done", done.of("cancel").any { it.s("id") == wd })
    }

    // UPG-10: the package's hold went to the phone as one number; its fare and destination parts go with it.
    @Test fun upg10_the_package_sends_the_parts_of_its_hold() {
        // A destination rule and a card whose destination is not drawn yet: the hold is the destination's part. (A card
        // without its fare under a price condition is never decided and is read again, RideApps 2026-11-24: no fare hold.)
        val cfg = EngineConfig(destCheckEnabled = true, destKeywords = "مطار")
        assertEquals("ok", EngineCode.configure(EngineConfigStore.encode(cfg), ""))
        try {
            var top = 1000
            fun line(text: String) = FakeNode(text = text, rect = Bounds(60, top, 1020, top + 60).also { top += 70 })
            val oneAddress = tree(FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق"), line("⃁ 25.50"), line("حي النرجس"),
                FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280)))))
            val answer = EngineCode.decodeRide(EngineCode.read("jeeny", null, 2400, oneAddress, true, false, 0L, 0, 3, false), emptyList())
            assertTrue("a destination wait: $answer", (answer.holdMs ?: 0L) > 0L)
            assertEquals(answer.holdMs, answer.destinationHoldMs)
            assertEquals(0L, answer.priceHoldMs)
        } finally {
            EngineCode.configure(EngineConfigStore.encode(EngineConfig()), "")
        }
    }

    // UPG-05: the late capture's fields cross the bridge with the pending tap.
    @Test fun upg05_the_late_fields_reach_the_phone() {
        val p = PendingRide(25.5, 4, null, 7, 0L, 100L, 0L).apply { lateDestination = "حي الملقا"; latePrice = 26.0 }
        val back = EngineCode.pendingFrom(AcceptHost.pendingJson(p))
        assertEquals("حي الملقا", back.lateDestination)
        assertEquals(26.0, back.latePrice!!, 0.0)
        assertNull(EngineCode.pendingFrom(AcceptHost.pendingJson(PendingRide(25.5, 4, null, 7, 0L, 100L, 0L))).lateDestination)
    }

    // UPG-11: the phone's self-test runs where the package is signed, on the same made-up offers.
    @Test fun upg11_the_self_test_passes_on_this_engine() {
        assertEquals("ok", EngineCode.selfTest())
    }

    // UPG-10 (3): a phone-only key outside timing, switches and decision shut an older package out.
    @Test fun upg10_a_phone_only_key_is_dropped_wherever_it_stands() {
        val raw = """{"version":9,"body":{"schema":12,"switches":{"notification_accept":false},"extra":{"notif_grace_ms":500,"keep":1},"notif_grace_ms":300}}"""
        val out = Json.parseToJsonElement(app.sabbaq.core.engine.EnginePolicy.forPackage(raw, 10)) as JsonObject
        val body = out["body"] as JsonObject
        assertEquals("10", (body["schema"] as JsonPrimitive).content)
        assertTrue(body.toString(), "notif_grace_ms" !in body && "notif_grace_ms" !in (body["extra"] as JsonObject) && "keep" in (body["extra"] as JsonObject))
        assertTrue("notification_accept" !in (body["switches"] as JsonObject))
    }

    // UPG-10 (1): the package says what it speaks, only what both sides speak when the phone said its part.
    @Test fun upg10_the_handshake() {
        val all = Json.parseToJsonElement(EngineCode.handshake("")) as JsonObject
        assertEquals(EngineCode.API.toString(), (all["api"] as JsonPrimitive).content)
        assertEquals(EngineCode.HOST_PROTOCOL.toString(), (all["host"] as JsonPrimitive).content)
        assertEquals(EngineCode.FEATURES.size, (all["features"] as JsonArray).size)
        val both = Json.parseToJsonElement(EngineCode.handshake("""{"features":["mono_clock","unknown"]}""")) as JsonObject
        assertEquals(listOf("mono_clock"), (both["features"] as JsonArray).map { (it as JsonPrimitive).content })
    }

    // UPG-06: the tree is written in one pass, character for character what the JSON objects printed, and read back with
    // each node's own index; a host input may carry it as an array.
    @Test fun upg06_the_wire_tree() {
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "قال \"نعم\"\nثم", description = "ride_offer_btn_accept", viewId = "a:id/b", isClickable = true, rect = Bounds(1, 2, 3, 4)),
            FakeNode(text = null, isEnabled = false, rect = Bounds(5, 6, 7, 8))))
        val (tree, nodes) = EngineCode.encodeTree(root, 2000)
        val expected = kotlinx.serialization.json.buildJsonArray {
            nodes.forEachIndexed { i, n ->
                add(buildJsonObject {
                    put("p", if (i == 0) -1 else 0)
                    n.text?.let { put("t", it) }; n.description?.let { put("ds", it) }; n.className?.let { put("c", it) }; n.viewId?.let { put("v", it) }
                    if (n.isClickable) put("k", 1); if (!n.isEnabled) put("e", 0)
                    val b = n.bounds()
                    put("b", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive(b.left)); add(JsonPrimitive(b.top)); add(JsonPrimitive(b.right)); add(JsonPrimitive(b.bottom)) })
                })
            }
        }.toString()
        assertEquals(expected, tree)
        val back = EngineCode.decodeTree(tree)
        assertEquals(listOf(0, 1, 2), back.map { it.wireIndex })
        assertEquals("قال \"نعم\"\nثم", back[1].text)
        assertEquals(back.map { it.text }, EngineCode.decodeTree(Json.parseToJsonElement(tree) as JsonArray).map { it.text })
        // The package reads a tree sent as an array as it reads one sent as text.
        val h = host()
        val read = h.send("""{"e":"event","t":1}""").of("read").single()
        val out = h.send(Json.parseToJsonElement("""{"e":"read","id":"${read.s("id")}","pkg":"${RideApps.JEENY_PACKAGE}","tree":${offer()}}""") as JsonObject)
        assertEquals("an offer sent as an array is tapped", 1, out.of("tap").size)
    }

    // UPG-09: one built-in key only; a second key signs as well, a foreign or malformed one never.
    @Test fun upg09_any_of_the_publisher_keys_signs() {
        val key = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEoMUvIXnqGc2nLWUJjz7Bi8n6B2edk+rtAoV5+65/EUxwVpHLEE5P7IKZKiuZelR40w642edt9hN7DBDEBtZeag=="
        val sha = "0e45d7b1e4d0859325f3f726cb2104235556c6b6eae04f49883f3bc33d4af2e6"
        val sig = "MEUCIQC3vLO+gl1NC4eef4/hpqUISaMIysnsiiOgZbKDwnGwcgIgOAnLBqH0nClV5X4WuhQT5sgbq4ad4fcyv06nfN9AzoE="
        val body = "engine body".toByteArray()
        assertNull("the second of two keys signs", EngineCodeSignature.problem(body, 3, 1, "live", sha, sig, "not-a-key, $key"))
        assertNull(EngineCodeSignature.problemOfDigest(EngineCodeSignature.sha256(body), 3, 1, "live", sha, sig, key))
        assertEquals("signature", EngineCodeSignature.problem(body, 3, 1, "live", sha, sig, "bm90LWEta2V5"))
        assertEquals("no_key", EngineCodeSignature.problem(body, 3, 1, "live", sha, sig, " , "))
    }
}
