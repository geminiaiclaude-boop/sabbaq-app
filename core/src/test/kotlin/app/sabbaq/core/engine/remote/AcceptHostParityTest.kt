package app.sabbaq.core.engine.remote

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.FakeNode
import app.sabbaq.core.engine.RideApps
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit A2-07: the package host waits for a destination's place and reports a zone's rejection with its offer, as the phone does. */
class AcceptHostParityTest {
    private var clock = 1_000_000L
    private val host = AcceptHost({ EngineConfig(destExcludeZonesEnabled = true) }, { clock })

    private fun send(input: JsonObject): List<JsonObject> = (host.handle(input)["cmds"] as JsonArray).map { it as JsonObject }
    private fun List<JsonObject>.of(c: String) = filter { (it["c"] as? JsonPrimitive)?.content == c }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content

    private fun offer(): String {
        var top = 1000
        fun line(text: String) = FakeNode(text = text, rect = Bounds(60, top, 1020, top + 60).also { top += 70 })
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق"), line("25.50 ر.س"),
            line("حي النرجس"), line("حي الملقا"), FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280))))
        return EngineCode.encodeTree(root, 2000).first
    }

    @Test fun an_unknown_place_waits_and_the_rejection_carries_its_offer() {
        val read = send(Json.parseToJsonElement("""{"e":"event","t":1}""") as JsonObject).of("read").single()
        val answer = send(buildJsonObject {
            put("e", "read"); put("id", read.s("id")); put("pkg", RideApps.JEENY_PACKAGE); put("tree", offer())
        })
        assertEquals(answer.toString(), 1, answer.of("zones").size)
        var zoneId = answer.of("zones").single().s("id")
        var rejected: JsonObject? = null
        var waits = 0
        repeat(10) {
            if (rejected != null) return@repeat
            val out = send(buildJsonObject { put("e", "zones"); put("id", zoneId); put("reject", "dest_exclude_zone_unknown_reject") })
            rejected = out.of("report").firstOrNull { it.s("kind") == "rejected" }
            out.of("timer").firstOrNull { it.s("id")?.startsWith("zh") == true }?.let { t ->
                waits++
                val asked = send(buildJsonObject { put("e", "timer"); put("id", t.s("id")) }).of("zones")
                assertEquals("the place is asked again after the wait", 1, asked.size)
                zoneId = asked.single().s("id")
            }
        }
        assertEquals("it waits as many times as the policy says", 3, waits)
        assertTrue("the rejection carries the offer the phone records it with", rejected?.get("ride") is JsonObject)
    }

    private fun frameRead(): JsonObject {
        val read = send(Json.parseToJsonElement("""{"e":"event","t":1}""") as JsonObject).of("read").single()
        return read
    }

    @Test fun a_late_zone_answer_or_timer_of_another_request_decides_nothing() {
        // Audit C-1: only the answer to the current question, and the current tap's timers, act.
        val read = frameRead()
        val answer = send(buildJsonObject { put("e", "read"); put("id", read.s("id")); put("pkg", RideApps.JEENY_PACKAGE); put("tree", offer()) })
        val zoneId = answer.of("zones").single().s("id")
        val stale = send(buildJsonObject { put("e", "zones"); put("id", "z999") })
        assertTrue("an answer to another question taps nothing", stale.of("tap").isEmpty() && stale.of("timer").isEmpty())
        val staleTimers = send(buildJsonObject { put("e", "timer"); put("id", "wd999") }) + send(buildJsonObject { put("e", "timer"); put("id", "delay999") })
        assertTrue("another tap's timers read and tap nothing", staleTimers.of("read").isEmpty() && staleTimers.of("tap").isEmpty())
        val own = send(buildJsonObject { put("e", "zones"); put("id", zoneId) })
        assertEquals("the own answer taps", 1, own.of("tap").size)
        val lateTapped = send(buildJsonObject { put("e", "tapped"); put("id", "t999"); put("method", "semantic") })
        assertTrue("a tap id not this tap's reports nothing", lateTapped.of("report").none { it.s("kind") == "tap" })
    }

    @Test fun the_planned_read_survives_the_reads_during_the_zone_wait() {
        // Audit C-2: nine confirmation reads while the zone question is out evicted the planned read; the tap went out
        // as «no_method». Each is let go once used, and the planned read is never the one dropped.
        val read = frameRead()
        val answer = send(buildJsonObject { put("e", "read"); put("id", read.s("id")); put("pkg", RideApps.JEENY_PACKAGE); put("tree", offer()) })
        val zoneId = answer.of("zones").single().s("id")
        repeat(12) {
            val confirm = send(Json.parseToJsonElement("""{"e":"event","t":2}""") as JsonObject).of("read").single()
            val out = send(buildJsonObject { put("e", "read"); put("id", confirm.s("id")); put("pkg", RideApps.JEENY_PACKAGE); put("tree", offer()) })
            assertTrue("the planned read is never forgotten", out.of("forget").none { it.s("read") == read.s("id") })
        }
        val tap = send(buildJsonObject { put("e", "zones"); put("id", zoneId) }).of("tap")
        assertEquals("the tap goes to the planned read", read.s("id"), tap.single().s("read"))
    }
}
