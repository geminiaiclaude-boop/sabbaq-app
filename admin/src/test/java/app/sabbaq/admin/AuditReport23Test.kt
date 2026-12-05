package app.sabbaq.admin

import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.TapLadder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit 23 (the administration's leftovers in the drivers' code and network layer): what moved and what it keeps. */
class AuditReport23Test {
    private val repo = File("..").canonicalFile
    private fun src(path: String) = File(repo, path).readText()

    @Test fun a15_every_timing_key_has_its_value_in_the_editor() {
        val t = EnginePolicy.Timing()
        for (key in EnginePolicy.TIMING_BOUNDS.keys) assertTrue("$key resolves", runCatching { AdminEngine.timingValue(t, key) }.isSuccess)
        assertTrue("an unknown key is no silent 0", runCatching { AdminEngine.timingValue(t, "no_such_timing_ms") }.isFailure)
        assertEquals(TapLadder.SEMANTIC_CAP_MS, AdminEngine.timingValue(EnginePolicy.DEFAULT.timing, "semantic_cap_ms"))
    }

    @Test fun c03_the_driver_uploads_into_their_own_folder_only() {
        val client = src("client/src/main/java/app/sabbaq/network/SupabaseClient.kt")
        assertTrue("suspend fun uploadSupportFile(bytes: ByteArray, audio: Boolean)" in client)
        assertTrue(src("client/src/main/java/app/sabbaq/support/SupportRepository.kt").contains("SupabaseClient.uploadSupportFile(bytes, audio)"))
        assertTrue(src("admin/src/main/java/app/sabbaq/admin/AdminRepository.kt").contains("SupabaseClient.uploadSupportObject(driverId, bytes, audio)"))
    }

    @Test fun c02_the_account_rules_are_set_once_at_start() {
        val center = src("client/src/main/java/app/sabbaq/notifications/NotificationCenter.kt")
        // Gemini 279 #47: no switch for the administration in the shared inbox; the drivers' app asks for its rules.
        assertFalse("accountRules" in center)
        assertTrue("NotificationCenter.useAccountRules()" in src("client/src/main/java/app/sabbaq/App.kt"))
        assertFalse("useAccountRules" in src("admin/src/main/java/app/sabbaq/admin/AdminApp.kt"))
    }

    @Test fun a09_d04_what_the_drivers_core_still_needs_stays() {
        // SampleReplay is the profile gate's reader (core ProfileGate: the server's writer and the repair tools).
        assertTrue("SampleReplay.read(" in src("core/src/replay/kotlin/app/sabbaq/core/engine/ProfileGate.kt"))
        // The first unread message is asked by both sides: the administration's opens at the driver's unread lines.
        assertTrue("SupportSender.ADMIN)" in src("admin/src/main/java/app/sabbaq/ui/admin/AdminSupportSection.kt"))
    }

    @Test fun a13_the_city_list_is_the_administrations() {
        // The drivers' app lists its country's cities too since Gemini 279 #40 (a driver with no position picks one);
        // the administration reads every country's through its own AdminCities.
        // The zones' country's cities (audit 29 H-06).
        assertTrue("AdminCities.of(context, country)" in src("admin/src/main/java/app/sabbaq/ui/admin/AdminZonesCard.kt"))
    }
}
