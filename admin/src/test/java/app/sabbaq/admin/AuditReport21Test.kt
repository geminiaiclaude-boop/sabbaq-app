package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** Audit 21 (the engine, telemetry and statistics in the administration app): what runs without a phone. */
class AuditReport21Test {
    private val json = Json { ignoreUnknownKeys = true }
    private fun diagnose(funnel: String, events: String): AdminDiagnosis =
        AdminDiagnostics.from(json.parseToJsonElement("""{"driver_has_telemetry":true,"funnel":[$funnel],"events":[$events]}""") as JsonObject)
    private fun row(stage: String, count: Int, reason: String? = null) =
        """{"stage":"$stage","count":$count,"reason_code":${reason?.let { "\"$it\"" } ?: "null"}}"""
    private fun ev(stage: String, at: String, reason: String? = null, provider: String = "jeeny", n: Int = 1) =
        """{"stage":"$stage","reason_code":${reason?.let { "\"$it\"" } ?: "null"},"occurred_at":"$at","event_count":$n,"provider":"$provider","target_app_version":"24.2.0"}"""

    // ---- CRIT-01

    @Test fun crit01_the_health_lines_name_the_ride_app_of_the_events() {
        val d = diagnose(row("HEARTBEAT", 1, "target_not_installed"),
            """{"stage":"HEARTBEAT","reason_code":"target_not_installed","occurred_at":"2026-11-27T10:00:00Z","provider":"bolt"}""")
        assertTrue(d.cause, d.cause.contains("بولت") || d.cause.contains("Bolt"))
        assertFalse(d.cause.contains("{app}"))
    }

    // ---- HIGH-02

    @Test fun high02_an_emergency_block_adds_one_block_profile_for_the_version() {
        val d = AdminEngine.emergencyBlock(null, "jeeny", "24.1.0", ar = false)!!
        val body = d.body()
        val p = (body["profiles"] as kotlinx.serialization.json.JsonArray).single().jsonObject
        assertEquals("block", p["mode"]!!.toString().trim('"'))
        assertEquals("block_jeeny_24_1_0", p["id"]!!.toString().trim('"'))
        assertTrue("the phones' own check accepts it", d.check().isSuccess)
        assertNull("a bad version is refused", AdminEngine.emergencyBlock(null, "jeeny", "24.x", ar = false))
        assertNull("an unknown app is refused", AdminEngine.emergencyBlock(null, "uber", "1.0", ar = false))
    }

    @Test fun high02_dropping_the_code_package_leaves_the_rest() {
        val body = json.parseToJsonElement("""{"schema":10,"lists":{"jeeny.accept":{"add":["قبول"]}},
            "code":{"version":3,"api":1,"url":"https://x.invalid/e.js","sha256":"${"a".repeat(64)}","sig":"QUJD","mode":"shadow"}}""").jsonObject
        val kept = EngineDraft.of(body).body()
        assertTrue("code" in kept)
        val dropped = EngineDraft.of(body).copy(dropCode = true).body()
        assertFalse("code" in dropped)
        assertTrue("lists" in dropped)
    }

    // ---- HIGH-03

    @Test fun high03_profile_codes_without_an_index_and_code_codes_have_words() {
        for (c in listOf("profiles:size", "code:sha256", "code:keys", "schema_needs_10", "schema_needs_3")) {
            val label = AdminEngine.errorLabel(c)
            assertFalse(c, label.contains("null"))
            assertFalse(c, label.contains("غير معروف") || label.contains("unknown field"))
        }
        val src = File("src/main/java/app/sabbaq/ui/admin/AdminEngineSection.kt").readText()
        val profiles = src.substringAfter("AdminField(stringResource(R.string.ad_profiles)").substringBefore("\n")
        assertTrue(profiles + src.substringAfter(profiles).substringBefore("\n"), (profiles + src.substringAfter(profiles).take(200)).contains("singleLine = false"))
    }

    // ---- HIGH-04

    @Test fun high04_a_profile_with_an_unknown_key_or_a_bad_package_is_refused() {
        val ok = """{"id":"jeeny","name":"Jeeny","version":5,"packages":["me.com.easytaxista"],"acceptLabels":["قبول"],"currencyTokens":["ر.س"]}"""
        assertTrue(AdminRepository.validateProfile(ok, emptyList()).isSuccess)
        assertTrue(AdminRepository.validateProfile(ok.replace("\"name\"", "\"nmae\""), emptyList()).isFailure)
        assertTrue(AdminRepository.validateProfile(ok.replace("me.com.easytaxista", "me.com.easytaxista "), emptyList()).isFailure)
        assertTrue(AdminRepository.validateProfile(ok.replace("\"version\":5", "\"version\":\"5\""), emptyList()).isFailure)
    }

    // ---- HIGH-05

    @Test fun high05_one_percentage_rounded_and_within_bounds() {
        assertEquals(95, AdminMath.pct(948, 1000))
        assertEquals(100, AdminMath.pct(112, 100))
        assertNull(AdminMath.pct(1, 0))
        assertEquals(AdminMath.Level.WATCH, AdminMath.confirmLevel(70, 10))
        assertEquals(AdminMath.Level.NONE, AdminMath.confirmLevel(10, 4))
    }

    @Test fun high05_a_profile_cut_often_is_never_good_and_the_newest_mode_decides() {
        val s = AdminAppStats(7, StatsPeriod(), StatsPeriod(), emptyList(), emptyList(), 0, 0, 0, 0, 0, 0,
            profiles = listOf(ProfileOutcome("p1", "live", 5, 2), ProfileOutcome("p1", "cut", 300, 2)))
        val m = AppStats.measures(s).first { it.name.contains("p1") }
        assertEquals(AppStats.Health.BAD, m.health)
        val shadowNow = s.copy(profiles = listOf(ProfileOutcome("p2", "live", 50, 2), ProfileOutcome("p2", "agree", 40, 2)), profileNow = mapOf("p2" to "shadow"))
        assertFalse(AppStats.measures(shadowNow).first { it.name.contains("p2") }.value.startsWith("حي") ||
            AppStats.measures(shadowNow).first { it.name.contains("p2") }.value.startsWith("live"))
    }

    @Test fun high05_the_share_counts_each_driver_once() {
        val stats = RideAppStats.parse(json.parseToJsonElement("""{"days":7,"reporting":10,"active":10,"multi":5,"apps":[
            {"provider":"jeeny","installed":10,"seeing_offers":10},{"provider":"bolt","installed":5,"seeing_offers":5}]}""").jsonObject)
        assertTrue(RideAppStats.focus(stats), RideAppStats.focus(stats).contains("100%"))
    }

    // ---- HIGH-06

    @Test fun high06_a_switched_off_critical_job_is_bad_and_no_limit_is_no_data() {
        val h = AdminServerHealth(1, 500L shl 20, emptyList(), 1L shl 30, 3, 0, null, emptyList(),
            listOf(ServerJob("engine_policy_guard", active = false, lastRun = null, lastStatus = null, failed24h = 0, lastError = null)),
            pushWaiting = 4, pushStuck = 0, pushSent24h = 0, telemetryRows = 0, telemetryRows24h = 0, telemetryOldest = null, accounts = 0, sessions = 0)
        val ms = ServerHealth.measures(h)
        assertEquals(AppStats.Health.BAD, ms.first { it.name.contains("المهام") || it.name.contains("jobs") }.health)
        assertEquals(AppStats.Health.NO_DATA, ms.first { it.name.contains("الاتصالات") || it.name.contains("connections") }.health)
        assertTrue(ms.first { it.name.contains("الإشعارات") || it.name.contains("pushes") }.value.contains("4"))
        assertFalse(ServerHealth.mb(1L shl 31).contains('٫'))
    }

    // ---- MED-06

    @Test fun med06_a_young_build_is_divided_by_its_own_days_and_an_empty_maker_has_no_advice() {
        val now = Instant.parse("2026-11-28T12:00:00Z")
        val v = AdminFleet.VersionRow("2.0.5", 10, 10, 0, 0, 0, 0, 0, 0, 70, null, firstSeen = now.minusSeconds(6 * 3600))
        assertEquals(7.0, VersionReportView.killsPerDeviceDay(v, now = now)!!, 0.01)
        assertNull(VersionReportView.makerAdvice(AdminFleet.MakerRow("x", 0, 0, 0)))
    }

    // ---- NAIVE-01

    @Test fun naive01_a_stop_today_shows_though_the_week_accepted() {
        val week = listOf(row("HEARTBEAT", 1, "healthy"), row("PACKAGE_SEEN", 50), row("OFFER_DETECTED", 40), row("DECISION_ACCEPTED", 20),
            row("CLICK_RESULT", 20, "semantic"), row("CONFIRMATION_CONFIRMED", 15), row("CONFIRMATION_TIMEOUT", 5)).joinToString(",")
        val today = (1..4).flatMap { i -> listOf(ev("CLICK_RESULT", "2026-11-27T1$i:00:00Z", "semantic"), ev("CONFIRMATION_TIMEOUT", "2026-11-27T1$i:00:10Z")) } +
            ev("CONFIRMATION_CONFIRMED", "2026-11-24T10:00:00Z")
        val d = diagnose(week, today.joinToString(","))
        assertEquals(AdminAction.REMOTE, d.action)
        assertTrue(d.advice.contains("إصلاح محرك سبّاق: jeeny 24.2.0"))
    }

    // ---- NAIVE-02

    @Test fun naive02_the_schema_comes_from_the_phones_own_check() {
        val body = json.parseToJsonElement("""{"schema":1,"code":{"version":3,"api":1,"url":"https://x.invalid/e.js","sha256":"${"a".repeat(64)}","sig":"QUJD","mode":"shadow"}}""").jsonObject
        assertEquals(10, app.sabbaq.core.engine.EnginePolicy.requiredSchema(body))
        assertEquals(1, app.sabbaq.core.engine.EnginePolicy.requiredSchema(json.parseToJsonElement("""{"schema":1}""").jsonObject))
    }

    // ---- NAIVE-03

    @Test fun naive03_no_offer_is_no_data_and_failures_are_against_sign_ins() {
        val s = AdminAppStats(7, StatsPeriod(), StatsPeriod(), emptyList(), emptyList(), 0, 0, 0, 0, 3, 0, signIns = 100)
        val ms = AppStats.measures(s)
        assertEquals(AppStats.Health.NO_DATA, ms.first { it.name.contains("طلبات رآها") || it.name.contains("Offers seen") }.health)
        assertEquals(AppStats.Health.WATCH, ms.first { it.name.contains("فشل الدخول") || it.name.contains("Failed sign-ins") }.health)
    }

    // ---- DEAD-04 / §8

    @Test fun dead04_one_ago_and_one_app_name() {
        val now = Instant.parse("2026-11-28T12:00:00Z")
        assertEquals(AdminMath.ago(now.minusSeconds(3 * 24 * 3600), now), FleetOverview.ago(now.minusSeconds(3 * 24 * 3600), now))
        assertEquals(AdminMath.ago(now.plusSeconds(30), now), AdminMath.ago(now, now))
        assertEquals(AdminFleet.appName("bolt", app.sabbaq.LocaleManager.isArabic()), RideAppStats.name("bolt"))
    }

    @Test fun s8_1_the_diff_names_each_changed_key() {
        val a = json.parseToJsonElement("""{"schema":5,"timing":{"a":1,"b":2},"tap":{"x":1}}""").jsonObject
        val b = json.parseToJsonElement("""{"schema":6,"timing":{"a":1,"b":3,"c":4},"decision":{"y":1}}""").jsonObject
        assertEquals(listOf("+ decision", "− tap", "~ timing.b", "+ timing.c"), AdminEngine.bodyDiff(a, b).sortedBy { it.drop(2) })
    }

    @Test fun s8_3_the_radar_names_new_weak_and_unread_versions() {
        val now = Instant.parse("2026-11-28T12:00:00Z")
        val alerts = RideAppRadar.alerts(listOf(
            RideVersion("jeeny", "24.3.0", 5, 20, 4, now.minusSeconds(3600)),
            RideVersion("bolt", "1.2", 3, 0, 0, null, offers = 1, readMisses = 20),
            RideVersion("jeeny", "24.2.0", 9, 30, 28, null)), now)
        assertEquals(listOf("24.3.0", "1.2"), alerts.map { it.version })
        assertTrue(alerts.first().fresh)
    }

    @Test fun s8_7_the_runway_is_days_of_growth() {
        val h = AdminServerHealth(400L shl 20, 500L shl 20, emptyList(), 1L shl 30, 1, 60, null,
            listOf(Triple("offer_telemetry_events", 100L shl 20, 1_000_000L)), emptyList(), 0, 0, 0,
            telemetryRows = 1_000_000, telemetryRows24h = 100_000, telemetryOldest = null, accounts = 0, sessions = 0)
        assertEquals(10L, ServerHealth.runwayDays(h))
    }

    @Test fun s8_8_the_snapshot_carries_no_person() {
        val d = diagnose(row("HEARTBEAT", 1, "healthy"), ev("CLICK_RESULT", "2026-11-27T10:00:00Z", "semantic"))
        val md = AdminDiagnostics.snapshot(d)
        assertTrue(md.startsWith("# "))
        assertTrue(md.contains("CLICK_RESULT"))
    }

    @Test fun s8_migration_lists_the_new_functions() {
        val m = File("../supabase/migrations/0146_audit_report21.sql").readText()
        for (fn in listOf("admin_profile_latest", "admin_overview_by_app", "admin_autoheal_health", "admin_stats_builds", "admin_sign_ins",
                "admin_code_engine_stats", "admin_notification_funnel", "admin_set_timing_autotune", "admin_timing_autotune_history")) {
            assertTrue(fn, "function public.$fn(" in m)
        }
        assertNotNull(app.sabbaq.ui.admin.AdminRoles.FUNCTIONS.getValue(app.sabbaq.ui.admin.AdminRoles.SUPPORT).firstOrNull { it == "admin_overview_by_app" })
    }
}
