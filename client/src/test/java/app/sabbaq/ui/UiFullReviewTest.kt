package app.sabbaq.ui

import app.sabbaq.LocaleManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The UI items of the full-app review (2026-11-19, verified_ui #n); each test fails on the code before its fix. */
class UiFullReviewTest {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$path").replace("\r\n", "\n")

    /** #3: «ابدأ» accepts the saved paid period offline, as MonitoringStarter does (rule 1.6), and says why it failed. */
    @Test fun n03_start_accepts_the_saved_paid_period_offline() {
        val now = 1_000_000L
        assertTrue("lease gone after a restart, paid period saved", KeeperStart.licensed(false, now + 86_400_000L, now))
        assertTrue(KeeperStart.licensed(true, 0L, now))
        assertFalse(KeeperStart.licensed(false, now, now))
        val main = src("ui/MainActivity.kt")
        assertFalse("the in-memory lease alone refused an offline subscriber",
            "check(SupabaseClient.hasValidLicense())" in main)
        assertTrue("KeeperStart.licensed(SupabaseClient.hasValidLicense(), Settings.subscriptionEndsAtMs" in main)
        assertEquals(StartFailure.NO_LICENCE, KeeperStart.failureOf(StartRefused(StartFailure.NO_LICENCE)))
        assertEquals(StartFailure.FOREGROUND_NOT_ALLOWED, KeeperStart.failureOf(SecurityException("fgs")))
        assertEquals(StartFailure.OTHER, KeeperStart.failureOf(IllegalStateException()))
        val screen = src("ui/SettingsScreen.kt")
        for (key in listOf("ss_start_failed_disclosure", "ss_start_failed_licence", "ss_start_failed_foreground"))
            assertTrue(key, "R.string.$key" in screen)
    }

    /** #5: the dashboard badge counts neither optional notifications nor a licence the saved paid period covers. */
    @Test fun n05_badge_counts_only_what_blocks() {
        val now = 1_000_000L
        assertEquals(0, DashboardBadge.missing(accessibility = true, licenseInMemory = false, subscriptionEndsAtMs = now + 1,
            nowMs = now, autostartDone = true))
        assertEquals(1, DashboardBadge.missing(accessibility = true, licenseInMemory = false, subscriptionEndsAtMs = now - 1,
            nowMs = now, autostartDone = true))
        assertFalse("notificationsEnabled, licenseInMemory, batteryUnrestricted" in src("ui/SettingsScreen.kt"))
    }

    /** #25: the include/exclude chips carry the one visible switch; no destination flag is left on out of sight. */
    @Test fun n25_mode_chips_leave_no_hidden_destination_switch() {
        val on = FilterDraft(destCheckEnabled = true, destKeywords = "airport")
        val excluded = on.withDestinationMode(exclude = true)
        assertTrue(excluded.excludeMode)
        assertTrue("the switch moves with the mode", excluded.destExcludeEnabled)
        assertFalse("no include flag left on, hidden", excluded.destCheckEnabled)
        val back = excluded.withDestinationMode(exclude = false)
        assertTrue(back.destCheckEnabled)
        assertFalse(back.destExcludeEnabled)
        assertTrue("the chosen chip again changes nothing", excluded.withDestinationMode(exclude = true) === excluded)
        // A draft that still carries the old hidden flag never writes it.
        val hidden = FilterDraft(destCheckEnabled = true, excludeMode = true, priceEnabled = true, minPrice = "25")
        assertFalse(hidden.validate().config!!.destCheckEnabled)
        // Conditions saved that way by older versions are cleared on the page's first open.
        val saved = hidden.validate().config!!.copy(destCheckEnabled = true)
        assertFalse(FilterDraft.withoutHiddenInclude(saved).destCheckEnabled)
        assertTrue("FilterDraft.withoutHiddenInclude(savedFilters)" in src("ui/SettingsScreen.kt"))
        assertFalse("draft.copy(excludeMode = true)" in src("ui/AdvancedFiltersEditor.kt"))
    }

    /** #1: another account signing in on the same phone does not inherit the previous driver's conditions and history. */
    @Test fun n01_another_account_starts_clean() {
        assertTrue(AccountData.belongsToAnother("driver-a", "driver-b"))
        assertFalse("the same driver again keeps everything", AccountData.belongsToAnother("driver-a", "driver-a"))
        assertFalse("data from before the check is adopted, not wiped", AccountData.belongsToAnother(null, "driver-a"))
        val main = src("ui/MainActivity.kt")
        assertEquals("sign-in, the resume with and without access, and the resume the server refused", 4,
            Regex("AccountData\\.adopt\\(").findAll(main).count())
        assertFalse("LoginScreen(onLoginSuccess = navigation::authenticated)" in main)
        val data = src("ui/AccountData.kt")
        for (wipe in listOf("Settings.clearAccountData()", "OfferStatsStore.clear(context)", "OfferDecisionLogStore.clear(context)"))
            assertTrue(wipe, wipe in data)
    }

    /** #9: the simulator decides with the conditions the service uses, not the raw saved ones. */
    @Test fun n09_simulator_uses_the_effective_conditions() {
        val screen = src("ui/SettingsScreen.kt")
        assertTrue("DecisionEngine.decide(ride, app.sabbaq.fleet.FleetRepository.effectiveConfig(savedFilters)" in screen)
        assertFalse("DecisionEngine.decide(ride, savedFilters," in screen)
        assertTrue("FleetRepository.effectiveConfig(Settings.engineConfig)" in File("src/main/java/app/sabbaq/service/SabbaqA11yService.kt").readText())
    }

    /** #11: a resume the server answered about the account is final; it was retried every minute for ever. */
    @Test fun n11_refused_resume_is_never_retried() {
        val moved = app.sabbaq.network.LicenseStateException(app.sabbaq.network.LicenseState.DEVICE_MISMATCH, "x")
        val banned = app.sabbaq.network.LicenseStateException(app.sabbaq.network.LicenseState.BANNED, "x")
        assertEquals(RestoreFailure.Kind.DEVICE_MOVED, RestoreFailure.kind(moved, updateRequired = false, signedIn = true))
        assertEquals(RestoreFailure.Kind.NO_ACCESS, RestoreFailure.kind(banned, updateRequired = false, signedIn = true))
        assertEquals(RestoreFailure.Kind.NO_ACCESS, RestoreFailure.kind(java.io.IOException(), updateRequired = true, signedIn = true))
        assertEquals("a network failure is still retried", RestoreFailure.Kind.RETRY,
            RestoreFailure.kind(java.io.IOException(), updateRequired = false, signedIn = true))
        val main = src("ui/MainActivity.kt")
        assertFalse("every failure went to retryLater",
            "result.isFailure && SupabaseClient.hasSavedSession() -> { sessionRestoreUnavailable(); retryLater(appContext) }" in main)
        assertTrue("R.string.login_info_device_moved" in main)
        // The notice is seeded once into the flow model, which outlives the screen (audit A5).
        assertTrue("if (!flow.infoSeeded) { flow.infoSeeded = true; flow.infoMessage = initialInfo }" in src("ui/LoginScreen.kt"))
    }

    /** #15: a failed account read shows a retry instead of an empty «الحساب» section. */
    @Test fun n15_account_read_failure_has_a_retry() {
        val screen = src("ui/SubscriptionScreen.kt")
        assertFalse("profile = SupabaseClient.accountIdentity().getOrNull()" in screen)
        assertTrue("profileFailed -> AccountReadFailedCard(" in screen)
        assertTrue("account-details-failed" in screen)
        assertTrue("read again on resume", "if (profileFailed) profileReload++" in screen)
    }

    /** #16: a failed my_phone read never offers the add-phone field; it says so with a retry. */
    @Test fun n16_phone_read_failure_hides_the_field() {
        val card = src("ui/SubscriptionScreen.kt").substringAfter("private fun AddPhoneCard(").substringBefore("private fun ActivationCodeCard(")
        assertFalse("loaded = true set even when the read failed", "        }\n        loaded = true\n    }" in card)
        assertTrue("}, { readFailed = true })" in card)
        assertTrue(card.indexOf("if (!loaded) {") in 0 until card.indexOf("account-phone-field"))
    }

    /** #17 and #41: counted nouns agree in both languages, also past ten and past a hundred. */
    @Test fun n17_n41_counts_agree() {
        LocaleManager.testLanguage = LocaleManager.Language.ARABIC
        try {
            assertEquals("3 أيام", ArabicCount.days(3))
            assertEquals("11 يومًا", ArabicCount.days(11))
            assertEquals("100 يوم", ArabicCount.days(100))
            assertEquals("103 أيام", ArabicCount.days(103))
            assertEquals("250 يومًا", ArabicCount.days(250))
            assertEquals("10 طلبات", ArabicCount.orders(10))
            assertEquals("1000 طلب", ArabicCount.orders(1000))
            assertTrue(CelebrationCopy.headline(app.sabbaq.celebrate.CelebrationMoment(app.sabbaq.celebrate.Occasion.ACCEPT_MILESTONE, count = 10))
                .startsWith("10 طلبات"))
            LocaleManager.testLanguage = LocaleManager.Language.ENGLISH
            assertEquals("1 month", ArabicCount.months(1))
            assertEquals("1 day", ArabicCount.days(1))
            assertTrue(CelebrationCopy.headline(app.sabbaq.celebrate.CelebrationMoment(app.sabbaq.celebrate.Occasion.EXTENDED, addedDays = 1))
                .startsWith("1 day added"))
        } finally { LocaleManager.testLanguage = null }
        val screen = src("ui/SubscriptionScreen.kt")
        assertFalse("\$days يومًا" in screen)
        assertFalse("\$months months" in screen)
        assertFalse("placeholder = { Text(\"05XXXXXXXX\") }" in screen)
        assertTrue("R.string.sub_phone_placeholder" in screen)
    }

    /** #18: the history row names the currency in the driver's language, as the payment card does. */
    @Test fun n18_history_currency_label() {
        assertEquals("د.أ", Money.label("JOD", ar = true))
        assertEquals("SAR", Money.label("sar", ar = false))
        assertEquals("12.50", Money.format(1250))
        val screen = src("ui/SubscriptionScreen.kt")
        assertFalse("\" \$cur\"" in screen)
        assertTrue("Money.label(cur, ar)" in screen)
        assertTrue("Money.currencyLabel(loaded.currency)" in src("ui/TransferPaymentCard.kt"))
    }

    /** #37: every reason the engine writes has its own words; the zone reasons all read «لا يطابق شروطك». */
    @Test fun n37_every_engine_reason_has_its_words() {
        val engine = File("../core/src/main/kotlin/app/sabbaq/core/engine")
        val sources = engine.walkTopDown().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        // A reason built from a prefix («avoid_band_» + its kind) is checked by its full names below.
        val written = Regex("(?:ZoneOutcome|reject)\\(\"([a-z_]+)\"").findAll(sources).map { it.groupValues[1] }.filterNot { it.endsWith("_") }.toSet() +
            setOf("avoid_band_price", "avoid_band_time") +
            setOf("dest_excluded", "exclude_no_dest_safe_reject", "include_no_dest_safe_reject", "payment_not_cash",
                "payment_not_card", "payment_unknown_reject", "conservative_ocr_reject", "failed_price_time_destination",
                "failed_price_dest")
        assertTrue("the zone reasons are found", "dest_exclude_zone_unknown_reject" in written && "wrong_direction" in written)
        for (ar in listOf(LocaleManager.Language.ARABIC, LocaleManager.Language.ENGLISH)) {
            LocaleManager.testLanguage = ar
            try {
                val generic = genericReasonLabel()
                for (reason in written) assertFalse(reason, reasonLabel(reason) == generic)
            } finally { LocaleManager.testLanguage = null }
        }
    }

    /** #29: looking for the city is not «city unknown»; the country-wide places are listed meanwhile, with a retry. */
    @Test fun n29_city_search_is_not_city_unknown() {
        assertEquals(DriverCity.Looking, DriverCity.after(0, null))
        assertEquals(DriverCity.Looking, DriverCity.after(DriverCity.LOOK_TRIES - 1, null))
        assertEquals(DriverCity.Unknown, DriverCity.after(DriverCity.LOOK_TRIES, null))
        val tools = src("ui/ZoneTools.kt")
        assertFalse("repeat(30)" in tools)
        assertTrue("the search goes on after «unknown»", "while (true)" in tools.substringAfter("fun rememberDriverCityState"))
        val card = tools.substringAfter("internal fun SharedZonesCard(")
        assertTrue("ZoneJson.parse(zonesJson).filter { it.city.isBlank() }" in card)
        assertTrue("zones-shared-looking" in card && "zones-shared-city-retry" in card)
        assertFalse("red text then nothing", "zones-shared-no-city\"))\n            return@SabbaqCard" in card)
    }

    /** #32: a staged voice note or photo outlives the page (leaving it, rotating) instead of vanishing with remember. */
    @Test fun n32_staged_attachment_outlives_the_page() {
        val file = File.createTempFile("staged", ".m4a")
        try {
            StagedSupportAttachment.value.value = app.sabbaq.support.SupportAttachment(file, audio = true, audioMs = 1200)
            // A new SupportPage reads the same holder.
            assertEquals(file, StagedSupportAttachment.value.value?.file)
            StagedSupportAttachment.clear()
            assertEquals(null, StagedSupportAttachment.value.value)
            assertFalse("sign-out deletes the staged file", file.exists())
        } finally { file.delete() }
        val page = src("ui/SupportScreen.kt")
        assertFalse("var staged by remember { mutableStateOf<SupportAttachment?>(null) }" in page)
        assertTrue("var staged by StagedSupportAttachment.remember()" in page)
        assertTrue("StagedSupportAttachment.clear()" in src("ui/MainActivity.kt"))
    }

    /** #4: a process restored after its death still checks the announcements once; a rotation does not ask again. */
    @Test fun n04_announcements_asked_once_per_process() {
        val main = src("ui/MainActivity.kt")
        assertFalse("mutableStateOf(savedInstanceState != null) }\n                LaunchedEffect(navigation.route) {\n                    if (!announcementAsked" in main)
        // Asked only once the session is restored (audit A5-30), and once per process.
        assertTrue("navigation.route == AppState.DRIVER_PANEL && navigation.sessionRestoreStatus == SessionRestoreStatus.NONE &&" in main)
        assertTrue("AnnouncementCheck.take()) {" in main)
        // The flag lives with the process: one true, then false (a test JVM is one process).
        val first = AnnouncementCheck.take()
        assertFalse(AnnouncementCheck.take())
        assertTrue(first || !AnnouncementCheck.take())
    }

    /** #6, #7, #8: one «open, else app details» that reports its last failure; auto-start is confirmed only when it opened. */
    @Test fun n06_n07_n08_power_screens_report_failure() {
        // Screens stand for intents here (android.content.Intent is not available in a JVM test).
        fun starter(refuse: Set<String>): (String) -> Unit = { screen -> if (screen in refuse) throw SecurityException("not exported") }
        assertTrue(PowerSetup.open(starter(emptySet()), { "primary" }, { "fallback" }))
        assertTrue("falls back", PowerSetup.open(starter(setOf("primary")), { "primary" }, { "fallback" }))
        assertFalse("both refused is reported", PowerSetup.open(starter(setOf("primary", "fallback")), { "primary" }, { "fallback" }))
        val screen = src("ui/SettingsScreen.kt")
        assertFalse(".recoverCatching { context.startActivity(PowerSetup.appDetailsIntent(context)) }" in screen)
        assertFalse("runCatching { context.startActivity(PowerSetup.autostartIntent(context)) }" in screen)
        assertEquals(3, Regex("if \\(PowerSetup\\.openAutostart\\(context\\)\\) \\{").findAll(screen).count())
        // Four since the battery exemption stopped being a start condition (2026-12-05): its gate, its row among the missing
        // requirements and its setup step are gone; the battery row of «جاهزية الجهاز» opens it through openBattery.
        assertEquals(4, Regex("if \\(!PowerSetup\\.open\\(context\\)").findAll(screen).count())
    }

    /** #12: the trial's real failures reach their own messages; before, all of them fell to the generic text. */
    @Test fun n12_trial_failures_are_told_apart() {
        assertEquals(TrialError.Kind.RATE, TrialError.kind("محاولات كثيرة خلال وقت قصير. انتظر قليلًا ثم حاول مجددًا. [REQ-429]"))
        assertEquals(TrialError.Kind.RATE, TrialError.kind("Too many attempts in a short time. Wait a little, then try again. [REQ-429]"))
        assertEquals(TrialError.Kind.RELOGIN, TrialError.kind("أعد تسجيل الدخول قبل بدء تجربتك."))
        assertEquals(TrialError.Kind.RELOGIN, TrialError.kind("انتهت الجلسة؛ سجّل الدخول من جديد"))
        assertEquals("a coded server text is shown as it is", TrialError.Kind.CODED,
            TrialError.kind("الخدمة غير متاحة مؤقتًا. حاول مجددًا بعد قليل. [SRV-503]"))
        assertEquals(TrialError.Kind.GENERIC, TrialError.kind(null as String?))
    }

    /** #13: the sign-in journey and the device move outlive a recreated screen (one model per activity). */
    @Test fun n13_sign_in_journey_outlives_recreation() {
        val login = src("ui/LoginScreen.kt")
        assertFalse("var journey by remember { mutableStateOf(AuthJourney.Idle) }" in login)
        assertFalse("var transferToken by remember { mutableStateOf<String?>(null) }" in login)
        assertTrue("var journey by flow::journey" in login && "var transferToken by flow::transferToken" in login)
        assertTrue("val scope = flow.scope" in login)
        assertTrue("ViewModelProvider(this)[LoginFlowModel::class.java]" in src("ui/MainActivity.kt"))
        val flow = LoginFlowModel()
        flow.journey = AuthJourney.DeviceTransfer
        flow.transferToken = "t"
        flow.reset()
        assertEquals(AuthJourney.Idle, flow.journey)
        assertEquals(null, flow.transferToken)
    }

    /** #19: the activation code typed on the account page survives a rotation, like its twin on the sign-in page. */
    @Test fun n19_activation_code_survives_recreation() {
        val screen = src("ui/SubscriptionScreen.kt")
        assertFalse("var activationCode by remember { mutableStateOf(\"\") }" in screen)
        assertTrue("var activationCode by rememberSaveable { mutableStateOf(\"\") }" in screen)
    }

    /** #21: a legacy pending zone's warm-up runs outside the zone page and is applied to the conditions as they are then. */
    @Test fun n21_pending_zone_activation_outlives_the_page() {
        val zone = EditableZone(name = "z", points = listOf(app.sabbaq.ui.map.GeoPoint(24.0, 46.0), app.sabbaq.ui.map.GeoPoint(24.1, 46.0),
            app.sabbaq.ui.map.GeoPoint(24.1, 46.1)), active = false, pending = true)
        val draft = FilterDraft().withZones(false, listOf(zone)).copy(minPrice = "30")
        val applied = ZoneActivation.applyTo(draft, ZoneActivation.Finished(false, zone.points, "z", ok = true, names = 3), maxActive = 0)!!
        val after = applied.first.zones(false).single()
        assertTrue(after.active)
        assertFalse(after.pending)
        assertEquals("an edit made meanwhile is kept", "30", applied.first.minPrice)
        assertEquals(null, ZoneActivation.applyTo(FilterDraft(), ZoneActivation.Finished(false, zone.points, "z", true, 0), 0))
        val page = src("ui/ZonesPage.kt").substringAfter("fun warmThenActivate(").substringBefore("fun warmNames(")
        assertFalse("ran on the page scope", "scope.launch" in page)
        assertTrue("ZoneActivation.start(isEx, zone)" in page)
        assertTrue("ZoneActivation.finished.collect" in src("ui/SettingsScreen.kt"))
    }

    /** #22: an offline zone search says it could not search, with a retry, instead of «nothing found». */
    @Test fun n22_offline_search_is_not_nothing_found() {
        assertTrue(SearchOutcome.unreachable(empty = true, online = false))
        assertFalse(SearchOutcome.unreachable(empty = true, online = true))
        assertFalse(SearchOutcome.unreachable(empty = false, online = false))
        assertTrue("online but the server gave no answer", SearchOutcome.unreachable(empty = true, online = true, reached = false))
        assertFalse("answered with nothing", SearchOutcome.unreachable(empty = true, online = true, reached = true))
        val page = src("ui/ZonesPage.kt")
        assertTrue("nothingFound = suggestions.isEmpty() && !searchUnreachable" in page)
        assertTrue("zone-search-unreachable" in page && "searchAttempt++" in page)
    }

    /** #23: a map with nothing to show opens in the driver's country, not always on Riyadh. */
    @Test fun n23_map_start_follows_the_country() {
        assertEquals(MapStart.AMMAN, MapStart.pick(null, null, "+962791234567"))
        assertEquals(MapStart.AMMAN, MapStart.pick(null, null, "phone-962791234567@users.sabbaq.invalid"))
        assertEquals(MapStart.RIYADH, MapStart.pick(null, null, "+966501234567"))
        assertEquals(MapStart.RIYADH, MapStart.pick(null, null, null))
        val fix = app.sabbaq.ui.map.GeoPoint(21.5, 39.2)
        assertEquals(fix, MapStart.pick(fix, MapStart.RIYADH, "+962791234567"))
        for (f in listOf("ui/ZonesPage.kt", "ui/ZoneTools.kt", "ui/ZoneConditions.kt"))
            assertFalse(f, "GeoPoint(24.7136, 46.6753)" in src(f))
    }

    /** #24: closing the zone editor with drawn corners asks first; an untouched editor closes at once. */
    @Test fun n24_zone_editor_asks_before_discarding() {
        val pts = listOf(app.sabbaq.ui.map.GeoPoint(1.0, 1.0), app.sabbaq.ui.map.GeoPoint(1.0, 2.0), app.sabbaq.ui.map.GeoPoint(2.0, 2.0))
        assertTrue(ZoneEditorDraft.changed(null, "", pts, emptyList()))
        assertFalse(ZoneEditorDraft.changed(null, "", emptyList(), emptyList()))
        val zone = EditableZone("z", true, pts)
        assertFalse(ZoneEditorDraft.changed(zone, "z", pts, emptyList()))
        assertTrue(ZoneEditorDraft.changed(zone, "z", pts.dropLast(1), emptyList()))
        val editor = src("ui/ZonesPage.kt").substringAfter("fun ZoneEditorDialog(").also { assertTrue(it.length > 1000) }
        assertFalse("Dialog(onDismissRequest = onDismiss" in editor)
        assertFalse("OutlinedButton(onClick = onDismiss)" in editor)
        assertTrue("zone-discard-yes" in editor)
    }

    /** #26: the smart destination's map is its own dialog; the dead include/exclude drawing modes are gone. */
    @Test fun n26_one_zone_map_dialog() {
        val conditions = src("ui/ZoneConditions.kt")
        assertFalse("ZoneMapMode" in conditions)
        assertFalse("fun ZoneMapDialog(" in conditions)
        assertTrue("internal fun HomePointDialog(" in conditions)
        assertTrue("fun ZoneMapDialog(" in src("ui/ZoneTools.kt"))
    }

    /** #27: location granted in the system settings and the fix's age are read again on return and every minute. */
    @Test fun n27_location_notice_reads_again() {
        val conditions = src("ui/ZoneConditions.kt")
        val access = conditions.substringAfter("private fun rememberLocationAccess(").substringBefore("return LocationAccess(")
        assertTrue("Lifecycle.Event.ON_RESUME" in access && "granted = DriverLocationTracker.hasPermission(context)" in access)
        val notice = conditions.substringAfter("internal fun ZoneLocationNotice(")
        assertFalse("    val fixAge = ZoneStore.fixAgeMs()\n" in notice)
        assertTrue("delay(LOCATION_AGE_TICK_MS)" in notice)
        assertEquals(60_000L, LOCATION_AGE_TICK_MS)
    }

    /** #28: the distance unit beside the zone steppers is in the driver's language. */
    @Test fun n28_km_unit_is_a_string_resource() {
        val conditions = src("ui/ZoneConditions.kt")
        assertFalse("\"km\", " in conditions)
        // The corridor, the overshoot, the proximity, and «أقصى بُعد للوجهة» (2026-12-04).
        assertEquals(4, Regex("stringResource\\(R\\.string\\.unit_km\\)").findAll(conditions).count())
    }

    /** #33: «إذن الميكروفون مطلوب» goes once the microphone is granted (on return, or when recording starts). */
    @Test fun n33_mic_denied_line_clears() {
        val media = src("ui/SupportMedia.kt")
        val start = media.substringAfter("fun startRecording()").substringBefore("val micPermission")
        assertTrue("micDenied = false" in start)
        assertTrue("Lifecycle.Event.ON_RESUME && micDenied" in media)
    }

    /** #35: a closed account still reaches the administration (public number fallback, and the support chat). */
    @Test fun n35_closed_account_reaches_the_administration() {
        assertEquals("962790000000", SupportContact.pick(null, "962790000000"))
        assertEquals("966500000000", SupportContact.pick("966500000000", "962790000000"))
        assertEquals(null, SupportContact.pick(" ", null))
        val page = src("ui/SubscriptionRequired.kt")
        assertTrue("SupportContact.pick(whatsapp, null) ?: SupportContact.whatsapp()" in page)
        assertTrue("subscription-closed-support" in page)
        assertTrue("whatsapp = SupportContact.whatsapp()" in src("ui/SupportScreen.kt"))
        assertTrue("onOpenSupport = { navigateTo(DriverDestination.Support) }" in src("ui/SettingsScreen.kt"))
    }

    /** #36: the waiting trial is tried again after a failed request; only the server's answer settles it. */
    @Test fun n36_waiting_trial_retries_after_a_network_failure() {
        assertFalse(TrialRetry.settled(Result.failure(java.io.IOException("Unable to resolve host"))))
        assertFalse(TrialRetry.settled(Result.failure(IllegalStateException("الخدمة غير متاحة مؤقتًا. [SRV-503]"))))
        assertTrue(TrialRetry.settled(Result.success(true)))
        assertTrue(TrialRetry.settled(Result.success(false)))
        assertTrue("the server refused it", TrialRetry.settled(Result.failure(IllegalStateException("تعذر بدء التجربة"))))
        val page = src("ui/SubscriptionRequired.kt")
        assertTrue("trialTried = TrialRetry.settled(started)" in page)
        assertFalse("                trialTried = true\n" in page)
    }

    /** #39: an update failure is said in words, and a file that failed its checks offers the download page. */
    @Test fun n39_update_failure_in_words() {
        assertEquals(UpdateFailure.Kind.FILE, UpdateFailure.of("hash_mismatch"))
        assertEquals(UpdateFailure.Kind.FILE, UpdateFailure.of("size_mismatch"))
        assertEquals(UpdateFailure.Kind.SIGNATURE, UpdateFailure.of("signature_mismatch"))
        assertEquals(UpdateFailure.Kind.NETWORK, UpdateFailure.of("http_503"))
        assertTrue(UpdateFailure.of("hash_mismatch").downloadPage)
        assertFalse(UpdateFailure.of("network").downloadPage)
        val banner = src("ui/FleetBanners.kt")
        assertFalse("R.string.upd_failed, p.reason" in banner)
        assertTrue("update-download-page" in banner)
    }

    /** #40: the forced-update verdict names the version and offers the update itself. */
    @Test fun n40_update_required_verdict_has_its_button() {
        val card = src("ui/DiagnosisCard.kt")
        assertTrue("v.code == \"gate_update_required\" -> DiagnosisAction.UPDATE" in card)
        assertFalse("R.string.upd_required_b, \"\")" in card)
        assertTrue("DiagnosisAction.UPDATE -> app.sabbaq.fleet.ApkUpdater.start(" in src("ui/SettingsScreen.kt"))
    }

    /** #42: every maker package the setup screens name is visible to the app (<queries>), or its launch fallback is null. */
    @Test fun n42_maker_packages_are_in_queries() {
        val manifest = File("../app/src/main/AndroidManifest.xml").readText()
        val named = Regex("\"((?:com|ee|me)\\.[a-z0-9_]+(?:\\.[a-z0-9_]+)*)\"")
            .findAll(src("ui/DeviceSetupUi.kt") + src("ui/PowerSetup.kt")).map { it.groupValues[1] }
            .filter { p -> p.split('.').size in 2..4 && p.split('.').none { it.first().isUpperCase() } }
            .filterNot { it.contains("intent") || it.contains("action") }
            .toSet()
        assertTrue("com.cyin.himgr" in named && "com.transsion.security" in named)
        for (p in named) assertTrue(p, "<package android:name=\"$p\" />" in manifest)
    }

    /** #43: every map says when its tiles failed (with a retry), and a failed city-map download is said too. */
    @Test fun n43_map_failure_is_said_on_every_map() {
        for (f in listOf("ui/ZonesPage.kt", "ui/ZoneTools.kt", "ui/ZoneConditions.kt"))
            assertTrue(f, "MapFailedNotice(map)" in src(f))
        assertTrue("map.loadFailed" in src("ui/map/MapFailedNotice.kt"))
        assertTrue("is MapPackStore.Status.Failed ->" in src("ui/map/MapPackLine.kt"))
    }

    /** #45: the platforms' «مثبت/غير مثبت» is read again on return, not once per composition. */
    @Test fun n45_platform_presence_reads_again() {
        val platforms = src("ui/SupportedPlatforms.kt")
        assertFalse("remember { runCatching { SupportedPlatforms.presence(context) }" in platforms)
        // Read on the IO threads at start and on every return since Gemini 279 #78.
        assertTrue("LifecycleEvent.ON_RESUME) { resumes++ }" in platforms.replace("Lifecycle.Event", "LifecycleEvent"))
        assertTrue("produceState(emptyMap(), detect, resumes) { value = read() }" in platforms)
        assertEquals(2, Regex("rememberPresence\\(").findAll(platforms).count() - 1)
    }
}
