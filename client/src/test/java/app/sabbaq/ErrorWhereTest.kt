package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An engine error on a driver's phone reaches the administration with its file and line (2026-11-17: 13:26 had none). */
class ErrorWhereTest {
    private fun thrower(): Nothing = throw IllegalArgumentException("Path bounds must not be negative")

    @Test fun the_first_own_frame_is_named_with_its_line() {
        val where = runCatching { thrower() }.exceptionOrNull()!!.let(ErrorWhere::of)
        assertTrue(where, where.startsWith("at=errorwheretest.kt:"))
        assertTrue(where, where.contains(",m=thrower,e=illegalargumentexception"))
        assertTrue(where, Regex("^[a-z0-9_.:=,-]{1,96}$").matches(where))
    }

    @Test fun anything_else_is_made_safe_for_telemetry() {
        assertEquals("at=a_b.kt:1", ErrorWhere.clean("at=A b.kt:1"))
        assertEquals(96, ErrorWhere.clean("x".repeat(200)).length)
    }

    @Test fun the_release_keeps_file_names_and_lines() {
        val rules = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/proguard-rules.pro") }.first { it.isFile }.readText()
        assertTrue(rules.contains("-keepattributes SourceFile,LineNumberTable"))
        assertTrue("source names must not be replaced", !rules.contains("-renamesourcefileattribute"))
        assertTrue(rules.contains("-keepnames class app.sabbaq.service.engine.**"))
    }
}
