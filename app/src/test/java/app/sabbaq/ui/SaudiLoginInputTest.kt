package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaudiLoginInputTest {
    @Test
    fun `accepts only common Saudi mobile representations`() {
        listOf(
            "0501234567",
            "501234567",
            "+966501234567",
            "00966501234567",
            "٩٦٦ ٥٠١ ٢٣٤ ٥٦٧"
        ).forEach { value -> assertTrue("expected Saudi number: $value", SaudiLoginInput.isSaudiMobile(value)) }

        listOf("051234567", "+966401234567", "+971501234567", "05012345678", "not-a-phone").forEach { value ->
            assertFalse("must reject: $value", SaudiLoginInput.isSaudiMobile(value))
        }
    }

    /** The phone sign-in without a code (0060) takes Saudi 05… and Jordanian 07[789]… numbers, client and server alike. */
    @Test
    fun `phone sign-in accepts Saudi and Jordanian mobiles in E164`() {
        listOf("0791234567", "+962781234567", "00962771234567", "٠٧٩١٢٣٤٥٦٧", "0501234567").forEach { value ->
            assertTrue("expected a supported mobile: $value", SaudiLoginInput.isSupportedMobile(value))
        }
        listOf("0761234567", "079123456", "+962691234567", "0161234567").forEach { value ->
            assertFalse("must reject: $value", SaudiLoginInput.isSupportedMobile(value))
        }
        assertEquals("+962791234567", app.sabbaq.network.NetworkInputValidator.mobileE164("079 123 4567"))
        assertEquals("+966501234567", app.sabbaq.network.NetworkInputValidator.mobileE164("0501234567"))
        assertEquals(null, app.sabbaq.network.NetworkInputValidator.mobileE164("0761234567"))
    }

    @Test
    fun `normalizes Arabic OTP digits and requires exactly six digits`() {
        assertEquals("123456", SaudiLoginInput.normalizeOtp("١٢٣٤٥٦"))
        assertTrue(SaudiLoginInput.isSixDigitOtp("۱۲۳۴۵۶"))
        assertFalse(SaudiLoginInput.isSixDigitOtp("12345"))
        assertFalse(SaudiLoginInput.isSixDigitOtp("1234567"))
    }
}
