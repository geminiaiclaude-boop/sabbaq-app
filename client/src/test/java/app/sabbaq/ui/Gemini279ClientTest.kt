package app.sabbaq.ui

import app.sabbaq.network.ClientFailure
import app.sabbaq.network.LicenseState
import app.sabbaq.network.LicenseStateException
import app.sabbaq.network.SupabaseWire.ClientRequestException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Gemini's unified review (279 items), the drivers' shared code. */
class Gemini279ClientTest {
    /** #18: the screens decide by the failure's code; a reworded sentence keeps its meaning (it fell to the generic text). */
    @Test fun n18_failures_are_decided_by_code_not_by_sentence() {
        val reworded = ClientRequestException("صياغة أخرى للرسالة", failure = ClientFailure.ACCOUNT_GONE)
        assertEquals("This account no longer exists.", DeletionErrorText.shown(reworded, ar = false))
        assertEquals(ClientFailure.DEVICE_OTHER, ClientFailure.of(LicenseStateException(LicenseState.DEVICE_MISMATCH, "أي نص")))
        assertEquals(ClientFailure.BANNED, ClientFailure.of(LicenseStateException(LicenseState.REJECTED, "أي نص")))
        assertNull(ClientFailure.of(IllegalStateException("الحساب مرتبط بجهاز آخر")))
        assertEquals(TrialError.Kind.RELOGIN, TrialError.kind(ClientRequestException("x", failure = ClientFailure.SESSION_ENDED)))
        assertEquals(TrialError.Kind.CANNOT, TrialError.kind(ClientRequestException("y", failure = ClientFailure.TRIAL_REFUSED)))
        assertEquals(TrialError.Kind.RATE, TrialError.kind(ClientRequestException("z", failure = ClientFailure.RATE_LIMITED)))
    }

    /** #18: no screen compares a network sentence any more. */
    @Test fun n18_no_screen_matches_the_network_sentences() {
        val sentences = listOf("الحساب مرتبط بجهاز آخر", "تم حظر أو رفض الحساب", "يلزم تحديث التطبيق قبل استخدام الخدمة",
            "الرمز غير صحيح أو استُخدم مسبقًا", "هذا الحساب مرتبط بجهاز آخر")
        for (file in listOf("ui/LoginCards.kt", "ui/AccountCards.kt", "ui/SubscriptionScreen.kt")) {
            val src = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$file")
            sentences.forEach { s -> assert(!src.contains("\"$s\" ->")) { "$file still matches «$s»" } }
        }
    }
}
