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

    @Test fun a_refusal_for_dropping_live_content_names_what_would_go() {
        // 0098: the server refuses a rollout that drops what the active policy has, and lists it.
        val r = AdminEngine.refusal("""{"ok":false,"error":"drops_live","dropped":["lists:jeeny.accept:+خذها","switches:root_tap","profile:p1","code"]}""")
        assertEquals("drops_live", r?.error)
        assertEquals(4, r?.dropped?.size)
        assertEquals(null, AdminEngine.refusal("""{"ok":true}"""))
        assertEquals("other_candidate", AdminEngine.refusal("""{"ok":false,"error":"other_candidate"}""")?.error)
        val word = AdminEngine.droppedLabel("lists:jeeny.accept:+خذها")
        assertTrue(word.contains("«خذها»") && word.startsWith(AdminEngine.listLabel("jeeny.accept")))
        assertTrue(AdminEngine.droppedLabel("lists:jeeny.accept:-قبول").contains("«قبول»"))
        assertTrue(AdminEngine.droppedLabel("profile:p1").endsWith("p1"))
        assertEquals("unknown:thing", AdminEngine.droppedLabel("unknown:thing"))
    }

    @Test fun a_published_body_comes_back_as_the_same_draft() {
        val draft = EngineDraft(adds = mapOf("bolt.accept_ids" to "takeButton"), timing = mapOf("same_ride_cooldown_ms" to "3000"),
            rereads = "150, 400, 900", switches = EnginePolicy.SWITCHES.associateWith { it != "turbo" })
        val again = EngineDraft.of(draft.body())
        assertEquals(draft.check().getOrThrow(), again.check().getOrThrow())
    }

    @Test fun the_reading_part_makes_a_schema_two_body_that_comes_back_the_same() {
        val draft = EngineDraft(missingMinutes = "5", unknownTime = "fail", phrases = "أقل من دقيقة = 1\nقريب جدًا: 2")
        val policy = draft.check().getOrThrow()
        assertEquals(EnginePolicy.MissingMinutes.Fixed(5), policy.reading.jeenyMissingMinutes)
        assertFalse(policy.reading.unknownTimePasses)
        assertEquals(listOf("أقل من دقيقة" to 1, "قريب جدًا" to 2), policy.reading.jeenyTimePhrases.map { it.text to it.minutes })
        assertEquals("2", draft.body()["schema"].toString())
        assertEquals(policy, EngineDraft.of(draft.body()).check().getOrThrow())
    }

    /** Schema 6: the decision rules the administration edits come back the same and pass the phones' own check. */
    @Test fun the_decision_part_makes_a_schema_six_body_that_comes_back_the_same() {
        val draft = EngineDraft(destinationHold = "350", decisionFlags = mapOf("keep_condition_reason" to false, "other_language" to true),
            placeTerms = "العليا, Olaya\nالكورنيش الشمالي، North Corniche")
        assertEquals("6", draft.body()["schema"].toString())
        val p = draft.check().getOrThrow()
        assertEquals(350L, p.decision.destinationHoldMs)
        assertFalse(p.decision.keepConditionReason)
        assertTrue(p.decision.otherLanguage)
        assertEquals(listOf(listOf("العليا", "Olaya"), listOf("الكورنيش الشمالي", "North Corniche")), p.decision.placeTerms)
        val back = EngineDraft.of(draft.body())
        assertEquals(draft.body(), back.body())
        assertEquals("no decision rule: the draft stays below schema 6", "1", EngineDraft(decisionFlags = mapOf("other_language" to true)).body()["schema"].toString())
        assertTrue(EngineDraft(destinationHold = "900").check().isFailure)
        val cycle = EngineDraft(adds = mapOf("apps.jeeny_packages" to "com.jeeny.captain"), timing = mapOf("min_tap_hold_ms" to "60"),
            maxHolds = "3", clockTamperHours = "6")
        assertEquals("packages and the new timings are schema 6", "6", cycle.body()["schema"].toString())
        val parsed = cycle.check().getOrThrow()
        assertEquals(listOf("com.jeeny.captain"), parsed.list("apps.jeeny_packages"))
        assertEquals(3, parsed.decision.maxHolds)
        assertEquals(cycle.body(), EngineDraft.of(cycle.body()).body())
    }

    @Test fun a_draft_stays_schema_one_until_it_uses_a_schema_two_part() {
        assertEquals("1", EngineDraft(adds = mapOf("jeeny.accept" to "خذها")).body()["schema"].toString())
        assertEquals("2", EngineDraft(adds = mapOf("verify.active_ride" to "انطلقنا الآن")).body()["schema"].toString())
        assertTrue(EngineDraft(adds = mapOf("verify.active_ride" to "انطلقنا الآن")).check().isSuccess)
    }

    @Test fun reading_mistakes_are_named_in_words() {
        listOf(EngineDraft(missingMinutes = "61"), EngineDraft(unknownTime = "x"), EngineDraft(phrases = "بلا فاصل")).forEach { draft ->
            val errors = (draft.check().exceptionOrNull() as EnginePolicy.Invalid).errors
            assertTrue(errors.isNotEmpty())
            errors.forEach { assertFalse(it, AdminEngine.errorLabel(it).startsWith("حقل غير معروف")) }
        }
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
