package app.sabbaq.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini 279 #57, #61: the stores read from disk off the main thread, and nothing uses them before the read is done. */
class BackgroundLoadTest {
    @Test fun a_store_never_started_does_not_wait() {
        val load = BackgroundLoad("t")
        assertEquals(1, load.locked(Any()) { 1 })
    }

    @Test fun a_use_waits_for_the_read_and_sees_its_data() {
        val load = BackgroundLoad("t")
        val lock = Any()
        var entries = emptyList<String>()
        load.start { Thread.sleep(150); synchronized(lock) { entries = listOf("from disk") } }
        // A write right after the start: before, the read landed after it and wiped it.
        load.locked(lock) { entries = entries + "new" }
        assertEquals(listOf("from disk", "new"), entries)
    }

    @Test fun the_start_does_not_block_its_caller() {
        val load = BackgroundLoad("t")
        val started = System.nanoTime()
        load.start { Thread.sleep(300) }
        assertTrue(System.nanoTime() - started < 200_000_000L)
        load.await()
    }

    @Test fun every_store_uses_it() {
        val root = java.io.File("src/main/java/app/sabbaq")
        for (f in listOf("stats/OfferDecisionLogStore.kt", "stats/OfferStatsStore.kt")) {
            val s = java.io.File(root, f).readText()
            assertTrue(f, "loader.start {" in s)
            assertEquals(f, 1, Regex("= synchronized\\(lock\\)").findAll(s).count())
        }
        assertTrue("loader.await()" in java.io.File(root, "service/ProfileRepository.kt").readText())
    }
}
