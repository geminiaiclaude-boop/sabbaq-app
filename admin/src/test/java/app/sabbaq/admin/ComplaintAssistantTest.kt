package app.sabbaq.admin

import app.sabbaq.admin.ComplaintAssistant.Complaint
import app.sabbaq.admin.ComplaintAssistant.Level
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The administration answers a driver's complaint from the phone's own data (owner, 2026-11-08). */
class ComplaintAssistantTest {
    private val now = Instant.parse("2026-11-08T12:00:00Z")

    private fun driver(
        plan: PlanState = PlanState.SUBSCRIBED, live: LiveState = LiveState.MONITORING, issue: String? = null,
        flags: Map<String, Boolean> = mapOf("a11y" to true, "svc" to true, "lic" to true, "bat" to true, "ntf" to true),
        conditions: Map<String, String> = mapOf("pr" to "1", "nd" to "1"),
        dayOffers: Long = 12, dayMatched: Long = 3, dayRejected: Long = 9, weekTaps: Long = 10, weekConfirmed: Long = 9,
        reasonsDay: List<AdminReason> = emptyList(), status: String = "active",
        reasonsWeek: List<AdminReason> = reasonsDay, device: Map<String, String> = emptyMap(),
    ) = AdminDriverDetail(
        row = AdminDriverRow("d1", "سائق", "966500000000", status, plan, null, now.plusSeconds(86_400L * 20), live, issue,
            now, "2.0.4", 1, true, now.minusSeconds(86_400L * 30)),
        email = null, note = null, deviceId = "x", deviceBoundAt = null, referralCode = null, maxActiveZones = null, codes = emptyList(),
        heartbeatAt = now.minusSeconds(120), licenceCheckAt = now, flags = flags, device = device, conditions = conditions,
        androidApi = 34, rideAppVersion = "24.1.0",
        dayOffers = dayOffers, dayMatched = dayMatched, dayRejected = dayRejected, dayTaps = 3, dayConfirmed = 3,
        weekOffers = 80, weekConfirmed = weekConfirmed, weekRejected = 50, weekMatched = 20, weekTaps = weekTaps,
        rejectReasons = reasonsWeek, rejectReasonsDay = reasonsDay,
        referredById = null, referredByName = null, invited = 0, rewarded = 0,
        supportStatus = null, supportUnread = 0, supportLastAt = null, supportMessages = 0, notifications30d = 4,
    )

    @Test fun a_healthy_driver_has_nothing_to_fix() {
        assertTrue(ComplaintAssistant.scan(driver(), now).none { it.level == Level.PROBLEM })
        val answer = ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, driver(), now)
        assertTrue(answer.summary, "لم أجد" in answer.summary)
    }

    @Test fun accessibility_off_is_the_cause_of_not_accepting_with_the_steps() {
        val d = driver(flags = mapOf("a11y" to false, "lic" to true))
        val answer = ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, d, now)
        val problem = answer.findings.first()
        assertEquals(Level.PROBLEM, problem.level)
        assertTrue(problem.text, "إمكانية الوصول" in problem.text)
        assertTrue(problem.tell!!, "سبّاق" in problem.tell!!)
    }

    @Test fun an_expired_plan_and_a_restricted_battery_are_found_without_a_complaint() {
        val scan = ComplaintAssistant.scan(driver(plan = PlanState.EXPIRED, flags = mapOf("bat" to false)), now)
        assertTrue(scan.any { "انتهى اشتراكه" in it.text })
        assertTrue(scan.any { "البطارية" in it.text })
        assertTrue(scan.all { it.level != Level.OK })
    }

    // Owner, 2026-11-22: «يفترض مشاكل». A setting is a problem only when the offers it rejected show, with their count.
    @Test fun a_destination_switch_is_a_problem_only_when_it_rejected_offers() {
        val strict = driver(conditions = mapOf("pr" to "1", "nd" to "1", "iu" to "1"))
        val quiet = ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, strict, now).findings.first { it.key == "unknown_dest" }
        assertEquals("on, but nothing rejected by it: a risk", Level.RISK, quiet.level)
        val biting = driver(conditions = mapOf("pr" to "1", "nd" to "1", "iu" to "1"),
            reasonsWeek = listOf(AdminReason("include_no_dest_safe_reject", 40)), reasonsDay = listOf(AdminReason("include_no_dest_safe_reject", 6)))
        val shown = ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, biting, now).findings.first { it.key == "unknown_dest" }
        assertEquals(Level.PROBLEM, shown.level)
        assertTrue(shown.text, "40" in shown.text && "6" in shown.text)
        val noDest = driver(conditions = mapOf("pr" to "1", "nd" to "0"))
        assertEquals(Level.RISK, ComplaintAssistant.scan(noDest, now).first { it.key == "no_dest" }.level)
        val noDestBiting = driver(conditions = mapOf("pr" to "1", "nd" to "0"), reasonsWeek = listOf(AdminReason("no_dest_sniping_disabled", 12)))
        assertEquals(Level.PROBLEM, ComplaintAssistant.scan(noDestBiting, now).first { it.key == "no_dest" }.level)
    }

    @Test fun no_condition_answers_unwanted_accepts_and_is_not_a_problem_by_itself() {
        val open = driver(conditions = mapOf("nd" to "1"))
        assertTrue(ComplaintAssistant.answer(Complaint.WRONG_ACCEPTS, open, now).findings.any { "لا شرط" in it.text })
        assertFalse(ComplaintAssistant.scan(open, now).any { "لا شرط" in it.text })
        assertFalse(ComplaintAssistant.answer(Complaint.WRONG_ACCEPTS, driver(conditions = mapOf("pr" to "1", "nd" to "1")), now).findings.any { "لا شرط" in it.text })
    }

    @Test fun what_the_driver_faces_now_holds_no_general_how_to_line() {
        val scan = ComplaintAssistant.scan(driver(), now)
        assertFalse(scan.toString(), scan.any { "الظهور فوق التطبيقات" in it.text || "تثبيت تطبيقات غير معروفة" in it.text })
        assertTrue(scan.all { it.level == Level.PROBLEM || it.level == Level.RISK })
    }

    @Test fun one_cause_shows_once_and_a_restriction_is_a_risk() {
        val d = driver(issue = "hibernation_on", device = mapOf("hib" to "1", "bat" to "1"))
        val scan = ComplaintAssistant.scan(d, now)
        assertEquals(scan.toString(), 1, scan.count { "إيقاف نشاط التطبيق" in it.text })
        assertEquals(Level.RISK, scan.first { it.key == "hib" }.level)
    }

    @Test fun monitoring_off_is_a_state_and_the_cause_only_of_the_complaint_it_explains() {
        val off = driver(live = LiveState.ONLINE)
        assertFalse(ComplaintAssistant.scan(off, now).any { it.key == "live" })
        assertEquals(Level.PROBLEM, ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, off, now).findings.first { it.key == "live" }.level)
    }

    @Test fun an_offline_phones_flags_are_said_with_their_age() {
        val d = driver(live = LiveState.OFFLINE, flags = mapOf("a11y" to false))
            .copy(heartbeatAt = now.minusSeconds(3 * 3600))
        val a11y = ComplaintAssistant.scan(d, now).first { it.key == "a11y" }
        assertTrue(a11y.text, "عند آخر اتصال" in a11y.text)
    }

    @Test fun taps_that_are_not_confirmed_and_a_day_of_rejections_are_named() {
        val d = driver(weekTaps = 10, weekConfirmed = 2, dayMatched = 0, dayRejected = 9, reasonsDay = listOf(AdminReason("failed_price", 9)))
        val findings = ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, d, now).findings
        assertTrue(findings.any { it.level == Level.PROBLEM && "تأكد 2" in it.text })
        assertTrue(findings.any { it.level == Level.PROBLEM && "الأجرة خارج نطاقه" in it.text })
    }

    @Test fun every_complaint_has_a_label_and_an_answer() {
        Complaint.entries.forEach { c ->
            assertTrue(ComplaintAssistant.label(c).isNotBlank())
            assertTrue(ComplaintAssistant.answer(c, driver(live = LiveState.OFFLINE), now).summary.isNotBlank())
        }
    }

    @Test fun the_diagnosis_names_reasons_in_words_and_keeps_unknown_codes() {
        assertTrue("أوقفها السائق" in AdminDiagnostics.reasonLabel("PAUSED", "monitoring_off:driver_stop"))
        assertEquals("الأجرة خارج نطاقه", AdminDiagnostics.reasonLabel("REJECTED", "failed_price.p-lo-25-cur"))
        assertEquals("الاشتراك منتهٍ", AdminDiagnostics.reasonLabel("GATE_BLOCKED", "subscription_expired"))
        assertEquals("brand_new_code", AdminDiagnostics.reasonLabel("GATE_BLOCKED", "brand_new_code"))
    }

    @Test fun the_rejection_analysis_reads_as_sentences() {
        val text = RejectionExplain.of(listOf(AdminReason("failed_price.p-lo-10-cur", 30), AdminReason("failed_price.p-lo-50-cur", 10)))
        assertTrue(text.title, "شروط السائق ضيقة" in text.title)
        assertTrue(text.lines.toString(), text.lines.any { "30" in it || "40" in it })
        assertFalse(text.lines.toString(), text.lines.any { "p-lo" in it })
        assertTrue(RejectionExplain.of(listOf(AdminReason("failed_price.p-lo-99-bare", 20), AdminReason("failed_price.p-lo-50-cur", 20)))
            .title.contains("قراءة"))
    }
}
