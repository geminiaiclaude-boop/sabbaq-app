package app.sabbaq.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Gemini audit report 04 (driver UI and resources): each item that was true, held by a test. */
class AuditReport04Test {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/$path").replace("\r\n", "\n")

    /** 3.1, 3.2: a broken ready zone is skipped, and a corner removed under the finger is not dragged. */
    @Test fun r3_1_and_3_2_no_crash_on_zones() {
        // One parse for the city, each broken point skipped inside it (audit 28 F-06).
        assertTrue("ZoneJson.parse(JsonArray(SharedZones.listedFor(zonesJson, pack.id)).toString())" in src("app/sabbaq/ui/ZoneTools.kt"))
        assertTrue("(a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull" in src("app/sabbaq/ui/ZoneConditions.kt"))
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
        assertTrue("if (granted.values.any { it }) next?.invoke()" in z)
        // Refused, it says so, and «don't ask again» opens the settings page (audit 20 H-02).
        assertTrue("error = locationDenied" in z && "LocationPermission.openSettings(context)" in z)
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

    /** 4.13: the map style is parsed once, and the map view is never used after it is destroyed. */
    @Test fun r4_13_map_lifecycle() {
        val m = src("app/sabbaq/ui/map/SabbaqMap.kt")
        assertTrue("layers.getOrPut(arabic)" in m)
        assertTrue("if (destroyed) return@getMapAsync" in m)
        assertTrue("DisposableEffect(state) { onDispose { state.destroy() } }" in m)
    }

    /** 4.14: the voice readiness is asked again when the driver comes back from the speech settings. */
    @Test fun r4_14_voice_readiness_on_return() {
        assertTrue("Lifecycle.Event.ON_RESUME) { VoiceAnnouncer.probe() }" in src("app/sabbaq/ui/VoiceAlertsCard.kt"))
    }

    /** 4.15: the how-it-works cards fit a 360 dp phone. */
    @Test fun r4_15_how_it_works_fits_small_phones() {
        val s = src("app/sabbaq/ui/SabbaqScenes.kt")
        assertFalse(".width(98.dp)" in s)
    }

    /** 4.16: the administration's number is cleaned for wa.me, and the button opens one chat at a time. */
    @Test fun r4_16_whatsapp_contact() {
        org.junit.Assert.assertEquals("966501234567", SupportContact.pick("+966 50 123 4567", null))
        org.junit.Assert.assertEquals("962790000000", SupportContact.pick(" ", "+962 79 000 0000"))
        org.junit.Assert.assertNull(SupportContact.pick(null, "abc"))
        val s = src("app/sabbaq/ui/SubscriptionRequired.kt")
        assertTrue("if (openingWhatsapp) return@openWhatsapp" in s)
        assertFalse("enabled = offer == null || whatsapp != null" in s)
    }

    /** 4.17: the live test's system bars follow Sabbaq's theme. */
    @Test fun r4_17_live_test_bars_follow_the_theme() {
        assertTrue("enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)" in src("app/sabbaq/ui/LiveAcceptTestActivity.kt"))
    }

    /**
     * 5.1: every network sentence a screen matches to pick its own words is a sentence the client still produces. The
     * screens match the network layer's text (a reworded sentence there fell silently to the generic message, hiding an
     * update or a block); this keeps the two in step without the layer's every text becoming a code.
     */
    @Test fun r5_1_matched_error_sentences_exist() {
        val producers = File("src/main/java/app/sabbaq").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && "/ui/" !in it.invariantSeparatorsPath }
            .joinToString("\n") { it.readText() }
        val screens = listOf(
            // The licence and activation words read the failure's code first since Gemini 279 #18: fewer sentences match.
            src("app/sabbaq/ui/LoginCards.kt").let { s ->
                listOf("internal fun licenseErrorMessage(", "internal fun activationErrorMessage(").joinToString("\n") { s.substringAfter(it, "").substringBefore("\n}\n") }
            },
            src("app/sabbaq/ui/LoginScreen.kt").let { s -> s.substringAfter("internal object TrialError", "").substringBefore("\n}\n") },
            src("app/sabbaq/ui/AccountCards.kt").let { s ->
                listOf("internal fun subscriptionRequestError(", "internal fun directCodeError(").joinToString("\n") { s.substringAfter(it, "").substringBefore("\n}\n") }
            },
        ).joinToString("\n")
        val matched = Regex("\"([^\"\\n]*[\\u0600-\\u06FF][^\"\\n]*)\"(?=\\s*(,|->|\\)))").findAll(screens).map { it.groupValues[1] }.toSet()
        assertTrue("found the matched sentences", matched.size >= 3)
        val missing = matched.filter { it !in producers }
        assertTrue("sentences no code produces any more: $missing", missing.isEmpty())
    }

    /** 5.2: the ceremony's motion is read in its drawing, and the page background does not animate. */
    @Test fun r5_2_no_endless_recomposition() {
        val c = src("app/sabbaq/ui/Celebration.kt")
        assertFalse("label = \"confetti\").value" in c)
        assertTrue("val fall = fallState?.value ?: 0f" in c)
        assertFalse("label = \"ambient\"" in src("app/sabbaq/ui/SabbaqScenes.kt"))
    }

    /** 5.3: the drawer's subscription loop does not run signed out. */
    @Test fun r5_3_drawer_loop_only_signed_in() {
        // No loop at all since Gemini 279 #73: the licence answer as it arrives, nothing shown signed out.
        val main = src("app/sabbaq/ui/MainActivity.kt")
        assertTrue("val snapshot = if (isAuthenticated) live else null" in main)
        assertTrue("SupabaseClient.subscriptionUpdates.collectAsState()" in main)
    }

    /** 5.4: the network probe connects to the backend's own port. */
    @Test fun r5_4_probe_uses_the_backend_port() {
        assertTrue("InetSocketAddress(host, port)" in src("app/sabbaq/ui/Connectivity.kt"))
    }

    /** 5.5: «−» stops at a field's smallest value, and a rating of 0 is no condition. */
    @Test fun r5_5_stepper_minimum_and_rating() {
        org.junit.Assert.assertEquals("5", stepValue("5", "5", androidx.compose.ui.text.input.KeyboardType.Number, -1, min = java.math.BigDecimal("5")))
        org.junit.Assert.assertEquals("0.5", stepValue("0.5", "0.5", androidx.compose.ui.text.input.KeyboardType.Decimal, -1, min = java.math.BigDecimal("0.5")))
        assertTrue("boltWatched && ratingEnabled && positive(minRating)," in src("app/sabbaq/ui/FilterDraft.kt"))
    }

    /** 5.7: a condition card's switch ends its row whether or not the card has inputs. */
    @Test fun r5_7_switch_ends_the_row() {
        assertTrue("Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {\n                    androidx.compose.runtime.CompositionLocalProvider(LocalOptionEditPolicy provides editPolicy) { inputs(!enabled) }" in src("app/sabbaq/ui/ProStepper.kt"))
    }

    /** 5.8: the new password follows the sign-in rule, and both fields can be shown. */
    @Test fun r5_8_password_dialog() {
        val s = src("app/sabbaq/ui/SubscriptionScreen.kt").substringAfter("private fun PasswordDialog(").substringBefore("private fun SubscriptionHistoryCard(")
        assertTrue("SaudiLoginInput.isUsablePassword(next)" in s)
        assertTrue("trailingIcon = toggle" in s)
    }

    /** 5.9: the voice spinner always ends, and the composer uses its newest attachment and callback. */
    @Test fun r5_9_support_media_state() {
        val s = src("app/sabbaq/ui/SupportMedia.kt")
        assertTrue("} finally {\n                    loading = false\n                }" in s)
        assertTrue("latestStaged.value?.file?.delete(); notice = null; latestOnStage.value(photo)" in s)
    }

    /** 5.10: a link or a share no app opens says so, and wa.me gets ASCII digits. */
    @Test fun r5_10_failed_opens_are_told() {
        assertTrue(".isSuccess.also { if (!it) cannotOpen(context) }" in src("app/sabbaq/ui/LegalLinks.kt"))
        val r = src("app/sabbaq/ui/ReferralsScreen.kt")
        assertTrue("phone?.filter { it in '0'..'9' }" in r)
        assertTrue(".onFailure { PublicLinks.cannotOpen(context) }" in r)
    }

    /** Section 6: the dead code removed stays removed (no second copy grows back beside the living one). */
    @Test fun r6_dead_code_stays_gone() {
        assertFalse(File("src/main/java/app/sabbaq/ui/RuntimeLabels.kt").exists())
        assertFalse("fun AccessChoiceCard(" in src("app/sabbaq/ui/AccessChoice.kt"))
        val settings = src("app/sabbaq/ui/SettingsScreen.kt")
        assertFalse("showAccessibilityRequired" in settings)
        assertFalse("doneText" in settings)
        assertFalse("fun Modifier.glint(" in src("app/sabbaq/ui/theme/Depth.kt"))
        assertFalse("fun loginError(" in src("app/sabbaq/ui/UiFormValidation.kt"))
        assertFalse("fun isSixDigitOtp(" in src("app/sabbaq/ui/LoginScreen.kt"))
        assertFalse("actionAvailable" in src("app/sabbaq/ui/NotificationsPanel.kt"))
        assertTrue("context.getString(R.string.sub_crash_chooser)" in src("app/sabbaq/ui/SubscriptionScreen.kt"))
    }

    /** 7.2: the dashboard card reads the installed ride apps once and hands them to its row. */
    @Test fun r7_2_one_presence_scan() {
        val s = src("app/sabbaq/ui/SupportedPlatforms.kt")
        assertTrue("SupportedPlatformsRow(detectInstalled = true, known = presence)" in s)
        assertTrue("val presence = known ?: rememberPresence(detectInstalled)" in s)
    }

    /** 7.3: the theme's type and shapes are built once, and the window bars follow their inputs only. */
    @Test fun r7_3_theme_built_once() {
        val t = src("app/sabbaq/ui/theme/Theme.kt")
        assertTrue("typography = if (arabic) SabbaqTypographyAr else SabbaqTypographyEn" in t)
        assertTrue("shapes = SabbaqShapes," in t)
        assertTrue("LaunchedEffect(dark, showHeader) {" in src("app/sabbaq/ui/MainActivity.kt"))
    }

    /** 7.4: parsing and formatters are kept across recompositions. */
    @Test fun r7_4_remembered_work() {
        val z = src("app/sabbaq/ui/ZoneTools.kt")
        assertTrue("val config = remember(draft) {" in z)
        assertTrue("if (remember(zonesJson) { ZoneJson.parse(zonesJson).isEmpty() }) {" in z)
        assertTrue("val numbers = remember { NumberFormat.getIntegerInstance(SabbaqLocale) }" in src("app/sabbaq/ui/OfferStatsCard.kt"))
    }

    /** 7.5: the decision log draws once per change. */
    @Test fun r7_5_log_single_state() {
        val s = src("app/sabbaq/ui/OfferDecisionLogScreen.kt")
        assertTrue("val rows = remember(liveRows) { OfferDecisionLogStore.snapshot() }" in s)
        assertFalse("rows = emptyList()" in s)
    }

    /** 7.7: the floating control's card follows the choice as it changes and the permission on return, with no polling. */
    @Test fun r7_7_no_floating_poll() {
        val s = src("app/sabbaq/ui/FleetBanners.kt").substringAfter("fun FloatingControlButton(").substringBefore("val brand =")
        assertFalse("delay(1_000L)" in s)
        assertTrue("Settings.floatingShown.collectAsState()" in s)
        assertTrue("if (key == null || key == KEY_FLOATING_SHOWN) floatingShownFlow.value = floatingBubble" in src("app/sabbaq/Settings.kt"))
    }

    /** 7.8: touch targets of 48dp, the floating card's state is read, and a row with no action is not a button. */
    @Test fun r7_8_accessibility() {
        assertFalse("Modifier.size(28.dp)) {" in src("app/sabbaq/ui/AdvancedFiltersEditor.kt"))
        assertTrue("IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)" in src("app/sabbaq/ui/ProStepper.kt"))
        assertFalse("semantics { contentDescription = name }" in src("app/sabbaq/ui/FleetBanners.kt"))
        assertTrue("if (item.actionLabel.isEmpty()) Modifier" in src("app/sabbaq/ui/SettingsScreen.kt"))
    }

    /** 7.9: one amount format everywhere, and no size animation on the notifications list. */
    @Test fun r7_9_one_money_format() {
        assertTrue("return \"\${Money.format(minor)} \$currencyLabel\"" in src("app/sabbaq/ui/LoginScreen.kt"))
        // Rows animate themselves once the first sync landed (2026-12-05: sliding into place on opening read as a broken page).
        assertTrue("Column(if (refreshing) Modifier else Modifier.animateItem())" in src("app/sabbaq/ui/NotificationsPanel.kt"))
        assertFalse("formatServerPrice" in src("app/sabbaq/ui/SubscriptionScreen.kt"))
        assertTrue("val price = Money.format(priceMinor)" in src("app/sabbaq/ui/OnboardingModels.kt"))
        assertFalse("weight(1f).animateContentSize())" in src("app/sabbaq/ui/NotificationsPanel.kt"))
    }

    /** 7.10: the driver's entries survive a rotation, and each banner slides in. */
    @Test fun r7_10_saved_across_rotation() {
        assertTrue("rememberSaveable(stateSaver = GeoPointSaver)" in src("app/sabbaq/ui/ZoneConditions.kt"))
        assertTrue("var selectedSignals by androidx.compose.runtime.saveable.rememberSaveable(" in src("app/sabbaq/ui/OnboardingScreen.kt"))
        assertTrue("var phone by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(\"\") }" in src("app/sabbaq/ui/SubscriptionScreen.kt"))
        assertTrue("val slide = remember(moment) {" in src("app/sabbaq/ui/Celebration.kt"))
    }

    /** 7.11: the map uses the lifecycle owner the rest of the app uses. */
    @Test fun r7_11_current_lifecycle_owner() {
        val s = src("app/sabbaq/ui/map/SabbaqMap.kt")
        assertTrue("import androidx.lifecycle.compose.LocalLifecycleOwner" in s)
        assertFalse("import androidx.compose.ui.platform.LocalLifecycleOwner" in s)
    }
}
