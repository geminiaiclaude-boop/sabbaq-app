package app.sabbaq.fleet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #6: a package whose configure or self-test kept failing was reloaded with backoff for ever (about 48
 * sandbox starts a day while the policy named it). Three failures in a row on the same package and WebView now stop
 * it (rc_load_final) until the package or the WebView changes; one failure is still retried (it can be a moment).
 */
class RemoteEngineSelfTestGuardTest {
    @Test fun three_in_a_row_are_final_and_a_new_webview_or_package_starts_again() {
        val guard = RemoteEngine.SelfTestGuard(limit = 3)
        val key = RemoteEngine.SelfTestGuard.key(ref = "7:abc", webView = 100)
        assertFalse(guard.failed(key))
        assertFalse(guard.failed(key))
        assertTrue("no fourth schedule", guard.failed(key))
        assertFalse("a WebView update is tried again", guard.failed(RemoteEngine.SelfTestGuard.key("7:abc", 101)))
        guard.reset()
        assertFalse(guard.failed(key))
    }

    @Test fun the_final_mark_is_checked_before_loading_and_cleared_by_success() {
        val source = File("src/main/java/app/sabbaq/fleet/RemoteEngine.kt").readText()
        assertTrue("if (finalKey(context) == guardKey) { state = State.FAILED; return }" in source)
        assertTrue("report(\"rc_load_final\"" in source)
        assertTrue("selfTests.reset()" in source)
    }
}
