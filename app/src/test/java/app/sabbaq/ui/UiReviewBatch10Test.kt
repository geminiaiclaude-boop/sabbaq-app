package app.sabbaq.ui

import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminFleet
import app.sabbaq.admin.AdminProfile
import app.sabbaq.admin.AdminZones
import app.sabbaq.payments.Payments
import app.sabbaq.ui.admin.AdminProfileEdit
import app.sabbaq.ui.admin.AdminZoneDrafts
import app.sabbaq.ui.admin.DriverAccessButtons
import app.sabbaq.ui.admin.DriverPageLoad
import app.sabbaq.ui.admin.PaymentDrafts
import app.sabbaq.ui.admin.PolicyPart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The UI items of the batch-10 review (U1–U20); each test fails on the code before its fix. */
class UiReviewBatch10Test {
    @After fun language() { LocaleManager.testLanguage = null }
    private fun src(path: String) = File("src/main/java/app/sabbaq/$path").readText()

    /** U1: a new minimum says how many drivers it stops, from the version names the fleet runs. */
    @Test fun u1_release_impact() {
        // The build the forced update stopped (min_version_code 3609444, migration 0076) is below it.
        assertEquals(3_599_478L, AdminFleet.codeOfName("2.0.3-20261104.1518"))
        assertNull(AdminFleet.codeOfName("2.0.1"))
        val adoption = listOf(AdminFleet.Adoption("2.0.3-20261104.1518", 12), AdminFleet.Adoption("2.0.3-20261111.1324", 30),
            AdminFleet.Adoption("2.0.1", 2))
        val impact = AdminFleet.releaseImpact(adoption, AdminFleet.codeOfName("2.0.3-20261111.1324"))
        assertEquals(12L, impact.blocked)
        assertEquals(2L, impact.unknown)
        assertEquals(AdminFleet.ReleaseImpact(0, 0), AdminFleet.releaseImpact(adoption, null))
        val card = src("ui/admin/AdminFleetCards.kt")
        assertTrue("prefilled from the published release", "name = r.latestName; url = r.apkUrl" in card)
        assertTrue("confirmed with the impact", "AdminAsk.Kind.RELEASE" in card)
    }

    /** U2: the server's refusal of a review is said in words. */
    @Test fun u2_review_errors_in_words() {
        assertEquals("Another administrator already approved this request.", Payments.reviewErrorText("already_approved", ar = false))
        assertFalse(Payments.reviewErrorText("already_rejected", ar = true).contains("already"))
        assertFalse(Payments.reviewErrorText("weird_code", ar = false).contains("weird_code"))
        assertTrue("approve and reject wait for a yes", "reviewing = r to true" in src("ui/admin/AdminPaymentsCard.kt"))
    }

    /** U3: every fleet-wide action waits for a confirmation. */
    @Test fun u3_fleet_wide_actions_are_confirmed() {
        val fleet = src("ui/admin/AdminFleetCards.kt")
        for (k in listOf("LEXICON", "ACCEPT_ID_ON", "ACCEPT_ID_OFF", "PROPOSAL")) assertTrue(k, "AdminAsk.Kind.$k" in fleet)
        assertTrue("AdminAsk.Kind.PROFILE_PUBLISH" in src("ui/admin/AdminProfilesSection.kt"))
        assertTrue("AdminAsk.Kind.ZONES_SAVE" in src("ui/admin/AdminZonesCard.kt"))
        assertTrue("AdminAsk.Kind.PLACES_ON" in src("ui/admin/AdminGeocodeCard.kt"))
    }

    /** U4: a reset code typed in Arabic-Indic digits is the same code. */
    @Test fun u4_reset_code_digits() {
        assertEquals("123456", SaudiLoginInput.resetCode("١٢٣٤٥٦٧"))
        assertEquals("123456", SaudiLoginInput.resetCode("12 34-56"))
    }

    /** U5: saving the limits or switching country keeps the zone list being edited. */
    @Test fun u5_zone_edits_survive() {
        val policy = AdminZones.Policy(1, 5, 20.0, mapOf("SA" to AdminZones.Country(true, "[]")))
        assertFalse(AdminZoneDrafts.changed(policy, "SA", true, ZoneJson.write(ZoneJson.parse("[]"))))
        assertTrue(AdminZoneDrafts.changed(policy, "SA", false, ZoneJson.write(ZoneJson.parse("[]"))))
        assertTrue("limits only", "saveLimits(m, km).fold({ showLimits(it)" in src("ui/admin/AdminZonesCard.kt"))
    }

    /** U6: the drivers table keeps its search, filter and page while a driver is open. */
    @Test fun u6_table_state_lives_above_the_table() {
        val s = src("ui/admin/AdminDriversSection.kt")
        assertTrue("rememberSaveable(saver = DriversTableState.Saver)" in s)
        assertFalse("var query by rememberSaveable" in s)
    }

    /** U7: switching profile or refreshing asks before dropping typed JSON. */
    @Test fun u7_profile_edits_are_noticed() {
        val saved = AdminProfile("jeeny", 4, true, null, "{\"v\":1}")
        assertFalse(AdminProfileEdit.dirty("{\"v\":1}", true, saved))
        assertTrue(AdminProfileEdit.dirty("{\"v\":2}", true, saved))
        assertTrue(AdminProfileEdit.dirty("{\"v\":1}", false, saved))
        assertTrue(AdminProfileEdit.dirty("{}", true, null))
    }

    /** U8: a first load that failed shows the failure and «try again». */
    @Test fun u8_failed_driver_page() {
        assertTrue(DriverPageLoad.failed(loaded = false, loading = false, failed = true))
        assertFalse(DriverPageLoad.failed(loaded = false, loading = true, failed = true))
        assertTrue("admin-driver-retry" in src("ui/admin/AdminDriversSection.kt"))
    }

    /** U10: an Arabic server reason is not shown on an English screen. */
    @Test fun u10_deletion_error_language() {
        assertEquals("This account no longer exists.", DeletionErrorText.shown("لم يعد هذا الحساب موجودًا.", ar = false))
        assertEquals("Could not delete the account now. Try again shortly.", DeletionErrorText.shown("خطأ غير معروف", ar = false))
        assertEquals("لم يعد هذا الحساب موجودًا.", DeletionErrorText.shown("لم يعد هذا الحساب موجودًا.", ar = true))
        assertEquals("Could not delete the receipt photos.", DeletionErrorText.shown("Could not delete the receipt photos.", ar = false))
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
        val drivers = src("ui/admin/AdminDriversSection.kt")
        assertFalse("باقي \$left يوم" in drivers)
        assertFalse("\$n سائق" in src("ui/admin/AdminNotificationsSection.kt"))
    }

    /** U13: a success is never shown in the error colour. */
    @Test fun u13_success_tone() {
        for (f in listOf("ui/admin/AdminPaymentsCard.kt", "ui/admin/AdminGeocodeCard.kt"))
            assertFalse(f, Regex("""message\?\.let \{ Text\(it,[^\n]*colorScheme\.error""").containsMatchIn(src(f)))
        // The learning card (its approve and withdraw notices) speaks through a toned notice now.
        val fleet = src("ui/admin/AdminFleetCards.kt")
        val learning = fleet.substringAfter("fun AdminLearningCard").substringBefore("fun AdminReleaseCard")
        assertFalse(Regex("""message\?\.let \{ Text\(it,[^\n]*colorScheme\.error""").containsMatchIn(learning))
        assertTrue("message = success(" in learning)
    }

    /** U14: switching country keeps the other country's typed bank settings. */
    @Test fun u14_bank_settings_drafts() {
        val sa = Payments.CountrySettings("SA", "SAR", true, 2000, null, null, 0, 0, 0, 0, null, null, "SA0000", null, "x", "bank", null, null)
        val settings = Payments.Settings(mapOf("SA" to sa), 0)
        val same = mapOf("price_month" to Payments.money(2000), "price_quarter" to "", "price_year" to "", "discount_month" to "0",
            "discount_quarter" to "0", "discount_year" to "0", "promo_pct" to "0", "promo_days" to "", "promo_message" to "",
            "iban" to "SA0000", "cliq" to "", "account_name" to "x", "bank_name" to "bank", "note" to "", "whatsapp" to "")
        assertFalse(PaymentDrafts.changed(settings, "SA", true, same))
        assertTrue(PaymentDrafts.changed(settings, "SA", true, same + ("iban" to "SA1111")))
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
            assertTrue(dir, Regex("""name="login_err_phone_format">[^<]*07XXXXXXXX""").containsMatchIn(xml))
        }
        assertFalse("placeholder = { Text(\"05XXXXXXXX\") }" in src("ui/LoginScreen.kt"))
    }

    /** U18: only the offer part loads the offer policy. */
    @Test fun u18_policy_parts() {
        assertTrue(PolicyPart.OFFER.loadsOfferPolicy)
        assertFalse(PolicyPart.PLACES.loadsOfferPolicy)
    }

    /** U19: a rejected account can be reactivated. */
    @Test fun u19_reactivate_rejected() {
        assertTrue(DriverAccessButtons.reactivate("rejected"))
        assertTrue(DriverAccessButtons.reactivate("banned"))
        assertFalse(DriverAccessButtons.reactivate("active"))
        assertFalse(DriverAccessButtons.suspend("banned"))
    }

    /** U20: why «broadcast» is off is always said. */
    @Test fun u20_broadcast_reason() {
        assertFalse("draftError?.takeIf { title.isNotBlank() }" in src("ui/admin/AdminAnnouncementsCard.kt"))
    }
}
