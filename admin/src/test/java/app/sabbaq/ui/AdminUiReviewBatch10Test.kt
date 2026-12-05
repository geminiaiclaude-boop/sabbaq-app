package app.sabbaq.ui

import app.sabbaq.admin.AdminFleet
import app.sabbaq.admin.AdminProfile
import app.sabbaq.admin.AdminZones
import app.sabbaq.payments.Payments
import app.sabbaq.admin.AdminPayments
import app.sabbaq.ui.admin.AdminProfileEdit
import app.sabbaq.ui.admin.AdminZoneDrafts
import app.sabbaq.ui.admin.DriverAccessButtons
import app.sabbaq.ui.admin.DriverPageLoad
import app.sabbaq.ui.admin.PaymentDrafts
import app.sabbaq.ui.admin.PolicyPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The administration's UI items of the batch-10 review (U1–U20); the drivers' are in the shared code's tests. */
class AdminUiReviewBatch10Test {
    /** The admin screens are this module's; the drivers' screens are the shared code's (client). */
    private fun src(path: String) = (File("src/main/java/app/sabbaq/$path").takeIf { it.exists() }
        ?: File("../client/src/main/java/app/sabbaq/$path")).readText()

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
        assertEquals("Another administrator already approved this request.", AdminPayments.reviewErrorText("already_approved", ar = false))
        assertFalse(AdminPayments.reviewErrorText("already_rejected", ar = true).contains("already"))
        assertFalse(AdminPayments.reviewErrorText("weird_code", ar = false).contains("weird_code"))
        // Audit A7-11: a blocked account's transfer is refused in words that say what to do.
        assertEquals("The account is blocked; reject the request or lift the block first.", AdminPayments.reviewErrorText("driver_blocked", ar = false))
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

    /** U5: saving the limits or switching country keeps the zone list being edited. */
    @Test fun u5_zone_edits_survive() {
        val policy = AdminZones.Policy(1, 5, 20.0, mapOf("SA" to AdminZones.Country(true, "[]")))
        assertFalse(AdminZoneDrafts.changed(policy, "SA", true, ZoneJson.write(ZoneJson.parse("[]"))))
        assertTrue(AdminZoneDrafts.changed(policy, "SA", false, ZoneJson.write(ZoneJson.parse("[]"))))
        assertTrue("limits only", "saveLimits(m, km, policy ?: AdminZones.Policy(0, m, km, emptyMap())).fold({ showLimits(it)" in src("ui/admin/AdminZonesCard.kt"))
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

    /** U12: the admin screens count with the shared counted nouns, never a bare number before a noun. */
    @Test fun u12_counts_on_admin_screens() {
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
        val sa = AdminPayments.CountrySettings("SA", "SAR", true, 2000, null, null, 0, 0, 0, 0, null, null, "SA0000", null, "x", "bank", null, null)
        val settings = AdminPayments.Settings(mapOf("SA" to sa), 0)
        val same = mapOf("price_month" to Payments.money(2000), "price_quarter" to "", "price_year" to "", "discount_month" to "0",
            "discount_quarter" to "0", "discount_year" to "0", "promo_pct" to "0", "promo_days" to "", "promo_message" to "",
            "iban" to "SA0000", "cliq" to "", "account_name" to "x", "bank_name" to "bank", "note" to "", "whatsapp" to "")
        assertFalse(PaymentDrafts.changed(settings, "SA", true, same))
        assertTrue(PaymentDrafts.changed(settings, "SA", true, same + ("iban" to "SA1111")))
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
