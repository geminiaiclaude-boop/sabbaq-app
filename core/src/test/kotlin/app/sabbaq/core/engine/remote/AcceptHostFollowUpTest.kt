package app.sabbaq.core.engine.remote

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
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

/** Audit I-6 (2026-11-24): the package runs a live profile's after-accept taps, as the phone's own engine does. */
class AcceptHostFollowUpTest {
    private var clock = 1_000_000L
    private val policy = EnginePolicy.parse(Json.parseToJsonElement("""{"version":3,"body":{"schema":5,"profiles":[{"id":"confirm2",
        "app":"jeeny","mode":"live","when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]},
        "after_accept":[{"find":[{"text":"تأكيد القبول"}],"within_ms":1500}]}]}}""") as JsonObject).getOrThrow()
    private val host = AcceptHost({ EngineConfig(policy = policy) }, { clock })

    private fun send(input: JsonObject): List<JsonObject> = (host.handle(input)["cmds"] as JsonArray).map { it as JsonObject }
    private fun List<JsonObject>.of(c: String) = filter { (it["c"] as? JsonPrimitive)?.content == c }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content

    private fun tree(vararg lines: String): String {
        var top = 1000
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = lines.map { t ->
            FakeNode(text = t, isClickable = true, rect = Bounds(60, top, 1020, top + 60).also { top += 90 }) })
        return EngineCode.encodeTree(root, 2000).first
    }

    @Test fun the_second_confirmation_is_tapped_after_the_accept() {
        val read = send(Json.parseToJsonElement("""{"e":"event","t":1}""") as JsonObject).of("read").single()
        val tap = send(buildJsonObject {
            put("e", "read"); put("id", read.s("id")); put("pkg", RideApps.JEENY_PACKAGE)
            put("tree", tree("يبعد 4 دقائق", "25.50 ر.س", "حي النرجس", "حي الملقا", "قبول العرض"))
        }).of("tap").single()
        val timer = send(buildJsonObject { put("e", "tapped"); put("id", tap.s("id")); put("method", "semantic") })
            .of("timer").first { it.s("id")!!.startsWith("fu") }
        clock += 120
        val followRead = send(buildJsonObject { put("e", "timer"); put("id", timer.s("id")) }).of("read").single()
        val out = send(buildJsonObject {
            put("e", "read"); put("id", followRead.s("id")); put("pkg", RideApps.JEENY_PACKAGE); put("tree", tree("تأكيد القبول"))
        })
        assertTrue("the step's control is tapped: $out", out.of("tap").single().s("id")!!.startsWith("f"))
        assertEquals("follow_up", out.of("report").single().s("kind"))
    }
}
