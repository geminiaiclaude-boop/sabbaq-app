package app.sabbaq.admin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit report 05 (the administration app): each finding fixed, held by what the code must keep saying. */
class AuditReport05Test {
    private fun src(path: String) = File("src/main/java/app/sabbaq/$path").readText().replace("\r\n", "\n")
    private fun client(path: String) = File("../client/src/main/java/app/sabbaq/$path").readText().replace("\r\n", "\n")

    /** H-01: the shell's bell and a tapped notification's inbox wait for the panel to be confirmed and unlocked. */
    @Test fun h01_bell_waits_for_the_unlocked_panel() {
        val activity = src("admin/AdminActivity.kt")
        assertTrue("isAuthenticated = session.route == AdminRoute.PANEL && panelOpen," in activity)
        assertTrue("onOpenChange = { panelOpen = it }," in activity)
        val panel = src("ui/admin/AdminPanel.kt")
        assertTrue("LaunchedEffect(covered) { onOpenChange(!covered) }" in panel)
        assertTrue("onDispose { AdminToast.reset(); onOpenChange(false) }" in panel)
    }

    /** H-02: a phone with a screen lock whose confirmation cannot be shown keeps the panel locked. */
    @Test fun h02_device_confirm_fails_closed() {
        val panel = src("ui/admin/AdminPanel.kt").substringAfter("private fun rememberDeviceConfirm(").substringBefore("private fun AdminCentered(")
        assertTrue("if (intent == null) latestUnavailable.value()" in panel)
        assertTrue(".onFailure { latestUnavailable.value() }" in panel)
        assertFalse(".onFailure { latest.value() }" in panel)
    }

    /** H-04: a role that could not be read is a failed check, never «full» (its behaviour: Gemini279AdminBehaviourTest). */
    @Test fun h04_unread_role_is_not_full() {
        val panel = src("ui/admin/AdminPanel.kt")
        assertTrue("app.sabbaq.admin.AdminAccess.resolve(result.getOrNull(), role?.isSuccess, accessFailure)" in panel)
        assertFalse("AdminRoles.of(app.sabbaq.admin.AdminRepository.myRole().getOrNull())" in panel)
    }

    /** H-05: a renewal lost to the network is OFFLINE; SESSION means the server refused, so the panel no longer guesses. */
    @Test fun h05_session_means_refused() {
        val call = client("network/SupabaseClient.kt").substringAfter("private suspend fun <T> featureCall(").substringBefore("\n    }\n")
        assertTrue("if (sessions.snapshot() != null) return Result.failure(FeatureException(FeatureFailure.OFFLINE))" in call)
        assertFalse("SupabaseClient.hasSavedSession()) access = Access.FAILED" in src("ui/admin/AdminPanel.kt"))
    }

    /** H-03: the codes list is a function the payments role may call, not a table read it is refused. */
    @Test fun h03_codes_list_is_a_function() {
        val repo = src("admin/AdminRepository.kt").substringAfter("suspend fun codes(offset: Int").substringBefore("suspend fun ")
        assertTrue("AdminNetwork.adminRpc(\"admin_list_codes\"" in repo)
        assertFalse("adminRead(\"activation_codes\"" in repo)
    }

    /** H-06: the panel's role lists are the server's grants, name for name, across every migration. */
    @Test fun h06_role_functions_match_the_server() {
        val grants = mutableMapOf<String, MutableSet<String>>()
        File("../supabase/migrations").listFiles()!!.filter { it.name.endsWith(".sql") }.sortedBy { it.name }.forEach { f ->
            val text = f.readText()
            Regex("""\('(support|payments)', '((?:admin_[a-z_]+)|is_admin)'\)""").findAll(text).forEach {
                grants.getOrPut(it.groupValues[1]) { mutableSetOf() }.add(it.groupValues[2])
            }
            // A later migration takes names out of every role (0137, audit 14 D-01).
            Regex("""delete from private\.admin_role_functions where fn in \(([^)]*)\)""").findAll(text).forEach { m ->
                val gone = Regex("""'([a-z_]+)'""").findAll(m.groupValues[1]).map { it.groupValues[1] }.toSet()
                grants.values.forEach { it.removeAll(gone) }
            }
        }
        assertTrue(grants["support"] == app.sabbaq.ui.admin.AdminRoles.FUNCTIONS["support"])
        assertTrue(grants["payments"] == app.sabbaq.ui.admin.AdminRoles.FUNCTIONS["payments"])
    }

    /** H-06: what each role is shown is what it may call. */
    @Test fun h06_buttons_follow_the_role() {
        val r = app.sabbaq.ui.admin.AdminRoles
        val a = app.sabbaq.ui.admin.AdminRoles.Ability.entries
        for (ability in a) assertTrue(r.can(r.FULL, ability))
        assertTrue(r.can(r.PAYMENTS, app.sabbaq.ui.admin.AdminRoles.Ability.GRANT_DAYS))
        assertFalse(r.can(r.SUPPORT, app.sabbaq.ui.admin.AdminRoles.Ability.GRANT_DAYS))
        assertFalse(r.can(r.PAYMENTS, app.sabbaq.ui.admin.AdminRoles.Ability.ACCOUNT))
        assertFalse(r.can(r.SUPPORT, app.sabbaq.ui.admin.AdminRoles.Ability.ZONE_LIMIT))
        assertFalse(r.can(r.PAYMENTS, app.sabbaq.ui.admin.AdminRoles.Ability.JOURNEY))
        assertFalse(r.can(r.SUPPORT, app.sabbaq.ui.admin.AdminRoles.Ability.FILE_CLEANUP))
        assertFalse(r.notifies(r.SUPPORT))
        assertFalse(r.diagnoses(r.PAYMENTS))
        assertFalse(r.reaches(r.SUPPORT, app.sabbaq.ui.admin.HomeTarget.Revenue))
        assertTrue(r.reaches(r.PAYMENTS, app.sabbaq.ui.admin.HomeTarget.PaymentRequests))
        val drivers = src("ui/admin/AdminDriversSection.kt")
        listOf("EXPORT_DRIVERS", "RENEW_EXPIRED", "PHONE", "REFERRAL_CODE", "ZONE_LIMIT", "RESET_DEVICE", "JOURNEY", "ACCOUNT").forEach {
            assertTrue(it, "AdminRoles.Ability.$it)" in drivers)
        }
        assertTrue("!AdminRoles.can(session.role, AdminRoles.Ability.FILE_CLEANUP)" in src("ui/admin/AdminPanel.kt"))
    }

    /** H-07: the inbox job checks the permission, stops without a session or the role, and leaves nothing after sign-out. */
    @Test fun h07_inbox_job_lifecycle() {
        val job = src("admin/AdminInboxJob.kt")
        assertTrue("areNotificationsEnabled()) return" in job)
        // The steps themselves run in Gemini279AdminBehaviourTest (no session, not an administrator, a network failure).
        assertTrue("override fun hasSavedSession() = SupabaseClient.hasSavedSession()" in job)
        assertTrue("override fun onDestroy() {\n        scope.cancel()" in job)
        assertTrue("manager.notify(tag, BASE_ID, n)" in job)
        assertFalse("0xFFF" in job)
        val activity = src("admin/AdminActivity.kt")
        assertTrue("AdminRoute.SIGN_IN -> AdminInboxJob.signedOut(this@AdminActivity)" in activity)
        assertTrue("LaunchedEffect(panelOpen) { if (panelOpen) AdminInboxJob.schedule(this@AdminActivity) }" in activity)
        assertTrue("NotificationCenter.init(this, accountRules = false)" in src("admin/AdminApp.kt"))
    }

    /** M-01: the push library's remaining parts and the map library's Vulkan requirement are not shipped in this app. */
    @Test fun m01_manifest_without_push_parts() {
        val m = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android.permission.WAKE_LOCK\" tools:node=\"remove\"" in m)
        assertTrue("android.hardware.vulkan.version\" android:required=\"false\"" in m)
        // I-01: the push library is the drivers' app's, so this app merges none of Firebase or its transport.
        assertFalse("com.google.firebase" in m)
        assertFalse("datatransport" in m)
        val client = File("../client/build.gradle.kts").readText()
        assertTrue("compileOnly(libs.firebase.messaging)" in client)
        assertFalse(Regex("""^\s*(implementation|api)\(libs\.firebase\.messaging\)""", RegexOption.MULTILINE).containsMatchIn(client))
        assertTrue("implementation(libs.firebase.messaging)" in File("../app/build.gradle.kts").readText())
        assertFalse("firebase" in File("build.gradle.kts").readText())
        assertTrue("-dontwarn com.google.firebase.**" in File("proguard-rules.pro").readText())
        // The built APK is held by scripts/check_admin_apk.py (audit 05 I-04).
        assertTrue(File("../scripts/check_admin_apk.py").readText().contains("FORBIDDEN_COMPONENT_PREFIXES"))
    }

    /** M-02: «0» ends the promotion, as its label says, and is not refused. */
    @Test fun m02_zero_ends_the_promotion() {
        val p = src("ui/admin/AdminPaymentsCard.kt")
        assertTrue("(AdminInputs.normalizeDigits(promoDays).trim().toIntOrNull() ?: -1) !in 0..365" in p)
        assertTrue("put(\"promo_ends_at\", JsonNull)" in p)
    }

    /** M-03: a failed first load ends in a retry or says so, and no failure is swallowed. */
    @Test fun m03_failures_have_a_way_out() {
        assertTrue("admin-stats-retry" in src("ui/admin/AdminStatsSection.kt"))
        assertTrue("list == null && notice != null -> SabbaqButton(" in src("ui/admin/AdminControlCards.kt"))
        // The engine list's failed load is its own state with a retry (audit 21 MED-03.3).
        assertTrue("if (list == null && policiesFailed) {" in src("ui/admin/AdminEngineSection.kt"))
        val support = src("ui/admin/AdminSupportSection.kt")
        assertFalse("AdminRepository.react(id, reaction).getOrNull() == true" in support)
        assertTrue("stringResource(R.string.ad_load_failed_retry)" in support)
        assertFalse("{ scheduled = it }, { session.failureOf(it, \"\") }" in src("ui/admin/AdminNotificationsSection.kt"))
    }

    /** M-04: the drivers' refresh runs only on screen, and loaders lock an idle panel before they read. */
    @Test fun m04_no_background_refresh() {
        val d = src("ui/admin/AdminDriversSection.kt")
        assertTrue("tableLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED)" in d)
        assertTrue("if (session.lockIfIdle()) break" in src("ui/admin/AdminSupportSection.kt"))
        assertTrue("session.lockIfIdle()" in src("ui/admin/AdminPanel.kt"))
    }

    /** M-05: the support cache is cleared under its write lock, off the main thread. */
    @Test fun m05_support_cache_cleared_under_the_lock() {
        val f = client("support/SupportFiles.kt").substringAfter("fun clear() {").substringBefore("\n    }")
        assertTrue("sweeper.launch { mutex.withLock {" in f)
        assertTrue("generation.incrementAndGet()" in f)
    }

    /** M-06: the contact link's limit is the server's, 2048 bytes. */
    @Test fun m06_contact_link_limit_is_the_servers() {
        assertTrue(AdminInputs.isHttpsContact("https://wa.me/966500000000?text=" + "a".repeat(1500)))
        assertFalse(AdminInputs.isHttpsContact("https://wa.me/966500000000?text=" + "a".repeat(2100)))
    }

    /** M-07: the notifications permission is asked once per install, and a grant raises what waits. */
    @Test fun m07_notifications_asked_once() {
        val a = src("admin/AdminActivity.kt")
        assertTrue("askedPrefs.edit().putBoolean(\"notifications_asked\", true).apply()" in a)
        assertTrue("if (granted) inboxScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { AdminInboxJob.sync(this@AdminActivity) } }" in a)
    }

    /** M-08: a list or an export at its server limit says so. */
    @Test fun m08_capped_lists_say_so() {
        assertTrue("AdminCapNote(list.size, app.sabbaq.admin.AdminRepository.NOTIFICATIONS_CAP)" in src("ui/admin/AdminNotificationsSection.kt"))
        assertTrue("AdminCapNote(it.size, AdminFleet.SAMPLES_CAP)" in src("ui/admin/AdminFleetCards.kt"))
        // Paged on the server since 0138 (audit 15): every request is reachable, so no cap is said.
        assertTrue("page(f.status, f.search, f.rows.size, f.country)" in src("admin/AdminActionGate.kt"))
        assertTrue("n >= AdminRepository.EXPORT_DRIVERS_CAP" in src("ui/admin/AdminDriversSection.kt"))
        val sql = File("../supabase/migrations").listFiles()!!.filter { it.name.endsWith(".sql") }.joinToString("\n") { it.readText() }
        assertTrue("limit 20000" in sql)
    }

    /** M-09: no drivers' keep rules in this app, and its sign-in never turns into a driver's sign-up. */
    @Test fun m09_no_driver_parts() {
        val rules = File("proguard-rules.pro").readText()
        assertFalse("SabbaqA11yService" in rules)
        assertFalse("RemoteEngine" in rules)
        val login = client("ui/LoginScreen.kt")
        assertTrue("if (restrictedSignIn) { errorMessage = restricted?.refused; return@launch }" in login)
    }

    /** N-01: a number typed with Arabic-Indic digits is read, never dropped to 0. */
    @Test fun n01_arabic_digits_are_read() {
        assertTrue(AdminInputs.digits("٢٠") == "20")
        assertTrue(AdminInputs.digits("۹٦٦ 5x") == "9665")
        File("src/main/java").walkTopDown().filter { it.name.endsWith(".kt") }.forEach {
            assertFalse(it.name, "filter(Char::isDigit)" in it.readText())
        }
    }

    /** N-02: one malformed row does not drop the transfer requests or the countries' settings. */
    @Test fun n02_tolerant_payment_parsing() {
        val rows = AdminPayments.parseAdminRequests("""[null, {"id": 7, "driver_id": "d", "status": "pending"}]""")
        assertTrue(rows.size == 1 && rows[0].id == 7L)
        val s = AdminPayments.parseSettings("""{"countries": {"SA": {"enabled": true, "price_month": 100}, "JO": 5}, "pending": 1}""")
        assertTrue(s.countries.keys == setOf("SA"))
    }

    /** N-03, N-04: the gate is ordered by time, and a reading failure is known by its reason. */
    @Test fun n03_n04_diagnosis_structure() {
        val d = src("admin/AdminDiagnostics.kt")
        assertFalse("gate.atRaw >= progress.atRaw" in d)
        assertFalse("advice.startsWith(" in d)
        assertTrue(AdminDiagnostics.READING_FAILURES == setOf("fare_missing", "price_missing", "destination_missing"))
    }

    /** N-05: counts and totals past Int are read and written whole. */
    @Test fun n05_long_counts() {
        val o = kotlinx.serialization.json.Json.parseToJsonElement("""{"n": 3000000000, "r": true}""") as kotlinx.serialization.json.JsonObject
        assertTrue(o.long("n") == 3_000_000_000L)
        assertTrue(app.sabbaq.payments.Payments.money(3_000_000_050L) == "30000000.50")
        assertFalse("int(key)?.toLong()" in src("admin/AppStats.kt"))
        assertFalse("coerceAtMost(Int.MAX_VALUE.toLong())" in src("ui/admin/AdminControlCards.kt"))
    }

    /** N-06: the saved zones are parsed once per policy. */
    @Test fun n06_zones_parsed_once() {
        val z = src("ui/admin/AdminZonesCard.kt")
        assertTrue("val savedByTab = androidx.compose.runtime.remember(policy) {" in z)
    }

    /** N-07: a retried guidance sends only the groups not yet sent, and the policy's save says what it does. */
    @Test fun n07_guide_retry_and_policy_words() {
        val j = src("ui/admin/AdminJourneyPage.kt")
        assertTrue("if (step in sentGroups) continue" in j)
        assertTrue("val sent = sentGroups.values.sum()" in j)
        assertFalse("في عملية واحدة" in src("ui/admin/AdminPolicySection.kt"))
    }

    /** D-02: no dead label or unused language parameter is left. */
    @Test fun d02_dead_symbols_removed() {
        assertFalse("fun label(): String = when (this)" in src("ui/admin/AdminPolicySection.kt"))
        assertFalse("private fun FindingLine(f: app.sabbaq.admin.ComplaintAssistant.Finding, ar: Boolean)" in src("ui/admin/AdminDriversSection.kt"))
    }
}
