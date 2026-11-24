package app.sabbaq.admin

import app.sabbaq.admin.AppStats.Health
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The statistics layer reads the server's numbers and judges each measure (0056). */
class AppStatsTest {
    private fun stats(json: String) = AppStats.parse(Json.parseToJsonElement(json) as JsonObject)

    private val healthy = """{"days":7,
        "current":{"devices":10,"monitoring":8,"offers":200,"matched":60,"rejected":140,"taps":50,"confirmed":45,"unconfirmed":5,
                   "read_misses":4,"crashes":0,"kills":20,"freezes":0,"tap_p50":110,"tap_p90":300},
        "previous":{"devices":9,"offers":150,"taps":40,"confirmed":30,"tap_p50":140},
        "daily":[{"day":"2026-11-07","devices":9,"offers":90},{"day":"2026-11-08","devices":10,"offers":110}],
        "versions":[{"app_version":"2.0.5","devices":7}],
        "members":{"new":5,"new_before":3,"subscribed":6,"trial":4},"login_failures":{"current":0,"previous":2}}"""

    @Test fun the_servers_numbers_are_read() {
        val s = stats(healthy)
        assertEquals(200, s.current.offers); assertEquals(110L, s.current.tapP50); assertEquals(150, s.previous.offers)
        assertEquals(2, s.daily.size); assertEquals("2.0.5" to 7L, s.versions.first()); assertEquals(5, s.newMembers)
    }

    @Test fun a_healthy_fleet_reads_as_healthy() {
        val m = AppStats.measures(stats(healthy))
        assertTrue(m.none { it.health == Health.BAD })
        assertTrue(AppStats.headline(m), "جيد" in AppStats.headline(m) || "يعمل جيدًا" in AppStats.headline(m))
    }

    @Test fun slow_taps_few_confirmed_and_crashes_need_action_and_say_where() {
        val bad = stats("""{"days":7,"current":{"devices":10,"offers":100,"read_misses":40,"taps":50,"confirmed":10,"crashes":30,"kills":400,"tap_p50":500},
            "previous":{},"daily":[],"versions":[],"members":{},"login_failures":{"current":9}}""")
        val m = AppStats.measures(bad).associateBy { it.name }
        assertEquals(Health.BAD, m.getValue("سرعة النقر (الوسيط)").health)
        assertEquals(Health.BAD, m.getValue("نسبة القبول المؤكد").health)
        assertEquals(Health.BAD, m.getValue("نسبة قراءة الطلبات").health)
        assertEquals(Health.BAD, m.getValue("الأعطال").health)
        assertEquals(Health.BAD, m.getValue("إيقاف أندرويد لسبّاق").health)
        assertEquals(AppStats.Manage.ENGINE, m.getValue("نسبة القبول المؤكد").manage)
        assertEquals(AppStats.Manage.LOGIN, m.getValue("فشل الدخول").manage)
        assertTrue(AppStats.headline(AppStats.measures(bad)).startsWith("يحتاج تدخلًا"))
    }

    @Test fun a_ride_app_version_that_breaks_accepting_needs_action_at_once() {
        val s = stats("""{"days":7,"current":{"devices":3},"previous":{},"daily":[],"versions":[],"members":{},"login_failures":{},
            "ride_versions":[{"provider":"jeeny","target_app_version":"24.1.0","drivers":1,"taps":29,"confirmed":0},
                             {"provider":"jeeny","target_app_version":"24.0.0","drivers":4,"taps":29,"confirmed":24}],
            "profiles":[{"id":"jeeny_24_1_offer","outcome":"agree","n":9,"drivers":1},{"id":"jeeny_24_1_offer","outcome":"differ","n":1,"drivers":1}]}""")
        val m = AppStats.measures(s).associateBy { it.name }
        assertEquals(Health.BAD, m.getValue("جيني 24.1.0").health)
        assertEquals(AppStats.Manage.ENGINE, m.getValue("جيني 24.1.0").manage)
        assertEquals(Health.GOOD, m.getValue("جيني 24.0.0").health)
        assertEquals(Health.GOOD, m.getValue("ملف الشاشة jeeny_24_1_offer").health)
        assertTrue(AppStats.headline(AppStats.measures(s)), "جيني 24.1.0" in AppStats.headline(AppStats.measures(s)))
    }

    @Test fun the_example_profile_and_tap_rules_pass_the_phones_check() {
        val draft = EngineDraft(tapShare = "0.25", tapMethods = "semantic, gesture", profiles = AdminEngine.PROFILE_EXAMPLE)
        val policy = draft.check().getOrThrow()
        assertEquals(5, (draft.body()["schema"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
        assertEquals(listOf("semantic", "gesture"), policy.tap.methods)
        assertEquals("jeeny_24_1_offer", policy.profiles.single().id)
        val back = EngineDraft.of(draft.body())
        assertEquals("0.25", back.tapShare)
        assertTrue(back.profiles.contains("jeeny_24_1_offer"))
        val zoned = EngineDraft(zones = mapOf("region_deg" to "0.5", "geocode_order" to "phone, server"))
        val zonedPolicy = zoned.check()
        assertTrue(zonedPolicy.exceptionOrNull()?.message ?: "", zonedPolicy.isSuccess)
        assertEquals(listOf("phone", "server"), zonedPolicy.getOrThrow().zones.geocodeOrder)
        assertEquals("phone, server", EngineDraft.of(zoned.body()).zones["geocode_order"])
        assertTrue((EngineDraft(zones = mapOf("region_deg" to "9")).check().exceptionOrNull() as app.sabbaq.core.engine.EnginePolicy.Invalid).errors.contains("zones:region_deg"))
        val broken = EngineDraft(profiles = "[{not json")
        assertTrue((broken.check().exceptionOrNull() as app.sabbaq.core.engine.EnginePolicy.Invalid).errors.contains("profiles"))
    }

    @Test fun only_versions_still_waiting_offer_a_request_for_claude_code() {
        val t0 = java.time.Instant.parse("2026-11-09T10:00:00Z")
        val steps = listOf(
            AutohealStep(t0, "jeeny", "24.1.0", "waiting", null, "taps 29 confirmed 0"),
            AutohealStep(t0, "bolt", "6.1", "waiting", null, null),
            AutohealStep(t0.plusSeconds(600), "bolt", "6.1", "shadow", 12, "claude-code"),
        )
        val waiting = EngineRepairRequest.waiting(steps)
        assertEquals(listOf("jeeny" to "24.1.0"), waiting.map { it.provider to it.version })
        val text = EngineRepairRequest.text(waiting.single())
        assertTrue(text, "jeeny 24.1.0" in text && ".claude/skills/engine-repair/SKILL.md" in text)
        assertTrue(waiting.single().label, "Claude Code" in waiting.single().label)
    }

    /** 0101: the notification watch's request stands beside a screen request of the same version, never over it. */
    @Test fun a_notification_request_never_hides_a_screen_request() {
        val t0 = java.time.Instant.parse("2026-11-19T10:00:00Z")
        val steps = listOf(
            AutohealStep(t0, "jeeny", "24.8.0", "waiting", null, "taps 12 confirmed 0"),
            AutohealStep(t0.plusSeconds(900), "jeeny", "24.8.0", "notif_waiting", null, "notif_read offers 2 misses 18 sent 0 confirmed 0"),
        )
        val waiting = EngineRepairRequest.waiting(steps)
        assertEquals(setOf("waiting", "notif_waiting"), waiting.map { it.stage }.toSet())
        val notif = EngineRepairRequest.text(waiting.single { it.stage == "notif_waiting" })
        assertTrue(notif, "(إشعار)" in notif && "jeeny 24.8.0" in notif)
        assertTrue("the screen request keeps its own text", "(إشعار)" !in EngineRepairRequest.text(waiting.single { it.stage == "waiting" }))
    }

    @Test fun no_data_is_not_called_good() {
        val empty = stats("""{"days":1,"current":{},"previous":{},"daily":[],"versions":[],"members":{},"login_failures":{}}""")
        val m = AppStats.measures(empty).associateBy { it.name }
        assertEquals(Health.NO_DATA, m.getValue("سرعة النقر (الوسيط)").health)
        assertEquals(Health.NO_DATA, m.getValue("نسبة القبول المؤكد").health)
    }
}
