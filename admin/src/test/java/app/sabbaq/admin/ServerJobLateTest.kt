package app.sabbaq.admin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Review admin #31: the card called a job late only after 26 hours, while the server alerts within the hour. */
class ServerJobLateTest {
    private val now = Instant.parse("2026-11-20T12:00:00Z")
    private fun job(schedule: String, ago: Duration?, status: String? = "succeeded") =
        ServerJob("engine_policy_guard", true, ago?.let { now.minus(it) }, status, 0, null, schedule)

    @Test fun a_ten_minute_guard_two_hours_quiet_is_late() {
        assertTrue(ServerHealth.late(job("*/10 * * * *", Duration.ofHours(2)), now))
        assertFalse(ServerHealth.late(job("*/10 * * * *", Duration.ofMinutes(12)), now))
    }

    @Test fun the_rule_follows_the_schedule_like_the_servers_watch() {
        assertFalse("a daily job a day old is fine", ServerHealth.late(job("20 3 * * *", Duration.ofHours(25)), now))
        assertTrue(ServerHealth.late(job("20 3 * * *", Duration.ofDays(3)), now))
        assertTrue("a frequent job that never ran", ServerHealth.late(job("* * * * *", null, null), now))
        assertFalse("running for minutes is not stuck", ServerHealth.late(job("*/10 * * * *", Duration.ofMinutes(5), "running"), now))
        assertTrue("running for two hours is stuck", ServerHealth.late(job("0 */6 * * *", Duration.ofHours(2), "running"), now))
    }
}
