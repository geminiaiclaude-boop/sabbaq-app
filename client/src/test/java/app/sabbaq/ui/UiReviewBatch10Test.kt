package app.sabbaq.ui

import app.sabbaq.LocaleManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The drivers' UI items of the batch-10 review (U1–U20); the administration's are in the admin app's tests. */
class UiReviewBatch10Test {
    @After fun language() { LocaleManager.testLanguage = null }
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$path")

    /** U4: a reset code typed in Arabic-Indic digits is the same code. */
    @Test fun u4_reset_code_digits() {
        assertEquals("123456", SaudiLoginInput.resetCode("١٢٣٤٥٦٧"))
        assertEquals("123456", SaudiLoginInput.resetCode("12 34-56"))
    }

    /** U10: an Arabic server reason is not shown on an English screen. */
    @Test fun u10_deletion_error_language() {
        val gone = app.sabbaq.network.SupabaseWire.ClientRequestException("أي نص", failure = app.sabbaq.network.ClientFailure.ACCOUNT_GONE)
        assertEquals("This account no longer exists.", DeletionErrorText.shown(gone, ar = false))
        assertEquals("لم يعد هذا الحساب موجودًا.", DeletionErrorText.shown(gone, ar = true))
        assertEquals("Could not delete the account now. Try again shortly.", DeletionErrorText.shown(IllegalStateException("خطأ غير معروف"), ar = false))
        assertEquals("Could not delete the account now. Try again shortly.", DeletionErrorText.shown(null, ar = false))
    }

    /** U11: «1,500» is fifteen hundred, as the stepper reads it. */
    @Test fun u11_thousands_separator() {
        val c = FilterDraft(priceEnabled = true, maxPrice = "1,500").validate().config!!
        assertEquals(1500.0, c.maxPrice, 0.0)
        assertEquals(3.5, FilterDraft(priceEnabled = true, maxPrice = "3,5").validate().config!!.maxPrice, 0.0)
    }

    /** U12: counted nouns in both languages. */
    @Test fun u12_counts() {
        LocaleManager.testLanguage = LocaleManager.Language.ARABIC
        assertEquals("باقي يومان", ArabicCount.daysLeft(2))
        assertEquals("سائق واحد", ArabicCount.drivers(1))
        assertEquals("5 سائقين", ArabicCount.drivers(5))
        assertEquals("20 سائقًا", ArabicCount.drivers(20))
        LocaleManager.testLanguage = LocaleManager.Language.ENGLISH
        assertEquals("1 day left", ArabicCount.daysLeft(1))
        assertEquals("1 driver", ArabicCount.drivers(1))
        assertEquals("3 months", ArabicCount.months(3))
    }

    /** U15: the activation code alphabet has no O, I or L; Arabic-Indic digits are digits. */
    @Test fun u15_activation_code() {
        assertEquals("AB0D-1234-5678-9K1M", UiFormValidation.normalizeActivationCode(" abod-i234-٥٦٧٨-9klm "))
        assertNull(UiFormValidation.activationCodeError(UiFormValidation.normalizeActivationCode("abod-i234-٥٦٧٨-9klm")))
    }

    /** U16: a new reply moves the list only when the driver was at the bottom. */
    @Test fun u16_support_scroll() {
        assertFalse(SupportScroll.follow(lastVisible = 3, rowsBefore = 20, newestIsMine = false))
        assertTrue(SupportScroll.follow(lastVisible = 19, rowsBefore = 20, newestIsMine = false))
        assertTrue(SupportScroll.follow(lastVisible = 3, rowsBefore = 20, newestIsMine = true))
    }

    /** U17: the phone field names the Jordanian format too. */
    @Test fun u17_phone_formats() {
        for (dir in listOf("values", "values-ar")) {
            val xml = File("src/main/res/$dir/strings.xml").readText()
            assertTrue(dir, Regex("""name="login_phone_placeholder">[^<]*07XXXXXXXX""").containsMatchIn(xml))
        }
        assertFalse("placeholder = { Text(\"05XXXXXXXX\") }" in src("ui/LoginScreen.kt"))
    }
}
