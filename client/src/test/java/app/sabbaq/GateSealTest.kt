package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Audit C-01 / H-01 (2026-11-24): the tap gate's saved times are sealed with the server-time anchor, written with their
 * seal in one edit, checked under one lock, and a removed seal on a phone whose key already existed is tampering.
 * The keystore is Android's, so the rules are held on the source, as the project's other wiring tests do.
 */
class GateSealTest {
    private val src = sequenceOf(File("src/main/java/app/sabbaq/Settings.kt"), File("client/src/main/java/app/sabbaq/Settings.kt"))
        .first { it.exists() }.readText()

    @Test fun every_sealed_input_is_written_only_with_its_seal() {
        for (key in listOf("KEY_SUBSCRIPTION_ENDS_AT", "KEY_NEWEST_SEEN", "KEY_ANCHOR_WALL", "KEY_ANCHOR_ELAPSED", "KEY_ANCHOR_BOOT")) {
            val writes = Regex("put(?:Long|Int)\\($key").findAll(src).count()
            assertEquals("$key is written in sealedWrite alone", 1, writes)
        }
        assertFalse("no anchor is written outside the seal", Regex("clock_anchor_\\w+\", value").containsMatchIn(src))
    }

    @Test fun the_anchor_is_sealed_and_a_removed_seal_is_tampering() {
        assertTrue("the seal covers the anchor", "v2|\$ends|\$newest|\$anchorWall|\$anchorElapsed|\$anchorBoot" in src)
        assertTrue("a seal removed by hand on a phone whose key existed holds nothing", "GateSeal.keyExisted -> false" in src)
        assertTrue("the first seal is carried over, not refused", "legacy != null -> java.security.MessageDigest.isEqual(legacyMac" in src)
        assertTrue("a broken seal never seals the forged period", "SealedInputs(0L, stored.newest, 0L, -1L, -1)" in src)
    }

    @Test fun the_check_reads_under_the_lock() {
        assertTrue(Regex("get\\(\\) = synchronized\\(gateSealLock\\) \\{ if \\(gateSealHoldsLocked\\(\\)\\) sealedStored\\(\\)\\.ends").containsMatchIn(src))
        assertFalse("the old unlocked check is gone", "private fun gateSealHolds()" in src)
    }
}
