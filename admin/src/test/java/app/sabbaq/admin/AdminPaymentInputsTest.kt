package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The transfer settings' inputs, moved from the drivers' code with their tests (audit 23 A-11). */
class AdminPaymentInputsTest {
    @Test fun each_country_has_its_own_iban_rule() {
        assertEquals("SA0380000000608010167519", AdminPayments.cleanIban("SA", "sa03 8000 0000 6080 1016 7519"))
        assertNull(AdminPayments.cleanIban("SA", "DE89370400440532013000"))
        // Audit A4-14: one wrong digit fails the check digits.
        assertNull(AdminPayments.cleanIban("SA", "SA0380000000608010167518"))
        assertEquals("JO94CBJO0010000000000131000302", AdminPayments.cleanIban("JO", "JO94 CBJO 0010 0000 0000 0131 0003 02"))
        assertNull(AdminPayments.cleanIban("JO", "SA0380000000608010167519"))
        assertEquals("SABBAQ.JO", AdminPayments.cleanCliq(" SABBAQ.JO "))
        assertNull(AdminPayments.cleanCliq("ب"))
    }

    @Test fun money_is_read_in_hundredths() {
        assertEquals(1875, AdminPayments.parseMoney("18.75"))
        assertEquals(2000, AdminPayments.parseMoney("20"))
        assertEquals(1850, AdminPayments.parseMoney("18.5"))
        assertNull(AdminPayments.parseMoney("18.755"))
        assertNull(AdminPayments.parseMoney("abc"))
    }
}
