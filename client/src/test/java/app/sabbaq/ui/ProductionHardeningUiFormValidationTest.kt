package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ProductionHardeningUiFormValidationTest {
    @Test
    fun `activation code is normalized without locale dependent casing`() {
        assertEquals("QAN-AB12", UiFormValidation.normalizeActivationCode(" qan-ab12 "))
        assertEquals("أدخل رمز التفعيل أولًا.", UiFormValidation.activationCodeError(" \n"))
        assertNotNull(UiFormValidation.activationCodeError("QAN-AB12"))
        assertNull(UiFormValidation.activationCodeError("0123-4567-89AB-CDEF"))
        assertNull(UiFormValidation.activationCodeError("0123456789ABCDEF"))
    }


}
