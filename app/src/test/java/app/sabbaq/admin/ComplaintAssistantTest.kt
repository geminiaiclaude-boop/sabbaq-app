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
    ) = AdminDriverDetail(
        row = AdminDriverRow("d1", "سائق", "966500000000", status, plan, null, now.plusSeconds(86_400L * 20), live, issue,
            now, "2.0.4", 1, true, now.minusSeconds(86_400L * 30)),
        email = null, note = null, deviceId = "x", deviceBoundAt = null, referralCode = null, maxActiveZones = null, codes = emptyList(),
        heartbeatAt = now.minusSeconds(120), licenceCheckAt = now, flags = flags, device = emptyMap(), conditions = conditions,
        androidApi = 34, rideAppVersion = "24.1.0",
        dayOffers = dayOffers, dayMatched = dayMatched, dayRejected = dayRejected, dayTaps = 3, dayConfirmed = 3,
        weekOffers = 80, weekConfirmed = weekConfirmed, weekRejected = 50, weekMatched = 20, weekTaps = weekTaps,
        rejectReasons = reasonsDay, rejectReasonsDay = reasonsDay,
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

    @Test fun reject_on_unknown_destination_explains_few_accepts_and_no_condition_explains_unwanted_ones() {
        val strict = driver(conditions = mapOf("pr" to "1", "nd" to "1", "iu" to "1"))
        assertTrue(ComplaintAssistant.answer(Complaint.NOT_ACCEPTING, strict, now).findings.any { it.level == Level.PROBLEM && "الوجهة" in it.text })
        val open = driver(conditions = mapOf("nd" to "1"))
        assertTrue(ComplaintAssistant.answer(Complaint.WRONG_ACCEPTS, open, now).findings.any { it.level == Level.PROBLEM && "لا شرط" in it.text })
        assertFalse(ComplaintAssistant.answer(Complaint.WRONG_ACCEPTS, strict, now).findings.any { "لا شرط" in it.text })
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
