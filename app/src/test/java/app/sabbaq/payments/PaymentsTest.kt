package app.sabbaq.payments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentsTest {
    private val offerJson = """{"country":"SA","enabled":true,"currency":"SAR","month_minor":10000,
        "plans":[{"months":1,"amount_minor":10000,"full_minor":10000,"discount_pct":0},
                 {"months":3,"amount_minor":27000,"full_minor":27000,"discount_pct":0},
                 {"months":12,"amount_minor":96000,"full_minor":120000,"discount_pct":20}],
        "promo_pct":0,"promo_message":null,"promo_ends_at":null,
        "iban":"SA0380000000608010167519","cliq":null,"account_name":"إدارة سبّاق","whatsapp":"966500000000",
        "requests":[{"id":7,"months":3,"amount_minor":27000,"currency":"SAR","reference":"REF1","status":"pending","note":null,
                     "created_at":"2026-11-03T10:00:00.123+00:00","reviewed_at":null}]}"""

    @Test fun the_reference_is_cleaned_like_the_server() {
        assertEquals("REF-202611", Payments.cleanReference(" ref-2026 11 "))
        assertNull(Payments.cleanReference("x"))
        assertNull(Payments.cleanReference("رقم123"))
        assertNull(Payments.cleanReference("A".repeat(41)))
    }

    @Test fun each_country_has_its_own_iban_rule() {
        assertEquals("SA0380000000608010167519", Payments.cleanIban("SA", "sa03 8000 0000 6080 1016 7519"))
        assertNull(Payments.cleanIban("SA", "DE89370400440532013000"))
        assertEquals("JO94CBJO0010000000000131000302", Payments.cleanIban("JO", "JO94 CBJO 0010 0000 0000 0131 0003 02"))
        assertNull(Payments.cleanIban("JO", "SA0380000000608010167519"))
        assertEquals("SA03 8000 0000 6080 1016 7519", Payments.groupedIban("SA0380000000608010167519"))
        assertEquals("SABBAQ.JO", Payments.cleanCliq(" SABBAQ.JO "))
        assertNull(Payments.cleanCliq("ب"))
    }

    @Test fun money_is_written_and_read_in_hundredths() {
        assertEquals("100", Payments.money(10000))
        assertEquals("18.75", Payments.money(1875))
        assertEquals("0.05", Payments.money(5))
        assertEquals(1875, Payments.parseMoney("18.75"))
        assertEquals(2000, Payments.parseMoney("20"))
        assertEquals(1850, Payments.parseMoney("18.5"))
        assertNull(Payments.parseMoney("18.755"))
        assertNull(Payments.parseMoney("abc"))
    }

    @Test fun the_offer_and_a_pending_request_are_read() {
        val o = Payments.parseOffer(offerJson)
        assertTrue(o.enabled)
        assertEquals("SA", o.country)
        assertEquals(27000, o.plans[1].amountMinor)
        assertNull(o.promoMessage)
        assertNull(o.promoEndsAt)
        assertEquals("REF1", o.pending?.reference)
        assertNull(o.lastDecision)
        assertEquals("966500000000", o.validWhatsapp)
    }

    @Test fun a_custom_length_is_priced_as_the_server_prices_it() {
        val o = Payments.parseOffer(offerJson)
        assertEquals(27000, o.amountFor(3))
        assertEquals(50000, o.amountFor(5))      // 5 x 100, the 3-month tier has no discount
        assertEquals(144000, o.amountFor(18))    // 18 x 100 less the year's 20%
        assertEquals(20, o.discountFor(18))
        assertEquals(180000, o.fullFor(18))
        assertNull(o.amountFor(0))
        assertNull(o.amountFor(25))
    }

    @Test fun a_running_promo_carries_its_end_for_the_countdown() {
        val o = Payments.parseOffer(offerJson.replace("\"promo_pct\":0,\"promo_message\":null,\"promo_ends_at\":null",
            "\"promo_pct\":30,\"promo_message\":\"عرض\",\"promo_ends_at\":\"2026-11-10T21:00:00+03:00\""))
        assertEquals(30, o.promoPct)
        assertEquals("عرض", o.promoMessage)
        assertEquals(java.time.Instant.parse("2026-11-10T18:00:00Z"), o.promoEndsAt)
    }

    @Test fun transfers_off_or_missing_fields_read_as_off() {
        val o = Payments.parseOffer("""{"currency":"SAR","plans":null,"requests":[],"whatsapp":"05"}""")
        assertFalse(o.enabled)
        assertTrue(o.plans.isEmpty())
        assertNull(o.pending)
        assertNull(o.validWhatsapp)
    }

    @Test fun the_admin_list_and_settings_are_read() {
        val rows = Payments.parseAdminRequests("""[{"id":3,"driver_id":"d","name":"سائق","phone":"+966500000000","country":"SA","months":12,
            "amount_minor":96000,"currency":"SAR","discount_pct":20,"reference":"R-1","receipt":"a/b.jpg","status":"pending","created_at":"2026-11-03T10:00:00Z"}]""")
        assertEquals(1, rows.size)
        assertEquals(20, rows[0].discountPct)
        assertEquals("a/b.jpg", rows[0].receipt)
        val s = Payments.parseSettings("""{"countries":{"SA":{"currency":"SAR","enabled":true,"price_month":2000,"price_quarter":null,
            "iban":"SA0380000000608010167519","discount_year":20},"JO":{"currency":"JOD","enabled":false,"price_month":1000,"cliq":"X.JO"}},"pending":2}""")
        assertEquals(2, s.pending)
        assertTrue(s.countries["SA"]!!.enabled)
        assertNull(s.countries["SA"]!!.priceQuarter)
        assertEquals("X.JO", s.countries["JO"]!!.cliq)
        assertNotNull(Payments.instant("2026-11-03T10:00:00.123456+00:00"))
    }

    @Test fun the_admin_form_names_a_mistake_before_the_server_does() {
        val good = mapOf("price_month" to "20", "iban" to "SA0380000000608010167519", "account_name" to "سبّاق", "whatsapp" to "966500000000")
        assertNull(app.sabbaq.ui.admin.validate("SA", good, enabled = true, ar = true))
        assertNotNull(app.sabbaq.ui.admin.validate("SA", good + ("price_month" to ""), enabled = true, ar = true))
        assertNotNull(app.sabbaq.ui.admin.validate("SA", good + ("iban" to "JO94CBJO0010000000000131000302"), enabled = true, ar = true))
        assertNotNull(app.sabbaq.ui.admin.validate("SA", good + ("discount_year" to "95"), enabled = true, ar = true))
        assertNotNull(app.sabbaq.ui.admin.validate("SA", good + ("whatsapp" to "+966"), enabled = true, ar = true))
        assertNotNull(app.sabbaq.ui.admin.validate("SA", good + ("account_name" to ""), enabled = true, ar = true))
        assertNull(app.sabbaq.ui.admin.validate("SA", good + ("account_name" to ""), enabled = false, ar = true))
        assertNull(app.sabbaq.ui.admin.validate("JO", mapOf("price_month" to "10", "cliq" to "SABBAQ.JO", "account_name" to "S"), enabled = true, ar = false))
    }
}
