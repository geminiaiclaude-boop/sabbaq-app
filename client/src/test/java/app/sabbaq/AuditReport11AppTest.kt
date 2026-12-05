package app.sabbaq

import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.ScreenSampler
import app.sabbaq.fleet.EnginePolicyRepository
import app.sabbaq.fleet.ScreenSamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 11 on the phone's side: refused policies, wordless samples, the learnt words by push. */
class AuditReport11AppTest {
    private fun src(path: String) = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .map { java.io.File(it, path) }.first { it.isFile }.readText()

    // UPG-07: a refused policy said only its version.
    @Test fun upg07_a_refused_policy_says_why() {
        val detail = EnginePolicyRepository.refusedDetail(14, EnginePolicy.Invalid(listOf("tap:methods", "schema", "Lists/Jeeny Accept", "x")))
        assertEquals("v=14,e=tap:methods-schema-lists_jeeny_accept", detail)
        assertTrue(Regex("^[a-z0-9_.:=,-]{1,96}$").matches(detail))
        assertEquals("v=3", EnginePolicyRepository.refusedDetail(3, IllegalStateException("x")))
        assertTrue(EnginePolicyRepository.refusedDetail(1, EnginePolicy.Invalid(List(20) { "e".repeat(30) })).length <= 96)
    }

    // UPG-06: a sample with no words took a place of the day's few, though the server stores none.
    @Test fun upg06_a_wordless_sample_is_not_sent() {
        fun node(c: String, t: String?) = ScreenSampler.Node(c, "", intArrayOf(0, 0, 1, 1), false, true, t, 0)
        val empty = ScreenSampler.Sample(listOf(node("FrameLayout", null), node("SabbaqRead", "p=6.33,m=4")), "0000000000000000", false)
        assertTrue(ScreenSamples.wordless(empty))
        assertFalse(ScreenSamples.wordless(ScreenSampler.Sample(listOf(node("TextView", "قبول")), "0000000000000000", false)))
        val s = src("client/src/main/java/app/sabbaq/fleet/ScreenSamples.kt")
        assertEquals("every send checks it before the day's count", 4, Regex("if \\(wordless\\(sample\\) \\|\\| !markSent\\(").findAll(s).count())
    }

    // UPG-07: a word the fleet learnt waited for the six-hour refresh; the push's sync asks for the words too.
    @Test fun upg07_the_push_brings_the_learnt_words() {
        val sync = src("client/src/main/java/app/sabbaq/notifications/NotificationSyncJob.kt")
        assertEquals(2, Regex("step \\{ app\\.sabbaq\\.fleet\\.FleetRepository\\.refreshLexicon\\(\\) \\}").findAll(sync).count())
        assertTrue("perform private.engine_policy_announce();" in src("supabase/migrations/0131_audit_report11.sql")
            .substringAfter("function private.lexicon_change(").substringBefore("revoke all"))
    }

    // UPG-09: a tap that fails or is never confirmed is fixed remotely (rule 11), not by an update.
    @Test fun upg09_tap_and_confirmation_failures_are_remote() {
        val d = src("admin/src/main/java/app/sabbaq/admin/AdminDiagnostics.kt")
        val tail = d.substringAfter("// A click result with no reason is a click too").substringBefore("The app is accepting orders")
        assertFalse(tail, "AdminAction.UPDATE" in tail)
        assertEquals(2, Regex("return remote\\(").findAll(tail).count())
    }
}
