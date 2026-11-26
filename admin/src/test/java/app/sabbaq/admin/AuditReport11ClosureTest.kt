package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit report 11 UPG-12: a confirmed rate on a small count carries its 95% Wilson range (v3 read «60%» on five taps). */
class AuditReport11ClosureTest {
    @Test fun upg12_a_small_count_shows_its_range_and_a_large_one_the_rate_alone() {
        assertEquals("60% (23–89%)", AppStats.pctRange(3, 5))
        assertEquals("0% (0–49%)", AppStats.pctRange(0, 4))
        assertEquals("60%", AppStats.pctRange(18, 30))
        assertEquals("—", AppStats.pctRange(0, 0))
    }

    // 05 H-02/I-02: the supported prompt from Android 11; a cancel keeps the lock, a prompt that cannot run says so.
    @Test fun h02_the_idle_lock_asks_with_the_supported_prompt() {
        org.junit.Assert.assertTrue(AdminLock.usePrompt(30, 0))
        org.junit.Assert.assertFalse("below Android 11 the keyguard confirmation", AdminLock.usePrompt(29, 0))
        org.junit.Assert.assertFalse("nothing enrolled and no lock: not the prompt", AdminLock.usePrompt(34, 11))
        org.junit.Assert.assertFalse("the user cancelled: still locked, no «unavailable»", AdminLock.unavailable(10))
        org.junit.Assert.assertTrue(AdminLock.unavailable(14))
        // The panel uses it, and the deprecated intent only where the prompt cannot run.
        val panel = java.io.File("src/main/java/app/sabbaq/ui/admin/AdminPanel.kt").readText()
        org.junit.Assert.assertTrue(panel.contains("androidx.biometric.BiometricPrompt(") && panel.contains("AdminLock.usePrompt("))
    }
}
