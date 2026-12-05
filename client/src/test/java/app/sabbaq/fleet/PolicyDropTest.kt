package app.sabbaq.fleet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #4: one failure record served whatever policy was current, so two reader failures under v4 and one
 * under the server's fix v5 dropped v5, and the local block lasted for ever: the fixed policy was refused on that
 * phone from then on.
 */
class PolicyDropTest {
    @Test fun failures_under_the_previous_policy_do_not_drop_the_next() {
        val failures = ReaderFailures(windowMs = 600_000, limit = 3)
        assertFalse(failures.record(4, 1_000))
        assertFalse(failures.record(4, 2_000))
        // The server's fix arrives; even without the reset on switch, v4's failures are not v5's.
        assertFalse(failures.record(5, 3_000))
        assertFalse(failures.record(5, 4_000))
        assertTrue("three under v5 itself still drop it", failures.record(5, 5_000))
    }

    @Test fun switching_policy_resets_the_count() {
        val failures = ReaderFailures(windowMs = 600_000, limit = 3)
        failures.record(5, 1_000); failures.record(5, 2_000)
        failures.reset()
        assertFalse(failures.record(5, 3_000))
        val repo = File("src/main/java/app/sabbaq/fleet/EnginePolicyRepository.kt").readText()
        val switch = repo.substring(repo.indexOf("private fun switchTo("))
        assertTrue("switchTo resets the failures", switch.substring(0, switch.indexOf("\n    }")).contains("failures.reset()"))
    }

    @Test fun a_local_block_expires_and_belongs_to_the_build_that_set_it() {
        val day = 24 * 60 * 60_000L
        val entries = PolicyBlocklist.add(emptyList(), version = 5, versionCode = 100, nowMs = 0)
        assertEquals(setOf(5), PolicyBlocklist.active(entries, 100, day / 2))
        assertEquals("a day later the server's policy is taken again (Gemini 279 #136)", emptySet<Int>(), PolicyBlocklist.active(entries, 100, 2 * day))
        assertEquals("an updated app is not bound by the old build's block", emptySet<Int>(), PolicyBlocklist.active(entries, 101, day))
        val saved = PolicyBlocklist.encode(entries)
        assertEquals(entries, PolicyBlocklist.decode(saved, 100, day / 2))
    }

    @Test fun blocks_saved_by_older_builds_are_kept_for_a_week_then_dropped() {
        val now = 1_000_000L
        val read = PolicyBlocklist.decode(setOf("4", "junk", "7@1@2"), versionCode = 100, nowMs = now)
        assertEquals("the old plain entry, not the expired or malformed ones", listOf(PolicyBlocklist.Entry(4, 100, now + PolicyBlocklist.TTL_MS)), read)
    }
}
