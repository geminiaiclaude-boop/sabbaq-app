package app.sabbaq.admin

import app.sabbaq.support.SupportDelivery
import app.sabbaq.support.SupportMessage
import app.sabbaq.support.SupportSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.async
import org.junit.Test
import java.io.File

/** Gemini's unified review (279 items), the administration app. */
class Gemini279AdminTest {
    private val repo = File("..").canonicalFile
    private fun src(path: String) = File(repo, path).readText()

    /** #29 (audit 23 C-04): the driver's read mark is read and shown by the administration alone. */
    @Test fun n29_the_drivers_read_mark_is_the_administrations() {
        assertEquals(5_000L, AdminSupportRead.at("1970-01-01T00:00:05Z"))
        assertNull(AdminSupportRead.at("yesterday"))
        assertNull(AdminSupportRead.at(null))
        assertTrue(AdminSupportRead.readByDriver(SupportMessage("a", SupportSender.ADMIN, "x", 4_000), 5_000))
        assertFalse(AdminSupportRead.readByDriver(SupportMessage("b", SupportSender.ADMIN, "x", 6_000), 5_000))
        assertFalse("a driver's message is never «read by the driver»",
            AdminSupportRead.readByDriver(SupportMessage("c", SupportSender.DRIVER, "x", 1_000), 5_000))
        assertFalse(AdminSupportRead.readByDriver(SupportMessage("d", SupportSender.ADMIN, "x", 1_000, SupportDelivery.SENDING), 5_000))
        assertFalse(AdminSupportRead.readByDriver(SupportMessage("e", SupportSender.ADMIN, "x", 1_000), null))
        val shared = src("client/src/main/java/app/sabbaq/support/SupportConversation.kt")
        assertFalse(shared.contains("driver_read_at") || shared.contains("driverReadAt"))
    }
}

/** #35 (0178): the timing card shows the tap's whole time from the ride app's event, and nothing for builds without it. */
class Gemini279TimingE2eTest {
    private fun report(extra: String) = TimingReport.parse(kotlinx.serialization.json.Json.parseToJsonElement(
        """{"days":7,"apps":[{"provider":"jeeny","taps":40,"drivers":3,"tap_p50":250,"tap_p90":880$extra}]}""") as kotlinx.serialization.json.JsonObject)

    @Test fun n35_the_event_to_tap_line() {
        val with = report(",\"e2e_taps\":30,\"e2e_p50\":270,\"e2e_p90\":910").apps.single()
        assertEquals(30L, with.e2eTaps)
        assertTrue(TimingReport.rows(with).any { it.second.contains("270") && it.second.contains("910") })
        val without = report("").apps.single()
        assertEquals(0L, without.e2eTaps)
        assertEquals(TimingReport.rows(without).size + 1, TimingReport.rows(with).size)
    }
}

/** #43 (audit 05 I-04): the panel's access, the inbox job's steps and the payment form run, not read as text. */
class Gemini279AdminBehaviourTest {
    private val S = app.sabbaq.network.SupabaseClient.FeatureFailure.SESSION
    private val O = app.sabbaq.network.SupabaseClient.FeatureFailure.OFFLINE

    @Test fun n43_access_is_decided_by_answers() {
        assertEquals(AdminAccess.Access.GRANTED, AdminAccess.resolve(true, true, null))
        assertEquals("an unread role is no grant", AdminAccess.Access.FAILED, AdminAccess.resolve(true, false, O))
        assertEquals("a refused session is a denial", AdminAccess.Access.DENIED, AdminAccess.resolve(true, false, S))
        assertEquals(AdminAccess.Access.DENIED, AdminAccess.resolve(false, null, null))
        assertEquals("the network lost is a retry, not a sign-out", AdminAccess.Access.FAILED, AdminAccess.resolve(null, null, O))
        assertEquals(AdminAccess.Access.DENIED, AdminAccess.resolve(null, null, S))
    }

    private class Fake(var saved: Boolean = true, val resumed: Boolean? = true, val admin: Boolean? = true, val refreshed: Boolean = true) :
        AdminInboxJob.Companion.Steps {
        var cancelled = 0; var raised = 0
        override fun hasSavedSession() = saved
        override suspend fun resume() = resumed
        override suspend fun isAdmin() = admin
        override suspend fun refreshInbox() = refreshed
        override fun cancel() { cancelled++ }
        override fun raiseNew() { raised++ }
    }

    @Test fun n43_the_inbox_job_runs_its_steps() = kotlinx.coroutines.runBlocking {
        Fake().let { assertEquals(AdminInboxJob.Outcome.DONE, AdminInboxJob.runSteps(it)); assertEquals(1, it.raised); assertEquals(0, it.cancelled) }
        Fake(saved = false).let { assertEquals(AdminInboxJob.Outcome.SIGNED_OUT, AdminInboxJob.runSteps(it)); assertEquals(1, it.cancelled); assertEquals(0, it.raised) }
        Fake(resumed = null).let { assertEquals("a network failure retries", AdminInboxJob.Outcome.RETRY, AdminInboxJob.runSteps(it)); assertEquals(0, it.cancelled) }
        Fake(admin = false).let { assertEquals("no longer an administrator", AdminInboxJob.Outcome.SIGNED_OUT, AdminInboxJob.runSteps(it)); assertEquals(1, it.cancelled); assertEquals(0, it.raised) }
        Fake(admin = null).let { assertEquals(AdminInboxJob.Outcome.RETRY, AdminInboxJob.runSteps(it)) }
        Fake(refreshed = false).let { assertEquals(AdminInboxJob.Outcome.RETRY, AdminInboxJob.runSteps(it)); assertEquals(0, it.raised) }
    }

    @Test fun n43_zero_promotion_days_end_it_and_366_is_refused() {
        val form = mapOf("price_month" to "20", "promo_days" to "0", "account_name" to "x", "iban" to "")
        assertNull(app.sabbaq.ui.admin.validate("SA", form, enabled = false, ar = false))
        assertNull("Arabic-Indic digits too", app.sabbaq.ui.admin.validate("SA", form + ("promo_days" to "٣٠"), enabled = false, ar = false))
        assertTrue(app.sabbaq.ui.admin.validate("SA", form + ("promo_days" to "366"), enabled = false, ar = false) != null)
    }
}

/** #81 (audit 05 M-01): the Wi-Fi state nobody reads is removed from both apps, and the built admin APK is checked for it. */
class Gemini279ManifestTest {
    private val repo = java.io.File("..").canonicalFile
    @Test fun n81_no_wifi_state_and_the_locale_service_is_declared() {
        for (m in listOf("admin/src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")) {
            assertTrue(m, java.io.File(repo, m).readText().contains("android.permission.ACCESS_WIFI_STATE\" tools:node=\"remove\""))
        }
        assertTrue(java.io.File(repo, "admin/src/main/AndroidManifest.xml").readText().contains("androidx.appcompat.app.AppLocalesMetadataHolderService"))
        assertTrue(java.io.File(repo, "scripts/check_admin_apk.py").readText().contains("\"android.permission.ACCESS_WIFI_STATE\""))
    }
}

/** Owner 2026-12-02: the remote engine's shadow comparison is shown in words, per policy, with what differed. */
class ShadowComparisonTest {
    @Test fun the_report_reads_and_says_what_differed() {
        val rows = AdminEngine.shadowRows("""[{"tag":"ep7","agree":240,"differ":10,"devices":5,"ms_p50":18,"fields":{"price":6,"decision":4}}]""")
        val r = rows.single()
        org.junit.Assert.assertEquals(96, r.agreePct)
        val (first, second) = AdminEngine.shadowLines(r, ar = true)
        assertTrue(first, "96%" in first && "240 من 250" in first && "18 م.ث" in first)
        assertTrue(second.orEmpty(), second.orEmpty().startsWith("اختلفت في: الأجرة 6") && "القرار" in second.orEmpty())
        assertTrue(AdminEngine.shadowRows("[]").isEmpty())
        assertTrue(java.io.File("../supabase/migrations/0189_code_shadow_report.sql").readText().contains("function public.admin_code_shadow_report("))
    }
}

/** #178 (audit 18 C2): the recent-apps picture is hidden before Android 13 too, and a phone with no lock is sent to set one. */
class Gemini279LockTest {
    private val repo = java.io.File("..").canonicalFile
    @Test fun n178_recents_hidden_on_old_android_and_the_lock_settings_offered() {
        val activity = java.io.File(repo, "admin/src/main/java/app/sabbaq/admin/AdminActivity.kt").readText()
        assertTrue(Regex("""override fun onPause\(\)[\s\S]{0,200}SDK_INT < 33\) window.addFlags\(android.view.WindowManager.LayoutParams.FLAG_SECURE\)""").containsMatchIn(activity))
        assertTrue(Regex("""override fun onResume\(\)[\s\S]{0,200}SDK_INT < 33\) applySecureScreen\(this\)""").containsMatchIn(activity))
        val panel = java.io.File(repo, "admin/src/main/java/app/sabbaq/ui/admin/AdminPanel.kt").readText()
        assertTrue(panel.contains("Settings.ACTION_SECURITY_SETTINGS") && panel.contains("\"admin-gate-security\""))
    }
}

/** #180 (audit 18 H2): each notice opens its own target, and a job ended in the background takes its notices with it. */
class Gemini279InboxJobTest {
    @Test fun n180_each_notice_has_its_own_request_code() {
        val a = AdminInboxJob.requestCode("1b9d6bcd-bbfd-4b2d-9b5d-ab8dfbbd4bed")
        val b = AdminInboxJob.requestCode("6ec0bd7f-11c0-43da-975e-2a8ad9ebae0b")
        assertTrue(a != b)
        assertEquals(a, AdminInboxJob.requestCode("1b9d6bcd-bbfd-4b2d-9b5d-ab8dfbbd4bed"))
        val src = java.io.File("../admin/src/main/java/app/sabbaq/admin/AdminInboxJob.kt").readText()
        assertTrue(src.contains("override fun cancel() = signedOut(context)"))
        assertTrue(src.contains("IMPORTANCE_NONE"))
    }
}

/** #186 (audit 18 F2): the home poll stops with no network and starts again the moment it returns. */
class Gemini279HomePollTest {
    @Test fun n186_home_poll_follows_the_network() {
        val panel = java.io.File("../admin/src/main/java/app/sabbaq/ui/admin/AdminPanel.kt").readText()
        assertTrue(panel.contains("LaunchedEffect(lifecycleOwner, homeReload, session.locked, online)"))
        assertTrue(panel.contains("if (session.locked != null || !online) return@LaunchedEffect"))
    }
}

/** #189 (audit 19 C-01): signing out of the administration app takes the reply attachments staged in support_out. */
class Gemini279SignOutFilesTest {
    @Test fun n189_sign_out_clears_the_staged_attachments() {
        val activity = java.io.File("../admin/src/main/java/app/sabbaq/admin/AdminActivity.kt").readText()
        val signOut = activity.substringAfter("fun signOut(").substringBefore("fun denied(")
        assertTrue(signOut.contains("app.sabbaq.support.SupportRepository.clear()"))
        val repo = java.io.File("../client/src/main/java/app/sabbaq/support/SupportRepository.kt").readText()
        assertTrue(repo.substringAfter("fun clear() = synchronized(lock) {").substringBefore("\n    }").contains("SupportFiles.clear()"))
    }
}

/** #190 (audit 19 C-03): older messages fetched for one driver never land in another driver's conversation. */
class Gemini279OlderMessagesTest {
    @Test fun n190_older_messages_belong_to_the_open_conversation() {
        val src = java.io.File("../admin/src/main/java/app/sabbaq/ui/admin/AdminSupportSection.kt").readText()
        assertTrue(src.contains("if (stillOpen()) { older = (list + older)"))
    }
}

/** #192 (audit 19 H-04): ending or blocking keeps one id across retries, as extending does. */
class Gemini279ClientIdTest {
    @Test fun n192_end_and_block_keep_one_id_across_retries() {
        val src = java.io.File("../admin/src/main/java/app/sabbaq/ui/admin/AdminDriversSection.kt").readText()
        assertTrue(src.contains("AdminRepository.endAccess(driverId, note, endId).onSuccess { endId = AdminRepository.newClientId() }"))
        assertTrue(src.contains("AdminRepository.blockAccount(driverId, note, blockId).onSuccess { blockId = AdminRepository.newClientId() }"))
    }
}

/** #200 (audit 20 M-01): reversing a transfer takes back paid time, so it is confirmed as destructive. */
class Gemini279RefundTest {
    @Test fun n200_refund_is_destructive() {
        val src = java.io.File("../admin/src/main/java/app/sabbaq/ui/admin/AdminPaymentsCard.kt").readText()
        assertTrue(src.substringAfter("refunding?.let { r ->").substringBefore("\n    }").contains("destructive = true"))
    }
}

/** #208 (audit 21 HIGH-04): the profile before the published one comes back as a draft with the next version. */
class Gemini279ProfileHistoryTest {
    @Test fun n208_previous_profile_is_a_draft_above_the_published_version() {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(
            "{\"version\":3,\"enabled\":false,\"body\":{\"id\":\"jeeny\",\"version\":3,\"packages\":[\"x\"]}}") as kotlinx.serialization.json.JsonObject
        val (text, enabled) = AdminRepository.previousDraft(o, published = 4)!!
        val body = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        assertEquals("5", body["version"].toString())
        assertEquals("\"jeeny\"", body["id"].toString())
        assertFalse(enabled)
        assertNull(AdminRepository.previousDraft(kotlinx.serialization.json.JsonObject(emptyMap()), 4))
        assertTrue(java.io.File("../supabase/migrations/0192_ride_profile_history.sql").readText().contains("insert into private.ride_profile_history"))
    }
}

/** #195 (audit 19 N-07): a date picked on the calendar becomes the day offset the server takes; a time reads back. */
class Gemini279SendPickerTest {
    private fun src(path: String) = File(File("..").canonicalFile, path).readText()
    @Test fun n195_picked_date_and_time() {
        val today = java.time.LocalDate.of(2026, 12, 2)
        assertEquals(0, app.sabbaq.ui.admin.SendTime.dayOffset(today, today))
        assertEquals(30, app.sabbaq.ui.admin.SendTime.dayOffset(today, today.plusDays(30)))
        assertNull(app.sabbaq.ui.admin.SendTime.dayOffset(today, today.minusDays(1)))
        assertNull(app.sabbaq.ui.admin.SendTime.dayOffset(today, today.plusDays(90)))
        assertEquals(21 to 30, app.sabbaq.ui.admin.SendTime.parts("21:30"))
        assertNull(app.sabbaq.ui.admin.SendTime.parts("9pm"))
    }

    /** #207, #211: the heavier screens' state and load rules live in plain holders a JVM test drives without a screen. */
    @Test fun n207_n211_screen_state_holders() = kotlinx.coroutines.runBlocking {
        // Diagnosis: an older read finishing after a newer one never replaces it.
        val telemetry = app.sabbaq.ui.admin.AdminTelemetryState()
        val slow = kotlinx.coroutines.CompletableDeferred<Result<Int>>()
        val older = this.async { telemetry.show({ slow.await() }) { error("an older answer is never shown") } }
        kotlinx.coroutines.yield()
        val newer = telemetry.show({ Result.failure<Int>(IllegalStateException("x")) }) { error("not shown") }
        assertTrue(newer!!.isFailure && telemetry.failed && telemetry.view == null)
        slow.complete(Result.success(1))
        assertNull("the older answer is dropped", older.await())
        assertTrue(telemetry.failed && !telemetry.busy)

        // Statistics: the builds first when no tab is known; a build tab shows only its own numbers.
        val build = StatsBuild("2.1", running = true, devices = 3L)
        val stats = app.sabbaq.ui.admin.AdminStatsState({ Result.success(listOf(build)) }, { _, _ -> error("the fleet is not asked before the first build's tab") })
        val first = stats.load(7, "") { "failed" }
        assertEquals("the first build's tab comes from the cheap list", "2.1", first)
        assertEquals(listOf(build), stats.builds)
        assertNull(stats.stats)
        assertFalse(stats.busy)
        val failing = app.sabbaq.ui.admin.AdminStatsState({ Result.success(emptyList()) }, { _, _ -> Result.failure(IllegalStateException("x")) })
        failing.load(7, StatsTabs.FLEET) { "failed: ${it.message}" }
        assertEquals("failed: x", failing.failure)

        // Engine: one action at a time; a failed read keeps the list on screen.
        var reads = 0
        val engine = app.sabbaq.ui.admin.AdminEngineState({ if (reads++ == 0) Result.success(emptyList()) else Result.failure(IllegalStateException("x")) }, { Result.success(emptyList()) })
        engine.load()
        assertEquals(emptyList<EnginePolicyRow>(), engine.policies)
        val (failed, _) = engine.load()
        assertTrue(failed != null && engine.policiesFailed && engine.policies != null)
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        val running = this.async { engine.act { hold.await() } }
        kotlinx.coroutines.yield()
        assertTrue(engine.busy)
        assertFalse("a second action while one runs is refused", engine.act { })
        hold.complete(Unit); assertTrue(running.await()); assertFalse(engine.busy)

        // Codes: the newest page asked wins; a failed page says so and keeps the rows.
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val codes = app.sabbaq.ui.admin.AdminCodesStateHolder({ Result.failure(IllegalStateException("x")) }, { Result.failure(IllegalStateException("x")) },
            { o, _ -> if (o == 0) { gate.await(); Result.success(AdminPageOf(listOf(AdminCode("OLD", 30, null, null, false, null)), 0, false)) }
                      else Result.success(AdminPageOf(listOf(AdminCode("NEW", 30, null, null, false, null)), 50, true)) })
        codes.loadSummary()
        assertTrue(codes.statsFailed)
        val stale = this.async { codes.loadPage(0, AdminRepository.CodeFilter()) }
        kotlinx.coroutines.yield()
        assertTrue(codes.loadPage(50, AdminRepository.CodeFilter())!!.isSuccess)
        gate.complete(Unit)
        assertNull(stale.await())
        assertEquals(listOf("NEW"), codes.codes!!.map { it.code })
        assertTrue(codes.hasMore && !codes.loading)

        // Zones: switching country keeps an edited list as a draft and shows the other country's saved one.
        val policy = AdminZones.Policy(1, 3, 2.0, mapOf("SA" to AdminZones.Country(true, "[]"), "JO" to AdminZones.Country(false, "[]")))
        val zones = app.sabbaq.ui.admin.AdminZonesStateHolder { Result.success(policy) }
        assertNull(zones.load())
        assertEquals("3", zones.maxZones)
        assertTrue(zones.enabled)
        zones.enabled = false
        zones.switchCountry("JO")
        assertEquals("JO", zones.country)
        assertTrue("SA" in zones.drafts)
        zones.switchCountry("SA")
        assertFalse("the draft comes back", zones.enabled)
    }

    /** #193: the driver page's three reads go out together; a card takes the page's read once, then reads by itself. */
    @Test fun n193_the_driver_page_reads_together() = kotlinx.coroutines.runBlocking {
        val read = kotlinx.coroutines.CompletableDeferred(Result.success(1))
        val taken = mutableSetOf<Any>()
        assertTrue(app.sabbaq.ui.admin.takePrefetch(read, taken) === read)
        assertNull("a retry reads again", app.sabbaq.ui.admin.takePrefetch(read, taken))
        assertNull(app.sabbaq.ui.admin.takePrefetch<Result<Int>>(null, taken))
        val page = src("admin/src/main/java/app/sabbaq/ui/admin/AdminDriversSection.kt")
        val load = page.substringAfter("LaunchedEffect(driverId, reload) {").substringBefore("loading = false")
        assertTrue("the journey and notes start before the detail is read",
            load.indexOf("scope.async { AdminRepository.driverNotes(driverId) }") in 0 until load.indexOf("AdminRepository.driverDetail(driverId)"))
        val cards = src("admin/src/main/java/app/sabbaq/ui/admin/AdminDriverTools.kt")
        assertTrue("takePrefetch(prefetched, taken)?.await() ?: AdminRepository.driverJourney(driverId)" in cards)
        assertTrue("takePrefetch(prefetched, taken)?.await() ?: AdminRepository.driverNotes(driverId)" in cards)
    }

    /** #184: the floating bar takes an action and is swiped away; every refusal's words in one table; one screen state;
     * a one-line field clears and moves on. */
    @Test fun n184_the_bar_the_refusals_the_state_and_the_field() {
        val retry = app.sabbaq.ui.admin.AdminNoticeAction("Try again") {}
        val withAction = app.sabbaq.ui.admin.failure("x").copy(tone = app.sabbaq.ui.SabbaqTone.Info, action = retry)
        assertNull("a bar with an action stays until used or dismissed", app.sabbaq.ui.admin.AdminToast.lifetimeMs(withAction))
        assertEquals(app.sabbaq.ui.admin.AdminToast.SHOW_MS, app.sabbaq.ui.admin.AdminToast.lifetimeMs(app.sabbaq.ui.admin.info("x")))
        for (code in listOf("no_account", "already_admin", "blocked_account", "ambiguous", "bad_identity", "self", "last_admin",
                "bad_title", "bad_body", "bad_button_label", "bad_button_url", "bad_buttons", "bad_icon"))
            assertTrue(code, AdminErrors.text(code) != null)
        assertEquals(AdminErrors.text("bad_title"), app.sabbaq.ui.admin.AdminAnnouncements.errorText("bad_title"))
        val cards = src("admin/src/main/java/app/sabbaq/ui/admin/AdminControlCards.kt")
        assertFalse("the card writes no refusal of its own", "\"no_account\" ->" in cards)
        assertFalse("bad_title\" ->" in src("admin/src/main/java/app/sabbaq/ui/admin/AdminAnnouncementsCard.kt"))
        val ready: app.sabbaq.ui.admin.AdminUiState<List<Int>> = app.sabbaq.ui.admin.AdminUiState.Ready(listOf(1))
        assertEquals(listOf(1), ready.value)
        assertNull(app.sabbaq.ui.admin.AdminUiState.Loading.value)
        assertNull(app.sabbaq.ui.admin.AdminUiState.Failed(app.sabbaq.ui.admin.failure("x")).value)
        val toast = src("admin/src/main/java/app/sabbaq/ui/admin/AdminToast.kt")
        assertTrue(".draggable(" in toast && "admin-toast-action" in toast)
        val field = src("admin/src/main/java/app/sabbaq/ui/admin/AdminCommon.kt").substringAfter("internal fun AdminField(").substringBefore("/** Previous / page n")
        assertTrue("imeAction = imeAction" in field && "Icons.Filled.Clear" in field)
    }

    /** #194, #197, #206: an export writes each page to its file as it comes; nothing is held whole, and only a whole read
     * with rows leaves a file. */
    @Test fun n194_exports_stream_their_pages_to_the_file() = kotlinx.coroutines.runBlocking {
        fun arr(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonArray
        val p1 = arr("""[{"name":"=x","phone":"+966500000001"},{"name":"أحمد"}]""")
        val p2 = arr("""[{"name":"ب","status":"active"}]""")
        assertEquals(AdminControl.driversCsv(kotlinx.serialization.json.JsonArray(p1 + p2)),
            AdminControl.driversCsvHead() + AdminControl.driversCsvLines(p1) + AdminControl.driversCsvLines(p2))
        val a1 = arr("""[{"at":"2026-12-01T10:00:00Z","action":"grant_days","detail":{"days":3}}]""")
        val a2 = arr("""[{"at":"2026-12-01T11:00:00Z","action":"remove_admin","actor":"a@b.c"}]""")
        assertEquals(AdminControl.auditCsv(kotlinx.serialization.json.JsonArray(a1 + a2)),
            AdminControl.auditCsvHead() + AdminControl.auditCsvLines(a1) + AdminControl.auditCsvLines(a2))
        val c = listOf(AdminExportCode("A", 30, null), AdminExportCode("B", 7, "x"))
        assertEquals(AdminInputs.codesCsv(c), AdminInputs.codesCsvHead() + AdminInputs.codesCsvLines(c.take(1)) + AdminInputs.codesCsvLines(c.drop(1)))

        val dir = kotlin.io.path.createTempDirectory("exports").toFile()
        try {
            val kept = AdminExports.stream(dir, "ok.csv") { out -> out.append("h"); out.append("\r\nrow"); Result.success(1) }.getOrThrow()
            assertEquals(1, kept.second)
            assertEquals("h\r\nrow", kept.first!!.readText())
            val failed = AdminExports.stream(dir, "bad.csv") { out -> out.append("half"); Result.failure(IllegalStateException("network")) }
            assertTrue(failed.isFailure)
            assertEquals(null to 0, AdminExports.stream(dir, "empty.csv") { out -> out.append("h"); Result.success(0) }.getOrThrow())
            assertEquals("a failed or empty read leaves no file, nor its part", listOf("ok.csv"), dir.list()!!.sorted())
            assertTrue(AdminExports.stream(dir, "../x.csv") { Result.success(1) }.exceptionOrNull() is AdminExports.WriteFailed)
        } finally { dir.deleteRecursively() }

        val repository = src("admin/src/main/java/app/sabbaq/admin/AdminRepository.kt").replace("\r\n", "\n")
        for (fn in listOf("fun exportDrivers", "fun exportAudit", "fun exportAvailableCodes")) {
            val body = repository.substringAfter(fn).substringBefore("\n    }\n")
            assertTrue(fn, "out.append(" in body)
            assertFalse(fn, "ArrayList" in body || "mutableListOf" in body || "Csv(" in body)
        }
    }
}
