package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0210: the agents' page reads the server's shapes, says every refusal in words, and writes amounts and rates right. */
class AdminAgentsTest {
    private val migration = File("../supabase/migrations/0210_marketing_agents.sql").readText() +
        File("../supabase/migrations/0212_agent_applications.sql").readText()

    @Test fun the_page_and_the_detail_are_the_servers() {
        val p = AdminAgents.page("""{"settings":{"enabled":true,"default_pct":20,"every_payment":true,"hold_days":0,"window_days":30,"link_base":"https://x/?a="},
            "agents":[{"id":4,"driver_id":"d1","name":"سالم","phone":"0551","status":"active","pct":null,"effective_pct":20,"link":"https://x/?a=abc23456",
            "status_reason":null,"numbers":{"downloads":3,"installs":2,"registered":1,"paid":1,"money":{"SAR":{"pending":0,"payable":600,"paid":0}}}}]}""")
        assertEquals(20.0, p.settings.defaultPct, 0.0)
        assertEquals(0, p.settings.holdDays)
        val a = p.agents.single()
        assertNull("no own rate: the default", a.pct)
        assertEquals(600L, a.numbers.money.getValue("SAR").payable)
        assertNull(AdminAgents.detail("null"))
        val d = AdminAgents.detail("""{"id":4,"driver_id":"d1","name":"سالم","status":"active","pct":25,"effective_pct":25,"link":"l","numbers":{},"month":{},
            "drivers":[{"driver_id":"d2","n":1,"name":"علي","phone":"0552","channel":"play","attributed_at":"2026-12-01T09:00:00Z","state":"not_paid","paid":false}],
            "commissions":[{"id":9,"source":"transfer","base_minor":3000,"currency":"SAR","pct":20,"amount_minor":600,"status":"payable","created_at":"2026-12-02T00:00:00Z"}],
            "payouts":[{"id":1,"currency":"JOD","amount_minor":2750,"method":"cliq","reference":null,"paid_at":"2026-12-03T00:00:00Z","voided":true}]}""")!!
        assertEquals("not_paid", d.drivers.single().state)
        assertEquals("2026-12-01", d.drivers.single().attributedAt)
        assertEquals(600L, d.commissions.single().amountMinor)
        assertTrue(d.payouts.single().voided)
    }

    @Test fun every_refusal_the_server_answers_has_words() {
        // Every {'ok': false, 'error': …} and every reason of private.agent_attach_check.
        val codes = (Regex("""'error',\s*'([a-z_]+)'""").findAll(migration) + Regex("""then return '([a-z_]+)'""").findAll(migration))
            .map { it.groupValues[1] }.toSet()
        assertTrue("the scan finds them", "already_agent" in codes && "already_attributed" in codes)
        codes.forEach { c ->
            assertNotEquals(c, c, AdminAgents.errorText(c, ar = true))
            assertNotEquals(c, c, AdminAgents.errorText(c, ar = false))
        }
    }

    @Test fun rates_and_amounts() {
        assertEquals(12.5, AdminAgents.parsePct("12.5")!!, 0.0)
        assertEquals(15.0, AdminAgents.parsePct("١٥")!!, 0.0)
        assertNull(AdminAgents.parsePct("101"))
        assertNull(AdminAgents.parsePct("-1"))
        assertEquals("20", AdminAgents.pctText(20.0))
        assertEquals("12.5", AdminAgents.pctText(12.5))
        assertEquals("2.750 JOD", AdminAgents.amount(2750, "JOD"))
        assertEquals("30.00 SAR", AdminAgents.amount(3000, "SAR"))
        assertEquals(2750L, AdminAgents.minor("2.75", "JOD"))
        assertEquals(5050L, AdminAgents.minor("٥٠.٥", "SAR"))
        assertNull(AdminAgents.minor("0", "SAR"))
    }

    @Test fun the_csv_opens_in_a_spreadsheet_and_never_runs_a_formula() {
        val row = AgentRow(1, "d", "=HYPERLINK(\"x\")", "0551", "active", null, 20.0, "l", null,
            AgentNumbersRow(1, 1, 1, 0, mapOf("JOD" to AgentMoneyRow(0, 2750, 0))))
        val csv = AdminAgents.agentsCsv(listOf(row), ar = false)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue("\"'=HYPERLINK" in csv)
        assertTrue("2.750 JOD" in csv)
    }

    @Test fun the_payments_role_reaches_the_agents_but_not_their_settings() {
        val payments = app.sabbaq.ui.admin.AdminRoles.FUNCTIONS.getValue(app.sabbaq.ui.admin.AdminRoles.PAYMENTS)
        assertTrue("admin_agents" in payments && "admin_agent_payout" in payments)
        assertTrue("admin_agent_settings" !in payments)
        assertTrue(app.sabbaq.ui.admin.PaymentsPart.AGENTS in app.sabbaq.ui.admin.AdminRoles.paymentsParts(app.sabbaq.ui.admin.AdminRoles.PAYMENTS))
        assertTrue("support has no payments section", app.sabbaq.ui.admin.AdminSection.PAYMENTS !in app.sabbaq.ui.admin.AdminRoles.sections(app.sabbaq.ui.admin.AdminRoles.SUPPORT))
    }
}
