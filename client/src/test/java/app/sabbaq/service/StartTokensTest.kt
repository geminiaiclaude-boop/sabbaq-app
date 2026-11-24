package app.sabbaq.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit A3-08: each notice keeps its own start token, and an expired one is gone. */
class StartTokensTest {
    @Test fun tokens_live_and_expire() {
        val stored = StartTokens.write(listOf("boot" to 2_000L, "offer" to 5_000L))
        assertEquals(listOf("boot", "offer"), StartTokens.live(stored, 1_000L).map { it.first })
        assertEquals(listOf("offer"), StartTokens.live(stored, 3_000L).map { it.first })
        assertEquals("a token stored before the list is one live token", listOf("old"), StartTokens.live("old", 0L).map { it.first })
        assertEquals(emptyList<String>(), StartTokens.live("", 0L).map { it.first })
    }
}
