package app.sabbaq.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit A4-01: what began on one session never acts on the next one. */
class SessionGenerationTest {
    @Test fun a_refusal_of_an_old_session_does_not_clear_the_new_one() {
        val store = AuthSessionStore(MonotonicClock { 0L })
        val a = store.beginAuthentication()
        assertTrue(store.activate(a, "token-a"))
        val before = store.generation()
        val b = store.beginAuthentication()
        assertTrue(store.activate(b, "token-b"))
        assertNotEquals("a sign-in moves the generation", before, store.generation())
        assertFalse("the old session's refusal finds nothing to clear", store.clearIfMatches("token-a"))
        assertEquals("token-b", store.snapshot()?.token)
        assertTrue(store.clearIfMatches("token-b"))
    }

    @Test fun the_resume_and_the_renewal_check_the_session_they_began_on() {
        val src = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/network/SupabaseClient.kt")
        assertTrue(src.contains("if (!sessions.resume(generationBefore, pair.first, pair.second, SystemClock.elapsedRealtime())) return@renewMutex staleSessionFailure()"))
        assertTrue(src.contains("if (current.token != seenToken || accessIssuedAt != seenIssuedAt) return@renewMutex true"))
        assertTrue(src.contains("RefreshRefusedException && sessions.clearIfMatches(current.token)"))
    }
}
