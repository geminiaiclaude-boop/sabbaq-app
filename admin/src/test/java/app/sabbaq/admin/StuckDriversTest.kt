package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Stuck drivers» (0086): every step the server names is said in words with what to tell the driver, in step order. */
class StuckDriversTest {
    @Test fun every_step_has_words_and_advice() {
        val sql = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "supabase/migrations/0086_admin_stuck_drivers.sql") }
            .first { it.isFile }.readText()
        val steps = Regex("then '([a-z0-9_]+)'").findAll(sql).map { it.groupValues[1] }.toSet() + "no_accept"
        assertEquals(StuckDrivers.STEPS.toSet(), steps)
        for (s in StuckDrivers.STEPS) {
            assertTrue(s, StuckDrivers.stepLabel(s) != s)
            assertTrue(s, StuckDrivers.advice(s).isNotBlank())
        }
    }

    // The WhatsApp message and the in-app guidance say the same way on: the message is a greeting and the guidance.
    @Test fun the_whatsapp_message_is_a_greeting_and_the_guidance() {
        for (s in StuckDrivers.STEPS) {
            val message = StuckDrivers.driverMessage(s, "سالم")
            assertTrue(s, message.contains("سالم") && message.endsWith(StuckDrivers.guidance(s)) && message != StuckDrivers.guidance(s))
            assertTrue(s, StuckDrivers.guidance(s) != StuckDrivers.guidance("unknown"))
        }
    }
}
