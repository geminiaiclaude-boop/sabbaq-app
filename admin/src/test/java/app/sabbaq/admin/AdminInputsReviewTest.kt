package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Review admin #34, #35. */
class AdminInputsReviewTest {
    @Test fun a_mobile_without_its_leading_zero_gets_its_country() {
        assertEquals(AdminInputs.Whatsapp.Valid("966512345678"), AdminInputs.whatsapp("512345678"))
        assertEquals(AdminInputs.Whatsapp.Valid("962791234567"), AdminInputs.whatsapp("791234567"))
        assertEquals("ten digits without a country are refused", AdminInputs.Whatsapp.Invalid, AdminInputs.whatsapp("1234567890"))
        assertEquals(AdminInputs.Whatsapp.Valid("966512345678"), AdminInputs.whatsapp("966512345678"))
    }

    @Test fun a_date_told_to_the_driver_is_their_local_date() {
        assertEquals("2026-11-21", ComplaintAssistant.fmtDate(Instant.parse("2026-11-20T22:30:00Z"), ZoneId.of("Asia/Riyadh")))
    }
}
