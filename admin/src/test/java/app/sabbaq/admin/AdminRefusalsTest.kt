package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient.FeatureException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review admin #1, #2: a 200 answer that says «not done» was read as success. */
class AdminRefusalsTest {
    private fun refusal(block: () -> Unit): FeatureException? = runCatching(block).exceptionOrNull() as? FeatureException

    @Test fun an_unblock_of_a_vanished_account_is_a_refusal() {
        val e = refusal { AdminRepository.okOrRefused("""{"ok":false,"error":"not_found"}""") }
        assertEquals("not_found", e?.serverCode)
        assertTrue(runCatching { AdminRepository.okOrRefused("""{"ok":true}""") }.isSuccess)
        assertEquals("not_found", refusal { AdminRepository.okOrRefused("not json") }?.serverCode)
    }

    @Test fun false_from_a_boolean_admin_function_is_a_refusal() {
        assertEquals("not_found", refusal { AdminRepository.trueOrGone("false") }?.serverCode)
        assertTrue(runCatching { AdminRepository.trueOrGone(" true\n") }.isSuccess)
        assertTrue(AdminErrors.text("not_found") != null)
    }
}
