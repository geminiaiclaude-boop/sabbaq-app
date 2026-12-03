package app.sabbaq.network

import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini audit report 03 (network, security, fleet, payments): each item that was true, held by a test. */
class AuditReport03Test {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/$path")

    /** H-01: a sign-out between the saved session's exchange and its activation wins; the old session never returns. */
    @Test fun h01_a_sign_out_during_the_resume_wins() {
        val store = AuthSessionStore(MonotonicClock { 0L })
        val before = store.generation()
        store.clear()
        assertFalse(store.resume(before, "old-access", "old-refresh", 1L))
        assertNull(store.snapshot())
        val now = store.generation()
        assertTrue(store.resume(now, "access", "refresh", 5L))
        assertEquals("refresh", store.snapshot()?.refresh)
        assertEquals(5L, store.snapshot()?.issuedAt)
    }

    /** H-01: a renewal that lost the race to a sign-out writes nothing back; its refresh token goes with the session. */
    @Test fun h01_a_renewal_after_a_sign_out_restores_nothing() {
        val store = AuthSessionStore(MonotonicClock { 0L })
        assertTrue(store.activate(store.beginAuthentication(), "a1", "r1", 1L))
        store.clear()
        assertFalse(store.replaceToken("a1", "a2", "r2", 2L))
        assertNull(store.snapshot()?.refresh)
        val s = src("app/sabbaq/network/SupabaseClient.kt")
        assertFalse("no refresh token kept beside the session", "@Volatile private var refreshToken" in s)
        assertFalse("the vault reads the session, not a captured token", "vault.save({ pair.second }" in s)
    }

    /** H-02: a new sign-in starts with no refresh token and no issue time of the account before it. */
    @Test fun h02_a_new_sign_in_never_renews_with_the_previous_account() {
        val store = AuthSessionStore(MonotonicClock { 7L })
        assertTrue(store.activate(store.beginAuthentication(), "first", "first-refresh", 1L))
        val attempt = store.beginAuthentication()
        assertNull("between the two the old refresh token is gone", store.snapshot()?.refresh)
        assertTrue(store.activate(attempt, "second", "second-refresh", 9L))
        assertEquals("second-refresh", store.snapshot()?.refresh)
        assertEquals(9L, store.snapshot()?.issuedAt)
        assertFalse("no token in the snapshot's text", "second" in store.snapshot().toString())
    }

    /** H-03: a key the Keystore can no longer use is deleted, on load and before the one retry of a save. */
    @Test fun h03_a_dead_keystore_key_is_replaced() {
        val v = src("app/sabbaq/network/SessionVault.kt")
        assertTrue("deleteEntry(KEY_ALIAS)" in v)
        assertTrue("if (deadKey(error)) dropKey()" in v)
        assertTrue("if (!deadKey(e)) throw e\n            dropKey()\n            seal(refreshToken, deviceId)" in v.replace("\r\n", "\n"))
        assertTrue(SessionVault.deadKey(java.security.UnrecoverableKeyException("gone")))
        assertFalse("a Keystore still starting is not a dead key", SessionVault.deadKey(java.security.KeyStoreException("busy")))
    }

    /** H-04: folders are listed and deleted in pages of 100, and the account goes before its files. */
    @Test fun h04_account_deletion_never_loses_files_first() {
        val s = src("app/sabbaq/network/SupabaseClient.kt").replace("\r\n", "\n")
        assertTrue("private const val FOLDER_PAGE = 100" in s)
        assertFalse("put(\"limit\", 1000)" in s.substringAfter("private suspend fun deleteFolderFiles(").substringBefore("FOLDER_PAGES = "))
        val del = s.substringAfter("suspend fun deleteAccount(): Result<Unit> {").substringBefore("data class AccountProfile")
        assertTrue("the account is asked first", del.indexOf("delete_my_account") < del.indexOf("runCatching { deleteMyReceipts() }"))
        assertTrue(del.indexOf("runCatching { deleteMySupportFiles() }") < del.indexOf("sessions.clearIfMatches(token)\n"))
    }

    /** H-05: the driver's sign-out signs out on the server too, and unlinks this phone's push token first. */
    @Test fun h05_sign_out_reaches_the_server() {
        val main = src("app/sabbaq/ui/MainActivity.kt")
        val end = main.substringAfter("val endSession = {").substringBefore("loginFlow.reset()")
        assertTrue("SupabaseClient.revokeSession(pushToken)" in end)
        assertFalse("SupabaseClient.clearSession()" in end)
        val s = src("app/sabbaq/network/SupabaseClient.kt")
        val revoke = s.substringAfter("suspend fun revokeSession(").substringBefore("fun hasSavedSession()")
        assertTrue(revoke.indexOf("unregister_push_token") in 0 until revoke.indexOf("auth/v1/logout"))
        assertTrue("fun forgetSent(context: Context): String?" in src("app/sabbaq/notifications/PushSetup.kt"))
    }

    /** H-06: a new policy reaches the package, a withdrawn package is never installed, the self-test is not the runtime. */
    @Test fun h06_remote_engine_follows_the_policy() {
        val r = src("app/sabbaq/fleet/RemoteEngine.kt")
        assertTrue("if (cfg === a.lastCfg && policy === a.lastPolicy && a.configuredKey.isNotEmpty()) return true" in r)
        assertTrue("if (ref == loaded && state == State.READY) { wanted = ref; return }" in r)
        val load = r.substringAfter("private fun load(context: Context").substringBefore("private fun finalKey(")
        assertTrue("withdrawn before the floor rises", load.indexOf("if (wanted != ref) { close(\"withdrawn\"); return }") in 0 until load.indexOf("if (ref.live) raiseFloor(context, ref.version)"))
        assertTrue("if (a.closed || a !== active || a.testing) return" in r)
    }

    /** H-07: the release address is exactly the releases bucket and a plain file name. */
    @Test fun h07_release_address_has_no_encoded_way_out() {
        val base = "https://rxioktlmecdpuyokyatl.supabase.co"
        assertTrue(app.sabbaq.fleet.ApkUpdater.trustedUrl("$base/storage/v1/object/public/releases/sabbaq-2.0.5-20261123.1200.apk", base))
        for (bad in listOf("releases/%2e%2e/support/x.apk", "releases/a%2Fb.apk", "releases/sub/x.apk", "releases/..apk", "releases/x.apk?x=1", "releases/x.apk#f"))
            assertFalse(bad, app.sabbaq.fleet.ApkUpdater.trustedUrl("$base/storage/v1/object/public/$bad", base))
        assertFalse(app.sabbaq.fleet.ApkUpdater.trustedUrl("https://user:pw@rxioktlmecdpuyokyatl.supabase.co/storage/v1/object/public/releases/x.apk", base))
    }

    /** H-08: the licence's forced update closes the tap gate at once, as the release's does. */
    @Test fun h08_the_licence_forced_update_closes_the_gate() {
        assertTrue("|| app.sabbaq.network.SupabaseClient.appUpdateRequired" in src("app/sabbaq/fleet/FleetRepository.kt"))
        assertTrue("if (changed) runCatching { app.sabbaq.Settings.gateInputsChanged() }" in src("app/sabbaq/network/SupabaseClient.kt"))
        assertTrue("FleetRepository.updateRequired()" in src("app/sabbaq/service/EngineGate.kt"))
    }

    /** M-01: a token a screen held is still the session's after a renewal; downloads renew on 401 and stop at the bound. */
    @Test fun m01_renewal_reaches_every_call() {
        val store = AuthSessionStore(MonotonicClock { 0L })
        assertTrue(store.activate(store.beginAuthentication(), "t1", "r1", 1L))
        assertTrue(store.replaceToken("t1", "t2", "r2", 2L))
        assertEquals("t2", store.liveToken("t1"))
        assertEquals("t2", store.liveToken("t2"))
        assertNull(store.liveToken("someone-else"))
        val s = src("app/sabbaq/network/SupabaseClient.kt")
        val dl = s.substringAfter("internal suspend fun downloadObject(").substringBefore("/** The signed-in driver's own RPCs")
        assertTrue("response.code == 401 -> Result.failure(SessionExpiredException())" in dl)
        assertTrue("if (out.size() + n > maxBytes) { tooLarge = true; break }" in dl)
        val lic = s.substringAfter("suspend fun checkLicenseAndBindDevice(").substringBefore("suspend fun transferDevice(")
        assertTrue("sessions.liveToken(safeToken)" in lic && "renewAccessToken()" in lic)
    }

    /** M-02: the APK is hashed off the main thread, and the cleanup never runs beside a download. */
    @Test fun m02_update_hash_and_cleanup() {
        val a = src("app/sabbaq/fleet/ApkUpdater.kt")
        assertTrue("withContext(Dispatchers.IO) { sha256Of(it.file) }" in a)
        assertTrue("single.runNow {" in a.substringAfter("fun cleanUpAfterUpdate("))
        val run = app.sabbaq.fleet.SingleRun()
        var ran = false
        assertTrue(run.runNow { ran = true })
        assertTrue(ran)
    }

    /** M-03: the package download has a whole-call limit, and an ended sandbox of a package no longer wanted closes. */
    @Test fun m03_remote_engine_download_and_termination() {
        assertTrue(".callTimeout(3, TimeUnit.MINUTES)" in src("app/sabbaq/fleet/RemoteEngineStore.kt"))
        assertTrue("if (wanted != ref) { close(\"terminated\"); return@addOnTerminatedCallback }" in src("app/sabbaq/fleet/RemoteEngine.kt"))
    }

    /** M-04: no receipt or support file is left behind, nor written into the next account's cache. */
    @Test fun m04_receipt_and_support_files() {
        assertTrue("val stored = mutex.withLock { path?.also { photo = null; path = null } } ?: return" in src("app/sabbaq/payments/Payments.kt"))
        val f = src("app/sabbaq/support/SupportFiles.kt")
        assertTrue("if (generation.get() != began) return@withLock null" in f)
        val r = src("app/sabbaq/support/SupportRepository.kt")
        val clear = r.substringAfter("fun clear() = synchronized(lock) {").substringBefore("outbox = SupportOutbox()")
        assertTrue("retryJob?.cancel()" in clear && "orphaned.clear()" in clear)
        assertTrue("it.length() in 1..SupabaseClient.MAX_SUPPORT_BYTES.toLong()" in r)
        assertTrue("if (reactionTurns[id] == turn)" in r)
    }

    /** M-04: a photo whose upload is still on its way when the card closes is deleted once the upload ends. */
    @Test fun m04_abandon_waits_for_the_upload() = kotlinx.coroutines.runBlocking {
        val once = app.sabbaq.payments.ReceiptOnce()
        val deleted = ArrayList<String>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val upload = launch { once.path(byteArrayOf(1), { started.complete(Unit); release.await(); Result.success("p1") }, null) }
        started.await()
        val abandon = launch { once.abandon { deleted += it } }
        release.complete(Unit)
        upload.join(); abandon.join()
        assertEquals(listOf("p1"), deleted)
    }

    /** M-05: alerts are raised once per account within one sync's three, jobs stop when Android stops them. */
    @Test fun m05_notifications_and_celebrations() {
        val j = src("app/sabbaq/notifications/NotificationSyncJob.kt")
        assertTrue("@Synchronized\n    fun raiseNew(" in j.replace("\r\n", "\n"))
        assertTrue("SystemAlerts.raiseNew(context, known, limit = 3 - raised)" in j)
        assertFalse("runCatching { SupabaseClient.revalidateLicense() }" in j)
        assertTrue("override fun onDestroy()" in src("app/sabbaq/fleet/UpdateNotifier.kt"))
        assertTrue("val key = SupabaseClient.accountKey() ?: return@withLock true" in src("app/sabbaq/notifications/Announcements.kt"))
        val e = src("app/sabbaq/celebrate/CelebrationCenter.kt").replace("\r\n", "\n").substringAfter("fun onForeground()").substringBefore("fun onBackground()")
        assertTrue("savePending(pending.drop(1))\n            state.value = next\n        }" in e)
    }

    /** M-05: dismissing an accepted ride's notice never pushes out an id that comes back. */
    @Test fun m05_ride_ids_are_not_remembered() {
        var s = app.sabbaq.notifications.InboxState(owner = "a")
        val now = System.currentTimeMillis()
        val ending = app.sabbaq.notifications.AppNotification(id = "local:sub-ending:1", title = "t", body = "b", createdAtEpochMs = now)
        s = app.sabbaq.notifications.NotificationInbox.addLocal(s, ending, now)
        s = app.sabbaq.notifications.NotificationInbox.dismiss(s, ending.id)
        repeat(80) { n ->
            val ride = app.sabbaq.notifications.AppNotification(id = "local:ride:$n:1", title = "t", body = "b", createdAtEpochMs = now)
            s = app.sabbaq.notifications.NotificationInbox.dismiss(app.sabbaq.notifications.NotificationInbox.addLocal(s, ride, now), ride.id)
        }
        assertTrue(ending.id in s.dismissedIds)
        assertTrue(s.dismissedIds.none { it.startsWith("local:ride:") })
    }

    /** M-06: one fleet refresh at a time, no callbacks under the policy lock, nothing of the account after sign-out. */
    @Test fun m06_fleet_repositories() {
        assertTrue("refreshing.withLock { refreshLocked(force) }" in src("app/sabbaq/fleet/FleetRepository.kt"))
        val e = src("app/sabbaq/fleet/EnginePolicyRepository.kt")
        val switch = e.substringAfter("private fun switchTo(").substringBefore("private fun announce(")
        assertFalse("onChange?.invoke()" in switch)
        assertFalse("RemoteEngine.onPolicy" in switch)
        val z = src("app/sabbaq/fleet/ZonePolicyRepository.kt")
        assertTrue("fun forget()" in z && "it.isFinite() && it >= 0.0" in z)
        val end = src("app/sabbaq/ui/MainActivity.kt").substringAfter("val endSession = {").substringBefore("loginFlow.reset()")
        assertTrue("ZonePolicyRepository.forget()" in end && "BackgroundRetry.cancelAll()" in end)
        assertTrue("if (!RideApps.isListed(packageName)) return\n        if (lines.none" in src("app/sabbaq/fleet/ScreenSamples.kt").replace("\r\n", "\n"))
    }

    /** M-07: the floating control never snaps unmeasured, and the update notice is in Sabbaq's language. */
    @Test fun m07_bubble_snap_and_update_language() {
        assertTrue("if (view.width <= 0) {" in src("app/sabbaq/fleet/FloatingBubble.kt").substringAfter("private fun snapToEdge("))
        val u = src("app/sabbaq/fleet/UpdateNotifier.kt")
        assertTrue("words.getString(R.string.upd_now)" in u)
        assertFalse("app.getString(R.string.upd_now)" in u)
    }

    /** N-01: the integrity read is warmed once. */
    @Test fun n01_integrity_warm_up_once() {
        assertTrue("if (staticTamper != null) return" in src("app/sabbaq/security/TamperInspector.kt").substringAfter("fun warmUp("))
    }

    /** N-02: a spaced phone number, an address and a token never leave in a sign-in failure report. */
    @Test fun n02_login_failure_detail_redacts() {
        val d = LoginFailureReport.detail("call +966 55 123 4567 or a.b@x.com token eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abc error 21608")!!
        assertFalse("123" in d)
        assertFalse("@x.com" in d)
        assertFalse("eyJ" in d)
        assertTrue("the five-digit provider code stays", "21608" in d)
        assertTrue("if (!screen.refresh()) return@runCatching" in src("app/sabbaq/fleet/ScreenSamples.kt"))
    }

    /** N-03: a community link with an invisible direction mark or a broken address is not opened. */
    @Test fun n03_social_links_are_real_addresses() {
        assertTrue(app.sabbaq.fleet.SocialLinks.valid("instagram", "https://instagram.com/sabbaq"))
        assertFalse(app.sabbaq.fleet.SocialLinks.valid("instagram", "https://instagram.com/sab" + Char(0x202E) + "baq"))
        assertFalse(app.sabbaq.fleet.SocialLinks.valid("telegram", "https://t.me/a" + Char(7)))
    }

    /** N-04: no out-of-memory crash, a large photo is sampled down, and Android 8 turns it upright. */
    @Test fun n04_receipt_photo_on_android_8() {
        val r = src("app/sabbaq/payments/ReceiptImage.kt")
        assertTrue("catch (_: OutOfMemoryError)" in r)
        assertTrue("/ sample > MAX_SIDE) sample *= 2" in r)  // Gemini 279 #2: decoded at the bound
        assertTrue("TAG_ORIENTATION" in r)
    }

    /** N-05: a policy block never outlasts a week from now, and the watchdog's soon alarm is cancelled with monitoring. */
    @Test fun n05_wall_clock_and_alarms() {
        val now = 1_000_000L
        val far = app.sabbaq.fleet.PolicyBlocklist.decode(setOf("7@1@" + (now + 400L * 24 * 3_600_000)), 1, now).single()
        assertEquals(now + app.sabbaq.fleet.PolicyBlocklist.TTL_MS, far.untilMs)
        val k = src("app/sabbaq/fleet/KeepAlive.kt")
        assertTrue("alarms.cancel(pending(app, REQUEST_SOON))" in k)
        assertTrue("KEY_SEEN_EXITS" in k)
    }

    /** N-06: a timed-out call is cancelled, and a call queued behind another is no package failure. */
    @Test fun n06_isolate_calls_time_out_cleanly() {
        val r = src("app/sabbaq/fleet/RemoteEngine.kt")
        assertTrue("future.cancel(true)" in r)
        assertTrue("if (e !is QueuedTimeout) failed(" in r)
        assertFalse(".evaluateJavaScriptAsync(call).get(timeoutMs" in r)
    }

    /** D-01, D-02: the SMS-code sign-in and the deprecated token accessor are gone. */
    @Test fun d01_d02_dead_sign_in_code_is_gone() {
        val s = src("app/sabbaq/network/SupabaseClient.kt")
        for (gone in listOf("fun requestPhoneOtp(", "fun verifyPhoneOtp(", "fun fetchAuthProviders(", "object AuthSettingsParser",
                "pendingPhoneOtp", "val currentToken", "val currentDeviceId", "fun otpCode(", "MAX_TOKEN_LENGTH"))
            assertFalse(gone, gone in s)
    }

    /** I-01: the token's claims are decoded in one place. */
    @Test fun i01_one_claims_reader() {
        assertEquals(1, Regex("getUrlDecoder\\(\\)").findAll(src("app/sabbaq/network/SupabaseClient.kt")).count())
    }

    /** I-02: the conversation is fetched again after a send only when a message went. */
    @Test fun i02_no_fetch_after_a_send_that_did_not_go() {
        assertTrue("if (sent) refresh()" in src("app/sabbaq/support/SupportRepository.kt"))
    }

    /** I-03: one malformed plan row does not drop the offer, and no month price gives no amount. */
    @Test fun i03_payment_offer_parsing() {
        val p = src("app/sabbaq/payments/Payments.kt")
        assertFalse(".map { it.jsonObject }" in p)
        assertTrue("if (monthMinor <= 0) return null" in p)
    }

    /** I-04: a rotated signing key passes by its lineage, and the pins are compared in lower case. */
    @Test fun i04_key_rotation_and_pins() {
        val a = src("app/sabbaq/fleet/ApkUpdater.kt")
        assertTrue("!lineage(archive).containsAll(ours)" in a)
        assertTrue("it.trim().lowercase()" in a)
    }

    /** Gemini 279 #73: the snapshot is followed as it changes; a new sign-in clears it for every screen at once. */
    @Test fun n73_subscription_is_followed_not_polled() {
        val store = AuthSessionStore(MonotonicClock { 0L })
        assertTrue(store.activate(store.beginAuthentication(), "t1", "r1", 1L))
        assertTrue(store.updateSubscriptionIfMatches("t1", LicenseStatus(state = LicenseState.TRIAL)))
        assertEquals(LicenseState.TRIAL, store.subscriptions.value?.state)
        store.beginAuthentication()
        assertNull(store.subscriptions.value)
        val drawer = src("app/sabbaq/ui/MainActivity.kt")
        assertTrue("SupabaseClient.subscriptionUpdates.collectAsState()" in drawer)
        assertTrue("kotlinx.coroutines.delay(15_000L)" !in drawer)
    }
}
