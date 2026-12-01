package app.sabbaq.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 33-02: the Bolt and Petra words are built once per policy, and the word count needs no pattern. */
class CompiledPoliciesTest {
    @Test fun words_are_built_once_per_policy() {
        val p = EnginePolicy.DEFAULT
        assertSame(p.boltWords, p.boltWords)
        assertSame(p.petraWords, p.petraWords)
    }

    @Test fun word_count_matches_the_split() {
        assertTrue(JeenyScreenReader.wordsAtMost("  متصل   الآن ", 3))
        assertTrue(JeenyScreenReader.wordsAtMost("", 3))
        assertFalse(JeenyScreenReader.wordsAtMost("a b c d", 3))
    }
}
