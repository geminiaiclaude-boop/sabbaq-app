package app.sabbaq.ui

import app.sabbaq.network.ClientFailure
import app.sabbaq.network.LicenseState
import app.sabbaq.network.LicenseStateException
import app.sabbaq.network.SupabaseWire.ClientRequestException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** Gemini's unified review (279 items), the drivers' shared code. */
class Gemini279ClientTest {
    /** #18: the screens decide by the failure's code; a reworded sentence keeps its meaning (it fell to the generic text). */
    @Test fun n18_failures_are_decided_by_code_not_by_sentence() {
        val reworded = ClientRequestException("صياغة أخرى للرسالة", failure = ClientFailure.ACCOUNT_GONE)
        assertEquals("This account no longer exists.", DeletionErrorText.shown(reworded, ar = false))
        assertEquals(ClientFailure.DEVICE_OTHER, ClientFailure.of(LicenseStateException(LicenseState.DEVICE_MISMATCH, "أي نص")))
        assertEquals(ClientFailure.BANNED, ClientFailure.of(LicenseStateException(LicenseState.REJECTED, "أي نص")))
        assertNull(ClientFailure.of(IllegalStateException("الحساب مرتبط بجهاز آخر")))
        assertEquals(TrialError.Kind.RELOGIN, TrialError.kind(ClientRequestException("x", failure = ClientFailure.SESSION_ENDED)))
        assertEquals(TrialError.Kind.CANNOT, TrialError.kind(ClientRequestException("y", failure = ClientFailure.TRIAL_REFUSED)))
        assertEquals(TrialError.Kind.RATE, TrialError.kind(ClientRequestException("z", failure = ClientFailure.RATE_LIMITED)))
    }

    /** #18: no screen compares a network sentence any more. */
    @Test fun n18_no_screen_matches_the_network_sentences() {
        val sentences = listOf("الحساب مرتبط بجهاز آخر", "تم حظر أو رفض الحساب", "يلزم تحديث التطبيق قبل استخدام الخدمة",
            "الرمز غير صحيح أو استُخدم مسبقًا", "هذا الحساب مرتبط بجهاز آخر")
        for (file in listOf("ui/LoginCards.kt", "ui/AccountCards.kt", "ui/SubscriptionScreen.kt")) {
            val src = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$file")
            sentences.forEach { s -> assert(!src.contains("\"$s\" ->")) { "$file still matches «$s»" } }
        }
    }
}

/** #30 (audit 24 M-04): the drivers' profile names the start and accept paths, and only serializable companions are kept. */
class BaselineProfileScopeTest {
    private val repo = java.io.File("..").canonicalFile
    private fun file(path: String) = java.io.File(repo, path).readText()

    @Test fun n30_the_profile_and_keep_rules_stay_narrow() {
        val rules = file("app/src/main/baseline-prof.txt").lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        for (broad in listOf("Lapp/sabbaq/**;", "HSPLapp/sabbaq/ui/**;->**(**)**", "HSPLapp/sabbaq/network/SupabaseClient;->**(**)**", "HSPLapp/sabbaq/**;->**(**)**")) {
            assert(broad !in rules) { "broad rule back: $broad" }
        }
        // Every class the profile loads at start exists, so a renamed class does not leave a dead line.
        val sources = java.io.File(repo, "client/src/main/java").walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.joinToString("\n")
        for (r in rules.filter { it.startsWith("L") }) {
            val name = r.removePrefix("L").removeSuffix(";").substringAfterLast('/')
            assert(Regex("""(class|object) $name\b""").containsMatchIn(sources)) { "no class $name for $r" }
        }
        val keep = file("client/consumer-rules.pro")
        assert(!Regex("""-keepclassmembers class app\.sabbaq\.\*\* \{\s*\*\*\* Companion;""").containsMatchIn(keep)) { "every companion kept again" }
        assert("-keepclassmembers @kotlinx.serialization.Serializable class ** {" in keep)
    }
}

/** #31 (audit 25 H-06): the administration APK leaves CI only encrypted to the owner's certificate. */
class AdminApkEncryptedTest {
    private val repo = java.io.File("..").canonicalFile
    private fun file(path: String) = java.io.File(repo, path).readText()

    @Test fun n31_the_admin_artifact_is_the_encrypted_file_only() {
        val ci = file(".github/workflows/build-apk.yml")
        val upload = ci.substringAfter("name: sabbaq-admin-apk-").substringBefore("retention-days")
        assert("path: admin/build/outputs/apk/release/*.apk.cms" in upload) { "the admin artifact is not the encrypted file" }
        val encrypt = ci.substringAfter("- name: Encrypt administration APK").substringBefore("- name: Upload administration APK")
        assert("openssl cms -encrypt" in encrypt && "config/admin-apk-recipient.pem" in encrypt && "rm -f \"\$apk\"" in encrypt)
        val recipient = file("config/admin-apk-recipient.pem")
        assert(recipient.contains("BEGIN CERTIFICATE") && !recipient.contains("PRIVATE KEY")) { "only the public certificate is in the repository" }
        val keys = repo.walkTopDown().onEnter { it.name !in setOf(".git", "build", ".gradle", "node_modules") }
            .filter { it.isFile && it.length() < 200_000 && it.extension in setOf("pem", "key") }
        keys.forEach { assert(!it.readText().contains("PRIVATE KEY")) { "private key in the repository: $it" } }
    }
}

/** #40: the first accept's celebration carries its proof, the time from the offer on screen to the tap. */
class FirstWinProofTest {
    @Test fun n40_the_first_accept_says_how_fast() {
        val m = app.sabbaq.celebrate.CelebrationRules.accepts(1, 294)!!
        assertEquals(294L, m.tapMs)
        assert(CelebrationCopy.winProof(m).contains("0.29")) { CelebrationCopy.winProof(m) }
        assertEquals("no time measured, no proof line", "", CelebrationCopy.winProof(app.sabbaq.celebrate.CelebrationRules.accepts(1)!!))
        assertEquals("a time no tap can take is no proof", null, app.sabbaq.celebrate.CelebrationRules.accepts(1, 0)!!.tapMs)
        assertEquals(null, app.sabbaq.celebrate.CelebrationRules.accepts(2, 294))
    }
}

/** #59 (audit 02 F-03): no start button over a missing sign-in or consent. */
class BootAlertStartTest {
    @Test fun n59_sign_in_and_consent_open_the_app() {
        assert(app.sabbaq.service.BootStartAlert.needsTheApp("no_session"))
        assert(app.sabbaq.service.BootStartAlert.needsTheApp("no_disclosure"))
        assert(!app.sabbaq.service.BootStartAlert.needsTheApp("start_failed"))
        assert(!app.sabbaq.service.BootStartAlert.needsTheApp(null))
    }
}

/** #65 (audit 03 M-04): an upload abandoned while on its way removes what it stored. */
class ReceiptAbandonTest {
    @Test fun n65_an_upload_on_its_way_when_abandoned_is_deleted() = kotlinx.coroutines.runBlocking {
        val once = app.sabbaq.payments.ReceiptOnce()
        val deleted = mutableListOf<String>()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val upload = async { once.path(byteArrayOf(1), { gate.await(); Result.success("d/p1.jpg") }, { deleted += it }) }
        kotlinx.coroutines.yield()
        val abandon = launch { once.abandon { deleted += it } }
        gate.complete(Unit)
        assert(upload.await().isFailure)
        abandon.join()
        assertEquals(listOf("d/p1.jpg"), deleted)
        // A new photo after it uploads as usual.
        assertEquals("d/p2.jpg", once.path(byteArrayOf(2), { Result.success("d/p2.jpg") }, { deleted += it }).getOrNull())
    }
}

/** #67 (audit 03 N-01): the process tracer is read from /proc/self/status. */
class TracerPidTest {
    @Test fun n67_tracer_pid_is_read() {
        assertEquals(0, app.sabbaq.security.TamperInspector.tracerPid("Name:\tapp\nTracerPid:\t0\nUid: 1"))
        assertEquals(4321, app.sabbaq.security.TamperInspector.tracerPid("TracerPid:\t4321"))
        assertNull(app.sabbaq.security.TamperInspector.tracerPid(null))
    }
}

/** #60 (audit 02 F-09): a maker's service name with «-» or a space no longer blocks the restore; quotes still do. */
class A11yRestoreShellTest {
    @Test fun n60_dash_and_space_pass_quotes_do_not() {
        val list = app.sabbaq.service.A11yRestore.withSabbaq("com.oem.voice/com.oem.voice-assist.Svc:com.x/.My Service",
            "app.sabbaq.driver/app.sabbaq.service.SabbaqA11yService")
        assert(app.sabbaq.service.A11yRestore.shellSafe(list)) { list }
        assert(list.startsWith("com.oem.voice/com.oem.voice-assist.Svc:com.x/.My Service:")) { "no other service is dropped" }
        assert(!app.sabbaq.service.A11yRestore.shellSafe("a/b'; reboot; '"))
        assert(!app.sabbaq.service.A11yRestore.shellSafe("a/b\nreboot"))
    }
}

/** #58 (audit 02 F-03): Nominatim's one-a-second turn is waited suspended, so a cancelled search neither holds a thread nor asks. */
class NominatimTurnTest {
    @Test fun n58_a_cancelled_wait_never_sends() = kotlinx.coroutines.runBlocking {
        val clock = { System.nanoTime() / 1_000_000 }
        app.sabbaq.service.zones.ZoneWarmer.nominatimTurn(clock)
        var sent = false
        val started = System.nanoTime()
        val job = launch { app.sabbaq.service.zones.ZoneWarmer.nominatimTurn(clock); sent = true }
        kotlinx.coroutines.delay(50)
        job.cancel()
        job.join()
        assert(!sent) { "the second caller waits about a second; cancelled, it must not go on to its request" }
        assert(System.nanoTime() - started < 900_000_000L) { "the cancel ends the wait at once (Thread.sleep held it)" }
    }
}

/** #136: Android's passing node failures never count against the live policy; a reader's own error does. */
class PolicyTransientTest {
    @Test fun n136_transient_node_errors_are_not_the_policy() {
        val repo = app.sabbaq.fleet.EnginePolicyRepository
        assert(repo.transient(IllegalStateException("Cannot perform this action on a recycled instance")))
        assert(repo.transient(RuntimeException("wrap", IllegalStateException("Cannot perform this action on a not sealed instance."))))
        assert(!repo.transient(IndexOutOfBoundsException("profile list")))
        assert(!repo.transient(IllegalStateException("bad policy value")))
    }
}

/** #266, #277 (audits 33-06, 33-18): the speed badge and the period's numbers are read again when the driver returns. */
class Gemini279ResumeTest {
    private val repo = java.io.File("..").canonicalFile
    @org.junit.Test fun n266_n277_cards_follow_the_return_to_the_app() {
        for (f in listOf("client/src/main/java/app/sabbaq/ui/CoexistenceUi.kt", "client/src/main/java/app/sabbaq/ui/ValueBackedRenewalCard.kt")) {
            org.junit.Assert.assertTrue(f, java.io.File(repo, f).readText().contains("remember(rememberResumeTick())"))
        }
        org.junit.Assert.assertTrue(java.io.File(repo, "client/src/main/java/app/sabbaq/ui/ResumeTick.kt").readText().contains("Lifecycle.Event.ON_RESUME"))
    }
}

/** #258 (audit 32-07): a zone list that cannot be read is said in the diagnosis card, not only on the zones page. */
class Gemini279ZoneListWarningTest {
    @org.junit.Test fun n258_a_broken_zone_list_is_named() {
        org.junit.Assert.assertEquals(app.sabbaq.R.string.zp_list_broken, zoneProblem("not json"))
        org.junit.Assert.assertEquals(app.sabbaq.R.string.zp_list_partly_broken,
            zoneProblem("""[{"points":[[1,1],[1,2],[2,2]]},{"points":[[1,1]]}]"""))
        org.junit.Assert.assertNull(zoneProblem("""[{"points":[[1,1],[1,2],[2,2]]}]"""))
        org.junit.Assert.assertNull(zoneProblem("[]"))
    }

    /** #274: the win line, and a capsule that takes no touch; a locked accept is kept for the unlock. */
    @Test fun n274_win_capsule() {
        org.junit.Assert.assertEquals("✓ قُبل · 25 ر.س · 180 م.ث", app.sabbaq.fleet.WinCapsule.line(25.0, "jeeny", 180L, ar = true))
        org.junit.Assert.assertEquals("✓ Accepted · 2.75 JOD", app.sabbaq.fleet.WinCapsule.line(2.75, "petra", null, ar = false))
        val capsule = java.io.File("src/main/java/app/sabbaq/fleet/WinCapsule.kt").readText()
        org.junit.Assert.assertTrue("FLAG_NOT_TOUCHABLE" in capsule && "FLAG_NOT_FOCUSABLE" in capsule)
        org.junit.Assert.assertTrue("WinCapsule.showPending(context)" in java.io.File("src/main/java/app/sabbaq/service/KeeperService.kt").readText())
    }

    /** #273: a code names its currency, and each part is taken on its own. */
    @Test fun n273_import_parts_and_currency() {
        val mine = app.sabbaq.core.engine.EngineConfig(priceEnabled = true, minPrice = 15.0, shiftsJson = "", targetApp = app.sabbaq.core.engine.TargetApp.PETRA)
        val o = app.sabbaq.fleet.ProfileShareCodec.decode(app.sabbaq.fleet.ProfileShareCodec.encode(mine, withZones = false))!!
        org.junit.Assert.assertEquals(app.sabbaq.notifications.FareText.Currency.JOD, app.sabbaq.fleet.ProfileShareCodec.currencyIn(o))
        val base = app.sabbaq.core.engine.EngineConfig(minPrice = 30.0)
        val shiftsOnly = app.sabbaq.fleet.ProfileShareCodec.applyTo(base, o, setOf(app.sabbaq.fleet.ProfileShareCodec.Part.SHIFTS))
        org.junit.Assert.assertEquals("the conditions stay when only the shifts are taken", 30.0, shiftsOnly.minPrice, 0.0)
        org.junit.Assert.assertEquals(15.0, app.sabbaq.fleet.ProfileShareCodec.applyTo(base, o, setOf(app.sabbaq.fleet.ProfileShareCodec.Part.CONDITIONS)).minPrice, 0.0)
    }

    /** #263: a node's bounds are read once into one Rect per thread and kept until refresh(); recycling only where owned. */
    @Test fun n263_bounds_without_a_rect_per_call() {
        val node = java.io.File("src/main/java/app/sabbaq/service/engine/LiveNode.kt").readText()
        val bounds = node.substringAfter("override fun bounds(): Bounds {").substringBefore("override fun findByViewId")
        org.junit.Assert.assertFalse("no Rect made per call", "Rect()" in bounds)
        org.junit.Assert.assertTrue("RECT.get()" in bounds && "cachedBounds?.let { return it }" in bounds)
        org.junit.Assert.assertTrue(".also { cachedBounds = null }" in node)
        org.junit.Assert.assertTrue("android.os.Build.VERSION.SDK_INT < 33" in node && "if (n !== info) recycleCompat(n)" in node)
    }

    /** #259: a condition's value is not changed while it is off, except fare and time where a limit turns it on; the
     * privacy policy reads on the phone, saved from its one source. */
    @Test fun n259_locked_values_and_the_policy_on_the_phone() {
        val stepper = java.io.File("src/main/java/app/sabbaq/ui/ProStepper.kt").readText()
        org.junit.Assert.assertTrue("val locked = dimmed && LocalOptionEditPolicy.current == OptionEditPolicy.LOCKED_WHILE_OFF" in stepper)
        org.junit.Assert.assertTrue(".clickable(enabled = !locked, role = Role.Button)" in stepper)
        org.junit.Assert.assertEquals(2, Regex("enabled = !locked\\) \\{").findAll(stepper).count())
        val editor = java.io.File("src/main/java/app/sabbaq/ui/AdvancedFiltersEditor.kt").readText()
        org.junit.Assert.assertEquals("only fare and pickup time edit while off", 2, Regex("editPolicy = OptionEditPolicy.EDIT_TURNS_ON").findAll(editor).count())
        val links = java.io.File("src/main/java/app/sabbaq/ui/LegalLinks.kt").readText()
        org.junit.Assert.assertTrue("java.net.URL(PublicLinks.PRIVACY_POLICY)" in links && "onClick = { reading = true }" in links)
    }

    /** #247: the decision log is a file written whole, keeps the destination's area, and names each unconfirmed cause. */
    @Test fun n247_the_decision_log_file_destination_and_causes() {
        val store = java.io.File("src/main/java/app/sabbaq/stats/OfferDecisionLogStore.kt").readText()
        org.junit.Assert.assertTrue("android.util.AtomicFile" in store && "f.finishWrite(out)" in store)
        org.junit.Assert.assertFalse("no write goes to preferences any more", "putString(KEY" in store)
        org.junit.Assert.assertTrue("an older build's log moves over once", "legacy?.getString(KEY, null)" in store)
        org.junit.Assert.assertTrue("destination = app.sabbaq.core.engine.DestinationMask.of(destination)" in store)
        val screen = java.io.File("src/main/java/app/sabbaq/ui/OfferDecisionLogScreen.kt").readText()
        for (cause in listOf("window_changed", "click_no_op", "button_missing", "offer_taken_or_expired", "offer_disappeared", "gesture_refused"))
            org.junit.Assert.assertTrue(cause, "\"$cause\" ->" in screen)
        org.junit.Assert.assertTrue("R.string.odl_destination" in screen)
    }
}

/** Gemini 279 #109: the notification path waits for a busy window cycle, and counts «matched» only when its accept goes out. */
class Gemini279NotificationOrderTest {
    private fun src(path: String) = java.io.File(System.getProperty("user.dir")).let { d ->
        listOf(d, d.parentFile).map { java.io.File(it, path) }.first { it.exists() }.readText()
    }

    @org.junit.Test fun waits_for_the_window_cycle_and_counts_after_the_hold() {
        val s = src("client/src/main/java/app/sabbaq/service/SabbaqNotificationService.kt")
        org.junit.Assert.assertTrue(s.contains("SabbaqA11yService.windowPipelineBusy()"))
        val hold = s.indexOf("if (heldByPackage(ride, decision.reason, cfg))")
        val matched = s.indexOf("OfferStatsStore.recordMatchedCounted()")
        org.junit.Assert.assertTrue("matched is counted after the package hold", hold in 0 until matched)
        val host = src("client/src/main/java/app/sabbaq/service/engine/EngineHost.kt")
        org.junit.Assert.assertTrue(host.contains("fun windowPipelineBusy(): Boolean = flow.pending != null"))
    }
}
