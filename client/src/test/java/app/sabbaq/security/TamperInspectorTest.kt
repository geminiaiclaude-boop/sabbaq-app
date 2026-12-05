package app.sabbaq.security

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TamperInspectorTest {
    private val good = "ab12cd34"
    private val signers = setOf("ab12cd34", "ffee0011")

    @Test fun a_genuine_signed_release_is_not_tampered() {
        assertFalse(TamperInspector.isTampered(good, signers, debuggable = false, debuggerAttached = false))
        // Case and surrounding spaces in the configured value do not matter.
        assertFalse(TamperInspector.isTampered("  AB12CD34 ", signers, debuggable = false, debuggerAttached = false))
    }

    @Test fun a_copy_signed_by_google_play_passes_when_its_certificate_is_listed() {
        val both = "ab12cd34, 99887766"
        assertFalse(TamperInspector.isTampered(both, setOf("ab12cd34"), debuggable = false, debuggerAttached = false))
        assertFalse(TamperInspector.isTampered(both, setOf("99887766"), debuggable = false, debuggerAttached = false))
        assertTrue(TamperInspector.isTampered(both, setOf("deadbeef"), debuggable = false, debuggerAttached = false))
    }

    @Test fun a_different_signature_is_tampered_when_a_signature_is_configured() {
        assertTrue(TamperInspector.isTampered(good, setOf("deadbeef"), debuggable = false, debuggerAttached = false))
    }

    @Test fun a_signature_that_could_not_be_read_never_strands_the_driver() {
        assertFalse(TamperInspector.isTampered(good, null, debuggable = false, debuggerAttached = false))
    }

    @Test fun no_configured_signature_never_refuses_on_the_signature_alone() {
        assertFalse(TamperInspector.isTampered("", setOf("anything"), debuggable = false, debuggerAttached = false))
        assertFalse(TamperInspector.isTampered("   ", setOf("anything"), debuggable = false, debuggerAttached = false))
    }

    @Test fun a_debuggable_release_or_an_attached_debugger_is_always_tampered() {
        assertTrue(TamperInspector.isTampered(good, signers, debuggable = true, debuggerAttached = false))
        assertTrue(TamperInspector.isTampered(good, signers, debuggable = false, debuggerAttached = true))
        assertTrue(TamperInspector.isTampered("", signers, debuggable = true, debuggerAttached = false))
    }

    @Test fun sabbaqs_own_debug_build_is_never_refused() {
        assertFalse(TamperInspector.isTampered(good, setOf("deadbeef"), debuggable = true, debuggerAttached = true, debugBuild = true))
    }

    @Test fun the_release_is_pinned_and_refuses_to_build_with_an_unlisted_key() {
        val pin = File("../config/public-backend.properties").readLines().first { it.startsWith("SIGNING_CERT_SHA256=") }.substringAfter('=')
        assertTrue(pin, Regex("[0-9a-f]{64}(,[0-9a-f]{64})*").matches(pin))
        assertTrue(File("../gradle/sabbaq-release.gradle.kts").readText().contains("actualCert !in pinnedCerts"))
    }

    @Test fun obfuscated_builds_still_report_where_a_crash_happened() {
        val moved = listOf("Sabbaq 2 (1)", "time: t", "java.lang.IllegalStateException",
            "  at java.util.ArrayList.get(ArrayList.java:1)", "  at android.os.Handler.post(Unknown Source:2)", "  at a.b.c(SourceFile:12)")
        assertEquals("a.b.c(SourceFile:12)", app.sabbaq.CrashLog.firstOwnFrame(moved))
        assertEquals(null, app.sabbaq.CrashLog.firstOwnFrame(moved.take(5)))
    }
}
