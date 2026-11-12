package app.sabbaq.admin

import app.sabbaq.core.OfferTelemetryContract
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A start from the floating button that fails says why, to the administration too (2026-11-12: three failed starts,
 * then a driver stopped for a day with nothing to say what blocked it), and every cause fits the telemetry's code.
 */
class BubbleStartFailureTest {
    private val causes = listOf("not_wanted", "no_session", "no_disclosure", "no_notifications", "refused", "security")

    @Test fun every_cause_fits_the_reason_code() {
        for (c in causes) {
            val code = "monitoring_off:bubble_fail.$c"
            assertTrue(code, code.length <= OfferTelemetryContract.MAX_REASON_LENGTH && Regex("^[a-z0-9_.:-]+$").matches(code))
        }
    }

    @Test fun the_administration_reads_the_cause() {
        val label = AdminDiagnostics.reasonLabel("PAUSED", "monitoring_off:bubble_fail.no_notifications")
        assertTrue(label, "الزر العائم" in label && "إشعارات سبّاق غير مسموحة" in label)
        assertTrue("تعذر بدؤها" in AdminDiagnostics.reasonLabel("PAUSED", "monitoring_off:bubble_start_failed"))
    }
}
