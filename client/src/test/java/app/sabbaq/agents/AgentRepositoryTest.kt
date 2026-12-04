package app.sabbaq.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0210: the portal reads my_agent / my_agent_drivers / my_agent_payouts as the server writes them. */
class AgentRepositoryTest {
    @Test fun no_agent_is_no_portal() {
        assertNull(AgentRepository.parseSummary("null"))
        assertNull(AgentRepository.parseSummary("{}"))
    }

    @Test fun the_summary_is_the_servers() {
        val s = AgentRepository.parseSummary("""{"status":"active","link":"https://x/?a=abc23456","pct":20,"hold_days":0,
            "all":{"downloads":9,"installs":7,"registered":5,"paid":2,"money":{"SAR":{"pending":0,"payable":3000,"paid":1000},"JOD":{"pending":500,"payable":0,"paid":0}}},
            "month":{"downloads":1,"installs":1,"registered":1,"paid":0,"money":{}},"today":{}}""")!!
        assertEquals("active", s.status)
        assertEquals(20.0, s.pct, 0.0)
        assertEquals(5, s.all.registered)
        assertEquals(3000L, s.all.money.getValue("SAR").payable)
        assertEquals(500L, s.all.money.getValue("JOD").pending)
        assertEquals(0, s.today.downloads)
        assertNull("a suspended agent has no link", AgentRepository.parseSummary("""{"status":"suspended","link":null,"pct":20}""")!!.link)
    }

    @Test fun drivers_and_payouts() {
        val d = AgentRepository.parseDrivers("""[{"n":3,"name":"أحمد م.","phone":"05•••••12","month":"2026-12","paid":true,"commission":{"SAR":600}},
            {"n":2,"name":null,"phone":null,"month":"2026-11","paid":false,"commission":{}}]""")
        assertEquals(2, d.size)
        assertTrue(d[0].paid); assertEquals(600L, d[0].commission["SAR"])
        assertFalse(d[1].paid); assertNull(d[1].name)
        val p = AgentRepository.parsePayouts("""[{"currency":"SAR","amount_minor":5000,"method":"تحويل","paid_at":"2026-12-03T10:00:00Z","voided":false}]""")
        assertEquals("2026-12-03", p.single().paidAt)
    }

    @Test fun the_dinar_keeps_three_decimals() {
        val before = app.sabbaq.LocaleManager.testLanguage
        try {
            app.sabbaq.LocaleManager.testLanguage = app.sabbaq.LocaleManager.Language.ENGLISH
            assertEquals("2.750 JOD", AgentRepository.amount(2750, "JOD"))
            assertEquals("30.00 SAR", AgentRepository.amount(3000, "SAR"))
            app.sabbaq.LocaleManager.testLanguage = app.sabbaq.LocaleManager.Language.ARABIC
            assertEquals("2.750 د.أ", AgentRepository.amount(2750, "JOD"))
        } finally { app.sabbaq.LocaleManager.testLanguage = before }
    }
}
