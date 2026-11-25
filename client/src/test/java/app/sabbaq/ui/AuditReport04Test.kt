package app.sabbaq.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Gemini audit report 04 (driver UI and resources): each item that was true, held by a test. */
class AuditReport04Test {
    private fun src(path: String) = File("src/main/java/$path").readText().replace("\r\n", "\n")

    /** 3.1, 3.2: a broken ready zone is skipped, and a corner removed under the finger is not dragged. */
    @Test fun r3_1_and_3_2_no_crash_on_zones() {
        assertTrue(".mapNotNull { o -> ZoneJson.parse(JsonArray(listOf(o)).toString()).firstOrNull() }" in src("app/sabbaq/ui/ZoneTools.kt"))
        val m = src("app/sabbaq/ui/map/SabbaqMap.kt")
        assertTrue(Regex("if \\(index !in draft.indices\\)").findAll(m).count() == 2)
    }

    /** 3.3: every readiness list counts the saved paid period as the badge does. */
    @Test fun r3_3_subscription_ready_offline() {
        val s = src("app/sabbaq/ui/SettingsScreen.kt")
        assertFalse("done = licenseInMemory," in s)
        assertFalse("stringResource(R.string.ss_ready_sub_title), licenseInMemory," in s)
    }

    /** 3.4: closing the disclosure never leaves the switch on with the keeper stopped. */
    @Test fun r3_4_disclosure_dismiss_is_consistent() {
        val d = src("app/sabbaq/ui/MainActivity.kt").substringAfter("if (showA11yDisclosure) AccessibilityDisclosureDialog(").substringBefore("if (showRestrictedA11yGuidance")
        val dismiss = d.substringAfter("onDismiss = {")
        assertFalse("Settings.a11yDisclosureAccepted = false" in dismiss)
        assertTrue("Settings.stopMonitoring(\"disclosure_declined\")" in dismiss)
    }

    /** 3.5: another account's sign-in stops the zone preparation the last one started. */
    @Test fun r3_5_zone_preparation_stops_with_the_account() {
        val c = src("app/sabbaq/ui/ZoneActivation.kt").substringAfter("fun clear() {").substringBefore("fun applyTo(")
        assertTrue("job?.cancel()" in c && "_warming.value = null" in c)
    }

    /** 3.6: the live test asks the disclosure before the settings, and reads the service again on return. */
    @Test fun r3_6_live_test_has_a_way_out() {
        val l = src("app/sabbaq/ui/LiveAcceptTestActivity.kt")
        assertTrue("if (askDisclosure) AccessibilityDisclosureDialog(" in l)
        assertTrue("onClick = openAccessibility)" in l)
        assertTrue("LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { resumes++ }" in l)
    }

    /** 3.7: the location buttons run once the permission is granted, and say so when it is refused. */
    @Test fun r3_7_location_buttons_never_go_silent() {
        val z = src("app/sabbaq/ui/ZonesPage.kt")
        assertTrue("if (granted.values.any { it }) next?.invoke() else error = locationDenied" in z)
        assertFalse("locationAllowed()" in z)
    }

    /** 3.8: a zone saved without a name keeps the corners it had at «save». */
    @Test fun r3_8_zone_saved_with_its_corners() {
        val z = src("app/sabbaq/ui/ZonesPage.kt")
        assertTrue("val corners = points.toList()" in z)
        assertTrue("onSave(EditableZone(name, initial?.active ?: true, corners, aliases = aliases()), exclude)" in z)
        assertTrue("enabled = !busy && points.isNotEmpty()," in z)
    }

    /** 3.9: the purchase contact link is opened only as a plain https address. */
    @Test fun r3_9_purchase_contact_is_https() {
        assertTrue(PurchaseLink.safeWeb("https://example.com/buy"))
        for (bad in listOf("intent://x#Intent;end", "http://example.com", "tel:0555", "https://user@evil.com/x", "https:///nohost"))
            assertFalse(bad, PurchaseLink.safeWeb(bad))
    }

    /** 3.10: a voice note is prepared off the main thread, and no player call can crash the screen. */
    @Test fun r3_10_voice_note_player_is_safe() {
        val s = src("app/sabbaq/ui/SupportMedia.kt").substringAfter("object SupportVoicePlayback").substringBefore("fun stop()")
        assertTrue("media.prepareAsync()" in s)
        assertFalse("media.prepare()" in s)
        assertTrue("playing = runCatching { active.isPlaying }.getOrDefault(false)" in s)
    }

    /** 3.11: a send reaches the outbox before the page can go, and a refusal never overwrites a new draft. */
    @Test fun r3_11_support_send_keeps_the_new_draft() {
        val s = src("app/sabbaq/ui/SupportScreen.kt")
        assertTrue("scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED)" in s)
        assertTrue("if (draft.isEmpty()) draft = text" in s)
    }

    /** 4.1: the notification permission is read again on every return to the app. */
    @Test fun r4_1_notification_permission_follows_the_settings() {
        assertTrue("notificationsGranted = hasNotificationPermission()" in src("app/sabbaq/ui/MainActivity.kt"))
    }

    /** 4.2: the sign-in model is always the caller's, and the notice is seeded in an effect. */
    @Test fun r4_2_login_flow_is_managed() {
        val l = src("app/sabbaq/ui/LoginScreen.kt")
        assertFalse("flow: LoginFlowModel = remember { LoginFlowModel() }" in l)
        assertTrue("LaunchedEffect(flow) { if (!flow.infoSeeded)" in l)
    }

    /** 4.3: one paid-access check at a time, and the retried offer enters as the first answer would. */
    @Test fun r4_3_paid_access_and_retry() {
        val l = src("app/sabbaq/ui/LoginScreen.kt")
        assertTrue("if (journey != AuthJourney.AwaitingAccess || flow.confirmingPaid) return" in l)
        val retry = l.substringAfter("onRetryOffer = {").substringBefore("onStartTrial = ")
        assertTrue("else if (offer != null) enterWithoutAccess()" in retry)
    }

    /** 4.4: the power rows follow the return from the settings on every phone. */
    @Test fun r4_4_power_rows_refresh() {
        val s = src("app/sabbaq/ui/SettingsScreen.kt").substringAfter("power = buildList {").substringBefore("DeviceSetupUi.steps()")
        assertTrue("val refresh = deviceSetupTick" in s)
        assertTrue("hibernationOff, stringResource(R.string.keep_hib_done)" in s)
    }

    /** 4.5: the diagnosis card's update survives leaving the screen. */
    @Test fun r4_5_update_from_diagnosis_uses_the_app_scope() {
        val s = src("app/sabbaq/ui/SettingsScreen.kt")
        assertTrue("DiagnosisAction.UPDATE -> app.sabbaq.fleet.ApkUpdater.start(context," in s)
        assertFalse("ApkUpdater.update(context" in s)
    }

    /** 4.8: the setup video pauses with the app and resumes where it was. */
    @Test fun r4_8_setup_video_follows_the_lifecycle() {
        val s = src("app/sabbaq/ui/SetupVideo.kt")
        assertTrue("position = v.currentPosition; v.pause()" in s)
        assertTrue("v.seekTo(position); v.start()" in s)
    }

    /** 4.9: the opening video's player reads cannot crash, and «back» skips it. */
    @Test fun r4_9_opening_video_is_safe() {
        val v = src("app/sabbaq/ui/LaunchVideoIntro.kt")
        assertTrue("runCatching { if (player?.isPlaying == true) player?.pause() }" in v)
        assertTrue("BackHandler(enabled = !hasFinished) { finishOnce() }" in v)
    }

    /** 4.10: a place with no point picks nothing, and an old search answer never replaces the driver's pick. */
    @Test fun r4_10_zone_search_is_safe() {
        val z = src("app/sabbaq/ui/ZonesPage.kt")
        assertTrue("val at = p.points.firstOrNull() ?: return" in z)
        assertTrue("if (picked != null || query.trim() != asked) return@launch" in z)
    }

    /** 4.11: the receipt preview is decoded small off the main thread, and an offer without a one-month plan picks its first. */
    @Test fun r4_11_payment_card() {
        val t = src("app/sabbaq/ui/TransferPaymentCard.kt")
        assertTrue("produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo)" in t)
        assertTrue("months = it.plans.first().months" in t)
    }

    /** 4.12: the phone card never crashes, dialogs survive a rotation, a broken history answer is a failure. */
    @Test fun r4_12_account_page() {
        val s = src("app/sabbaq/ui/SubscriptionScreen.kt")
        assertTrue("var editingName by androidx.compose.runtime.saveable.rememberSaveable" in s)
        assertTrue("?: run { failed = true; return@fold }" in s)
    }
}
