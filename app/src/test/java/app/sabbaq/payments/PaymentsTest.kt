package app.sabbaq.payments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentsTest {
    @Test fun the_reference_is_cleaned_like_the_server() {
        assertEquals("REF-202611", Payments.cleanReference(" ref-2026 11 "))
        assertNull(Payments.cleanReference("x"))
        assertNull(Payments.cleanReference("رقم123"))
        assertNull(Payments.cleanReference("A".repeat(41)))
    }

    @Test fun only_a_saudi_iban_passes() {
        assertEquals("SA0380000000608010167519", Payments.cleanIban("sa03 8000 0000 6080 1016 7519"))
        assertNull(Payments.cleanIban("DE89370400440532013000"))
        assertNull(Payments.cleanIban("SA038000"))
        assertEquals("SA03 8000 0000 6080 1016 7519", Payments.groupedIban("SA0380000000608010167519"))
    }

    @Test fun money_shows_halalas_only_when_there_are_some() {
        assertEquals("100", Payments.money(10000))
        assertEquals("18.75", Payments.money(1875))
        assertEquals("0.05", Payments.money(5))
    }

    @Test fun the_offer_and_a_pending_request_are_read() {
        val o = Payments.parseOffer("""{"enabled":true,"currency":"SAR","month_minor":10000,
            "plans":[{"months":1,"amount_minor":10000,"full_minor":10000,"discount_pct":0},
                     {"months":3,"amount_minor":27000,"full_minor":30000,"discount_pct":10}],
            "promo_message":null,"iban":"SA0380000000608010167519","account_name":"إدارة سبّاق","whatsapp":"966500000000",
            "requests":[{"id":7,"months":3,"amount_minor":27000,"reference":"REF1","status":"pending","note":null,"created_at":"2026-11-03T10:00:00Z"}]}""")
        assertTrue(o.enabled)
        assertEquals(27000, o.plans[1].amountMinor)
        assertEquals(10, o.plans[1].discountPct)
        assertNull(o.promoMessage)
        assertEquals("REF1", o.pending?.reference)
    }

    @Test fun transfers_off_or_missing_fields_read_as_off() {
        val o = Payments.parseOffer("""{"currency":"SAR","plans":null,"requests":[]}""")
        assertFalse(o.enabled)
        assertTrue(o.plans.isEmpty())
        assertNull(o.pending)
    }

    @Test fun the_admin_list_and_settings_are_read() {
        val rows = Payments.parseAdminRequests("""[{"id":3,"driver_id":"d","name":"سائق","phone":"+966500000000","months":12,
            "amount_minor":96000,"discount_pct":20,"reference":"R-1","status":"pending","created_at":"2026-11-03T10:00:00Z"}]""")
        assertEquals(1, rows.size)
        assertEquals(20, rows[0].discountPct)
        val s = Payments.parseSettings("""{"transfer_enabled":true,"iban":"SA0380000000608010167519","discount_year":20,"pending":2}""")
        assertTrue(s.transferEnabled)
        assertEquals(2, s.pending)
        assertEquals(0, s.discountMonth)
    }
}
