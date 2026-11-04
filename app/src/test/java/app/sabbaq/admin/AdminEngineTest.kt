package app.sabbaq.admin

import app.sabbaq.core.engine.EnginePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The administration's engine-policy editor (0031): what it sends is what the phones accept. */
class AdminEngineTest {
    @Test fun a_draft_becomes_the_body_the_phones_check() {
        val draft = EngineDraft(
            adds = mapOf("jeeny.accept" to "خذها، التقط", "petra.accept_ids" to "accept_btn"),
            removes = mapOf("jeeny.accept" to "take"),
            timing = mapOf("post_accept_timeout_ms" to "8000"),
            rereads = "100, 300",
            switches = EnginePolicy.SWITCHES.associateWith { it != "root_tap" },
        )
        val policy = draft.check().getOrThrow()
        assertTrue("خذها" in policy.list("jeeny.accept") && "التقط" in policy.list("jeeny.accept"))
        assertFalse("take" in policy.list("jeeny.accept"))
        assertEquals(listOf("accept_button", "accept_btn"), policy.list("petra.accept_ids"))
        assertEquals(8000L, policy.timing.postAcceptTimeoutMs)
        assertEquals(listOf(100L, 300L), policy.timing.rereadDelaysMs)
        assertFalse(policy.switches.rootTap)
        assertTrue(policy.switches.turbo)
    }

    @Test fun a_published_body_comes_back_as_the_same_draft() {
        val draft = EngineDraft(adds = mapOf("bolt.accept_ids" to "takeButton"), timing = mapOf("same_ride_cooldown_ms" to "3000"),
            rereads = "150, 400, 900", switches = EnginePolicy.SWITCHES.associateWith { it != "turbo" })
        val again = EngineDraft.of(draft.body())
        assertEquals(draft.check().getOrThrow(), again.check().getOrThrow())
    }

    @Test fun mistakes_are_named_before_anything_is_sent() {
        val errors = (EngineDraft(timing = mapOf("post_accept_timeout_ms" to "100"), rereads = "10, x",
            adds = mapOf("petra.accept_ids" to "accept button")).check().exceptionOrNull() as EnginePolicy.Invalid).errors
        assertTrue("timing:post_accept_timeout_ms" in errors)
        assertTrue("timing:reread_delays_ms" in errors)
        assertTrue("entry:petra.accept_ids" in errors)
        errors.forEach { assertFalse(AdminEngine.errorLabel(it).startsWith("حقل غير معروف")) }
    }

    @Test fun every_list_has_an_arabic_name() {
        assertEquals(EnginePolicy.LISTS.keys, AdminEngine.arabicLabels.keys)
    }

    @Test fun a_sample_from_the_server_is_rebuilt_and_read() {
        val nodes = Json.parseToJsonElement("""[
            {"c":"FrameLayout","v":"","b":[0,0,1080,2400],"k":false,"e":true,"d":0},
            {"c":"TextView","v":"","b":[40,1400,1040,1490],"k":false,"e":true,"t":"يبعد 4 دقائق","d":1},
            {"c":"TextView","v":"","b":[40,1500,1040,1590],"k":false,"e":true,"t":"⃁ 25.50","d":1},
            {"c":"Button","v":"btnaccept","b":[80,2180,1000,2310],"k":true,"e":true,"t":"قبول","d":1},
            {"c":"SabbaqRead","v":"","b":[0,0,0,0],"k":false,"e":true,"t":"p=25.5,m=4","d":1}
        ]""") as JsonArray
        val root = AdminEngine.sampleTree(nodes)
        assertNotNull(root)
        assertEquals(3, root!!.childCount)
        val read = app.sabbaq.core.engine.SampleReplay.read(root, "jeeny", app.sabbaq.core.engine.EngineConfig())
        assertTrue(read.offer)
        assertEquals(4, read.minutes)
    }

    @Test fun a_policy_row_is_read_and_a_broken_one_is_skipped() {
        val ok = AdminEngine.row(Json.parseToJsonElement("""{"version":4,"status":"rollout","body":{"schema":1},"rollout_pct":25,
            "pilot_drivers":["a"],"note":"زر جديد"}""") as JsonObject)
        assertEquals(4, ok!!.version)
        assertTrue(ok.candidate)
        assertEquals("ep4", ok.tag)
        assertEquals(null, AdminEngine.row(Json.parseToJsonElement("""{"status":"draft"}""") as JsonObject))
    }
}
