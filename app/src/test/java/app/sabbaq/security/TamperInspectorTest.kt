package app.sabbaq.security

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

    @Test fun a_different_signature_is_tampered_when_a_signature_is_configured() {
        assertTrue(TamperInspector.isTampered(good, setOf("deadbeef"), debuggable = false, debuggerAttached = false))
        assertTrue(TamperInspector.isTampered(good, emptySet(), debuggable = false, debuggerAttached = false))
    }

    @Test fun no_configured_signature_never_refuses_on_the_signature_alone() {
        // Debug and CI builds leave SIGNING_CERT_SHA256 empty; the signature check must stay off.
        assertFalse(TamperInspector.isTampered("", setOf("anything"), debuggable = false, debuggerAttached = false))
        assertFalse(TamperInspector.isTampered("   ", emptySet(), debuggable = false, debuggerAttached = false))
    }

    @Test fun a_debuggable_build_or_an_attached_debugger_is_always_tampered() {
        assertTrue(TamperInspector.isTampered(good, signers, debuggable = true, debuggerAttached = false))
        assertTrue(TamperInspector.isTampered(good, signers, debuggable = false, debuggerAttached = true))
        // Even with the signature check off.
        assertTrue(TamperInspector.isTampered("", signers, debuggable = true, debuggerAttached = false))
    }
}
