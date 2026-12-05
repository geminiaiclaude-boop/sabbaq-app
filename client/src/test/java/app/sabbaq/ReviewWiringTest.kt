package app.sabbaq

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The review fixes of 2026-11-20 that live in one file and are used from another (services/infra pending items):
 * each one is dead code until its caller is wired, so the wiring itself is checked.
 */
class ReviewWiringTest {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$path")

    @Test fun boot_refusal_raises_the_alert() =
        assertTrue(src("receiver/BootReceiver.kt").contains("BootStartAlert.show(context, why)"))

    @Test fun accepted_texts_know_the_ride_app() {
        assertTrue(src("service/SabbaqA11yService.kt").contains("postAcceptedRide(fare, km, provider)"))
        assertTrue(src("service/SabbaqA11yService.kt").contains("OfferEvents.accepted(fare, km, provider, p.reportDestination)"))
        assertTrue(src("service/NotificationAccepts.kt").contains("postAcceptedRide(amount, null, \"jeeny\")"))
    }

    @Test fun deleted_account_forgets_its_owner_stamp() =
        assertTrue(src("ui/MainActivity.kt").contains("AccountScope.forget(this@MainActivity)"))

    @Test fun no_voice_for_the_language_is_explained() =
        assertTrue(src("ui/VoiceAlertsCard.kt").contains("Readiness.NoVoiceForLanguage ->"))

    @Test fun receipt_photos_are_deleted_unless_a_request_carries_them() {
        val card = src("ui/TransferPaymentCard.kt")
        assertTrue(card.contains("SupabaseClient.deleteReceipt(it)"))
        assertTrue(card.contains("receiptOnce.committed()"))
        assertTrue(card.contains("onDispose { ReceiptCleanup.abandon(receiptOnce) }"))
    }

    @Test fun missed_offer_samples_walk_the_reader_s_cap() {
        val s = src("fleet/ScreenSamples.kt")
        assertTrue(s.contains("maxNodes = missCap(screen)"))
        assertTrue(s.contains("if (sample.capped) put(\"capped\", true)"))
        assertTrue(app.sabbaq.core.engine.JeenyScreenReader.nodeCap(2400) > app.sabbaq.core.engine.ScreenSampler.MAX_NODES)
    }

    @Test fun an_offer_gesture_checks_the_gate_at_the_last_moment() {
        val host = (src("service/engine/EngineHost.kt") + "\n" + src("service/engine/EngineHostRemote.kt"))
        val body = host.substringAfter("private fun gestureAt(").substringBefore("service.dispatchGesture(")
        assertTrue(body.contains("if (offerTouch && !allowed()) return false"))
    }

    /** Owner, 2026-11-22: no gate questions when an offer appears; the answer is worked out when an input changes. */
    @Test fun the_offer_path_reads_the_precomputed_gate() {
        val service = src("service/SabbaqA11yService.kt")
        assertTrue(service.contains("private fun canProcess(): Boolean = EngineGate.open(this)"))
        assertTrue(src("service/SabbaqNotificationService.kt").contains("EngineGate.open(this)"))
        assertTrue(!src("service/SabbaqNotificationService.kt").contains("EngineGate.allowed(this)"))
        val settings = src("Settings.kt")
        for (key in listOf("KEY_MONITORING_WANTED", "KEY_A11Y_DISCLOSURE_VERSION", "KEY_SUBSCRIPTION_ENDS_AT", "KEY_NEWEST_SEEN"))
            assertTrue(key, settings.substringAfter("GATE_KEYS by lazy").substringBefore(")").contains(key))
        assertTrue((src("service/KeeperService.kt") + "\n" + src("service/KeeperNotifications.kt")).contains("EngineGate.refresh(this)"))
    }

    /** Owner, 2026-11-22: the circle never says «working» while accessibility is off. */
    @Test fun the_start_circle_needs_accessibility() {
        assertTrue(!app.sabbaq.ui.OperationState.running(choiceOn = true, accessibilityOn = false))
        assertTrue(app.sabbaq.ui.OperationState.running(choiceOn = true, accessibilityOn = true))
        assertTrue(src("ui/SettingsScreen.kt").contains("isActive = OperationState.running(isActive, accessibilityEnabled)"))
    }

    /** Owner, 2026-11-22: reminded, not nagged; a stop on purpose is the driver's, and silences them. */
    @Test fun the_accessibility_alert_reminds_twice_then_only_on_an_offer() {
        val alert = app.sabbaq.service.A11yLostAlert
        assertTrue(!alert.remindDue(0L, 10_000_000L, 0))
        assertTrue(!alert.remindDue(1_000L, 1_000L + 30 * 60_000L - 1, 0))
        assertTrue(alert.remindDue(1_000L, 1_000L + 30 * 60_000L, 0))
        assertTrue(!alert.remindDue(1_000L, 1_000L + 2 * 60 * 60_000L - 1, 1))
        assertTrue(alert.remindDue(1_000L, 1_000L + 2 * 60 * 60_000L, 1))
        assertTrue("no third timed reminder", !alert.remindDue(1_000L, 1_000L + 100 * 60 * 60_000L, 2))
        val alertSrc = src("service/A11yLostAlert.kt")
        assertTrue(alertSrc.contains("KeeperService.stopIntent(ctx)") && alertSrc.contains(".setSilent(quiet)") && alertSrc.contains("if (!quiet) playTone()"))
        assertTrue(src("service/SabbaqNotificationService.kt").contains("A11yLostAlert.offerWhileOff(this)"))
        assertTrue(alertSrc.contains("\"a11y_lost_alert\""))
    }

    /** Owner, 2026-11-22 («راجع كل اسباب انها من الاندرويد»): a rooted phone gets its accessibility back by itself. */
    @Test fun accessibility_is_restored_on_a_rooted_phone_only() {
        val us = "app.sabbaq.driver/app.sabbaq.service.SabbaqA11yService"
        assertTrue(app.sabbaq.service.A11yRestore.withSabbaq(null, us) == us)
        assertTrue(app.sabbaq.service.A11yRestore.withSabbaq("a/b:c/d", us) == "a/b:c/d:" + us)
        assertTrue("never twice", app.sabbaq.service.A11yRestore.withSabbaq("a/b:" + us, us) == "a/b:" + us)
        assertTrue(!app.sabbaq.service.A11yRestore.shellSafe("a'b"))
        // Audit A3-01: only component characters reach root.
        assertTrue(app.sabbaq.service.A11yRestore.shellSafe("com.x/.Svc:app.sabbaq.driver/app.sabbaq.service.SabbaqA11yService"))
        assertTrue(!app.sabbaq.service.A11yRestore.shellSafe("a/b\n;reboot"))
        assertTrue(!app.sabbaq.service.A11yRestore.shellSafe("a/b `id`"))
        val restore = src("service/A11yRestore.kt")
        assertTrue("the output drains apart", restore.contains("sabbaq-a11y-restore-out") && restore.contains("destroyForcibly"))
        assertTrue("only after root was granted", restore.contains("if (!Settings.rootGranted) return"))
        assertTrue(src("service/engine/RootShell.kt").contains("if (ok) app.sabbaq.Settings.rootGranted = true"))
        val keeper = (src("service/KeeperService.kt") + "\n" + src("service/KeeperNotifications.kt") + "\n" + src("service/KeeperHealthMonitor.kt"))
        assertTrue(keeper.contains("A11yRestore.tryRestore(k)"))
        assertTrue("the ongoing notification tells the truth", keeper.contains("a11yOff -> (if (LocaleManager.isArabic()) \"سبّاق متوقف: إمكانية الوصول مطفأة\""))
        assertTrue(keeper.contains("\"a11y_off\"") && keeper.contains("\"a11y_back\""))
    }

    @Test fun a_dead_spell_of_monitoring_is_measured() {
        val g = app.sabbaq.service.KeeperGap
        assertTrue(g.gapDetail(0L, 10_000_000L, null) == null)
        assertTrue(g.gapDetail(1_000L, 1_000L + g.GAP_MS - 1, null) == null)
        assertTrue(g.gapDetail(0L + 1, 1 + 61 * 60_000L, "app.sabbaq.action.WATCHDOG") == "m=61,via=watchdog")
        val keeper = (src("service/KeeperService.kt") + "\n" + src("service/KeeperNotifications.kt"))
        assertTrue(keeper.contains("KeeperGap.started(intent?.action)") && keeper.contains("KeeperGap.alive()"))
    }

    @Test fun keeper_regains_location_from_the_foreground() =
        assertTrue(src("ui/MainActivity.kt").contains("KeeperService.withoutLocation"))

    /** Audit A1-26: a live node equals another wrapper of the same platform node, so «under the offer sheet» holds on a phone. */
    @Test fun a_live_node_equals_another_wrapper_of_the_same_node() {
        val live = src("service/engine/LiveNode.kt")
        assertTrue(live.contains("override fun equals(other: Any?): Boolean = other is LiveNode && runCatching { info == other.info }"))
        assertTrue(live.contains("override fun hashCode(): Int"))
    }
}
