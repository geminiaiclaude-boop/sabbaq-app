package app.sabbaq

import app.sabbaq.ui.SaudiLoginInput
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit report 06 (the server's SQL and Edge functions): the app-side and Edge parts, held by what the code says. */
class AuditReport06Test {
    private fun fn(name: String) = File("../supabase/functions/$name/index.ts").readText().replace("\r\n", "\n")

    /** F-06: the app's password rule is the server's, bytes included (40 Arabic letters were refused there as weak). */
    @Test fun f06_password_rule_is_the_servers() {
        assertTrue(SaudiLoginInput.isUsablePassword("abcdef"))
        assertTrue(SaudiLoginInput.isUsablePassword("ب".repeat(36)))
        assertFalse(SaudiLoginInput.isUsablePassword("ب".repeat(40)))
        assertFalse(SaudiLoginInput.isUsablePassword(" abcdef"))
        assertFalse("body.password.slice(0, 200)" in fn("phone-access"))
    }

    /** H-06: dead tokens are deleted in small batches, a 401 is retried with a fresh token, and connections are bounded. */
    @Test fun h06_push_send() {
        val s = fn("push-send")
        assertTrue("byLength(gone, 6_000)" in s)  // Gemini 279 #142: batched by the address's length
        assertTrue("if (again.length > 0) {" in s && "if (fresh === bearer) throw" in s)  // #5: every row retries with a fresh token
        assertTrue("4, (item) => (async () => {" in s)
        assertTrue(".gt(\"token\", last)" in s)
        assertFalse(".range(from, from + 999)" in s)
    }

    /** M-04: the autoheal function checks its input first, answers JSON, and never returns the database's words. */
    @Test fun m04_engine_autoheal() {
        val s = fn("engine-autoheal")
        assertTrue("if (req.method !== \"POST\") return reply({ error: \"method\" }, 405);" in s)
        assertTrue("if (authError) return reply({ error: \"server\" }, 503);" in s)
        assertFalse("error.message" in s)
        assertTrue(s.indexOf("|| !/^(jeeny|bolt|petra)$/.test(provider)") < s.indexOf("autoheal_samples"))
    }
}
