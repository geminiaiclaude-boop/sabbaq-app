package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** «رحلة السائق الجديد» (0071): each step, who stopped before it, and the step that loses the most drivers. */
class OnboardingFunnelTest {
    private fun parse(s: String) = OnboardingFunnel.parse(Json.parseToJsonElement(s) as JsonObject)

    @Test fun the_biggest_stop_is_named_with_its_count() {
        val f = parse("""{"days":30,"signed_up":20,"access":18,"app_on":15,"monitoring":6,"saw_offer":5,"accepted":4,"median_hours_to_accept":12.5}""")
        val steps = OnboardingFunnel.steps(f)
        assertEquals(listOf(20L, 18L, 15L, 6L, 5L, 4L), steps.map { it.reached })
        assertEquals(listOf(0L, 2L, 3L, 9L, 1L, 1L), steps.map { it.stoppedBefore })
        assertEquals(30, steps[3].share)
        assertEquals("never pressed «ابدأ»: the step with nine drivers lost", steps[3], OnboardingFunnel.biggestLoss(f))
        assertEquals(12.5, f.medianHoursToAccept!!, 1e-9)
    }

    @Test fun nobody_new_says_nothing_and_never_divides_by_zero() {
        val f = parse("""{"days":30,"signed_up":0,"access":0,"app_on":0,"monitoring":0,"saw_offer":0,"accepted":0,"median_hours_to_accept":null}""")
        assertNull(OnboardingFunnel.biggestLoss(f))
        assertEquals(0, OnboardingFunnel.steps(f).last().share)
        assertNull(f.medianHoursToAccept)
    }
}
