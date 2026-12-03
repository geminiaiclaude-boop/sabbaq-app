package app.sabbaq.service

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineHooks
import app.sabbaq.core.engine.JeenyNotificationReader
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.fleet.RemoteEngine
import app.sabbaq.fleet.ScreenSamples
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Accepts a Jeeny offer from its notification when no window can be read — the screen is off or
 * locked, or Jeeny has no overlay permission, so its floating offer activity never appears and the
 * accessibility pipeline sees nothing (the «manual_accept:unseen» offers: 28 in 7 days, 2026-11-18).
 *
 * Jeeny posts its offer as a notification whose title holds the service type and the time to the
 * customer, whose content may hold the fare, and that carries its own «ACCEPT» and «REJECT» actions
 * (reference app 24.1.0: the accept action opens its main activity with its accept action, which
 * accepts). This service reads those lines with [JeenyNotificationReader] — the notification carries
 * no destination, so every read is ambiguous and [DecisionEngine] decides it exactly as an ambiguous
 * window read — and on an accept it sends the notification's own accept action: no coordinate tap,
 * so it works with the screen off or locked and even with accessibility off.
 *
 * The window is preferred: Jeeny posts the notification a moment before its floating activity on a
 * locked phone, and the window shows the destination. So the decision waits the policy's «notif_grace_ms» (700 ms built in) and
 * leaves the offer to the accessibility pipeline when a ride-app window is in front or that pipeline
 * just tapped; after a notification accept the pipeline taps nothing for a few seconds
 * ([NotificationAccepts.WINDOW_TAP_HOLD_MS]). Sending the action proves nothing: the accept counts
 * once Jeeny shows the trip ([NotificationAccepts]). The gate ([EngineGate]) is the accessibility
 * pipeline's own; reading other apps' notifications is new data the privacy policy must cover.
 */
class SabbaqNotificationService : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        runCatching { handle(sbn) }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        AcceptFeedback.attach(this)
        if (lost) {
            lost = false
            TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "notif_listener_back", provider = "jeeny")
        }
    }

    /**
     * Android unbinds the listener (an OEM's battery manager, a crash of the system side): it stayed dead until a process
     * restart. Asking for a rebind brings it back when access is still granted; the loss is traced either way.
     */
    override fun onListenerDisconnected() {
        main.removeCallbacksAndMessages(null)
        // The waits just taken off the queue leave the map too (audit M-07), each holding its accept PendingIntent.
        main.post { waitingDecisions.clear() }
        connected = false
        lost = true
        TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, "notif_listener_lost", provider = "jeeny")
        runCatching { NotificationListenerService.requestRebind(android.content.ComponentName(this, SabbaqNotificationService::class.java)) }
        super.onListenerDisconnected()
    }

    /** An offer notification removed (taken, expired, refused): that offer ended, so a new one under the same key is decided. */
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        actedKeys.release(key)
        // A decision still waiting for this offer is dropped with it (audit A3-13).
        main.post { waitingDecisions.remove(key)?.let(main::removeCallbacks) }
    }

    /** The decisions waiting their grace, by notification key (main thread). */
    private val waitingDecisions = HashMap<String, Runnable>()
    // The zone stage as the window's decision runs it: a notification names no destination, and a driver who chose to
    // refuse offers whose destination is unknown near their zones is refused here too (audit H-03).
    private val zones = app.sabbaq.core.engine.zones.ZoneEngine(app.sabbaq.service.zones.ZoneStore)

    private fun handle(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val cfg = FleetRepository.effectiveConfig(Settings.engineConfig)
        // Only Jeeny posts this offer-notification format; Bolt and Petra are read from their windows only.
        if (RideApps.of(pkg, cfg.targetApp) != RideApp.JEENY) return
        val notification = sbn.notification ?: return

        // Jeeny's foreground notification reads «Current Ride» once a trip is assigned: the proof of a pending accept when
        // that trip is new (posted after the accept, none showing before; NotificationProof).
        if (NotificationAccepts.pending()) {
            NotificationAccepts.tripNotification(titleOf(notification), sbn.postTime, tripTitles(cfg))
        }
        // The administration turns this whole path off remotely (schema 11, «notification_accept»): the window path only.
        if (!cfg.policy.switches.notificationAccept) return

        // On connect the listener replays the notifications already showing: an offer is short-lived, so an older one is
        // stale and never acted on (Jeeny removes the offer when it expires or is taken elsewhere).
        if (System.currentTimeMillis() - sbn.postTime > OFFER_FRESH_MS) return
        val actions = notification.actions ?: return
        // The offer notification is the one that carries both an accept and a reject action.
        val acceptAction = actions.firstOrNull {
            it.actionIntent != null && JeenyNotificationReader.isAcceptAction(it.title?.toString(), cfg)
        } ?: return
        if (actions.none { JeenyNotificationReader.isRejectAction(it.title?.toString(), cfg) }) return
        // An offer arrived and accessibility is off: the moment a reminder matters (owner, 2026-11-22).
        runCatching { A11yLostAlert.offerWhileOff(this) }
        if (!EngineGate.open(this)) return

        val lines = NotificationAccess.lines(notification)
        val reader = JeenyNotificationReader(cfg)
        val ride = reader.read(lines)
        if (ride == null) {
            val miss = reader.lastMiss ?: "no_data"
            // A trip or online line is no offer: nothing to report or learn.
            if (miss != "not_offer_screen") {
                TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_miss:$miss", detail = reader.lastMissDetail, provider = "jeeny")
                ScreenSamples.captureNotification("jeeny", pkg, "notif_$miss", lines)
            }
            return
        }

        val identity = "${sbn.key}|${ride.price}|${ride.minutes}"
        // Marked now: Jeeny re-posts the heads-up while the decision waits for the window.
        if (!actedKeys.claim(identity, SystemClock.elapsedRealtime())) return
        // An offer read without its time or fare though the notification spoke of it: a new wording to learn.
        reader.lastGap?.let { gap -> ScreenSamples.captureNotification("jeeny", pkg, "notif_$gap", lines) }
        // Opened in front when the driver chose it (audit 31-05): the window, read in the grace below, has the destination.
        if (cfg.bringRideAppToFront) RideForegroundAssist.bring(this, notification.contentIntent, ::send)
        val key = sbn.key
        // The phone kept awake through the wait and the decision (audit 33-07): a delayed post can freeze in Doze.
        val wake = runCatching {
            (getSystemService(POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "sabbaq:notif-offer")
                .apply { setReferenceCounted(false); acquire(WAKE_MAX_MS) }
        }.getOrNull()
        val r = Runnable {
            waitingDecisions.remove(key)
            try { runCatching { decide(key, acceptAction.actionIntent, ride) } } finally { runCatching { if (wake?.isHeld == true) wake.release() } }
        }
        // Registered and scheduled in one step on the main thread (audit M-07): the wait is never on the queue unregistered,
        // where a removal of the notification could not reach it.
        // The wait fits what the window could add (audit 33-07): short with the screen off when no rule needs the window.
        val power = getSystemService(POWER_SERVICE) as? android.os.PowerManager
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? android.app.KeyguardManager
        val graceMs = app.sabbaq.core.engine.AdaptiveNotifGrace.ms(cfg.policy.timing.notifGraceMs, SabbaqA11yService.instance != null, ride, cfg,
            interactive = power?.isInteractive != false, locked = keyguard?.isKeyguardLocked == true)
        main.post {
            waitingDecisions.remove(key)?.let(main::removeCallbacks)
            waitingDecisions[key] = r
            main.postDelayed(r, graceMs)
        }
    }

    /** After the grace for the window: leave the offer to the window pipeline, or decide it here and send the accept. */
    private fun decide(key: String, accept: PendingIntent, ride: ParsedRide) {
        if (!EngineGate.open(this)) return
        // The settings as they are now, after the wait: a condition changed or the path switched off meanwhile counts (A3-13).
        val cfg = FleetRepository.effectiveConfig(Settings.engineConfig)
        if (!cfg.policy.switches.notificationAccept) return
        val now = SystemClock.elapsedRealtime()
        if (SabbaqA11yService.rideWindowInFront() || SabbaqA11yService.tappedRecently(now) || SabbaqA11yService.windowPipelineBusy()) {
            TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_window", provider = "jeeny")
            return
        }
        // The offer went (taken, expired, refused) while the decision waited.
        // An offer that cannot be seen still showing (the list unreadable) is not accepted (audit A3-13: it went through).
        val showing = runCatching { activeNotifications?.any { it.key == key } }.getOrNull()
        if (showing != true) {
            if (showing == null) TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_unverified", provider = "jeeny")
            return
        }

        SabbaqA11yService.noteNotificationOffer(now)
        TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_offer",
            detail = "p=${if (ride.price != null) 1 else 0},m=${if (ride.minutes != null) 1 else 0},src=notif", provider = "jeeny")
        val decision = DecisionEngine.decide(ride, cfg, false, zones)
        // The driver's numbers count a notification offer as the window counts its offers (audit 09 P0-2): one seen, then
        // matched or rejected, so «seen = matched + rejected + undecided» holds and a confirmed accept has its match.
        runCatching { app.sabbaq.stats.OfferStatsStore.recordVisibleCounted() }
        if (!decision.accept) {
            val reason = decision.reason.orEmpty().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '.' || it == ':' }
                .ifEmpty { "rejected" }
            runCatching { app.sabbaq.stats.OfferStatsStore.recordRejectedCounted(reason) }
            TelemetryRepository.trace(TelemetryStage.REJECTED, ("notif_$reason").take(48), provider = "jeeny")
            return
        }
        // The remote engine package holds this accept at the same hook that holds a window tap (EngineHooks.ACTION).
        if (heldByPackage(ride, decision.reason, cfg)) {
            TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_hook_hold", provider = "jeeny")
            return
        }
        // Matched when the accept goes out, as the window path counts it at its tap (Gemini 279 #109): a held offer is
        // neither matched nor rejected, so the driver's numbers of the two paths agree.
        runCatching { app.sabbaq.stats.OfferStatsStore.recordMatchedCounted() }
        // A trip already on (its notification or screen) cannot prove this accept: only a new one can.
        val tripShowing = SabbaqA11yService.tripScreenRecently(now) || runCatching {
            activeNotifications?.any { RideApps.of(it.packageName, cfg.targetApp) == RideApp.JEENY &&
                NotificationProof.isTripTitle(titleOf(it.notification), tripTitles(cfg)) }
        }.getOrNull() == true
        val wall = System.currentTimeMillis()
        if (send(accept)) {
            SabbaqA11yService.noteNotificationAccept(now)
            NotificationAccepts.sent(now, ride.price, wall, tripShowing)
            TelemetryRepository.trace(TelemetryStage.ACCEPT_DISPATCHED, "notif_accept", provider = "jeeny")
        } else {
            TelemetryRepository.trace(TelemetryStage.ACCEPT_DISPATCHED, "notif_accept_failed", provider = "jeeny")
        }
    }

    /**
     * Whether the live engine package answers `tap: false` at [EngineHooks.ACTION] for this accept, given the facts a window
     * tap gives it plus `kind: "notif_accept"`; false when no package is live, it gives no answer in time, or keeps the
     * phone's decision (EngineHost.hookSays, the same rule).
     */
    private fun heldByPackage(ride: ParsedRide, reason: String?, cfg: EngineConfig): Boolean {
        if (!RemoteEngine.live) return false
        val answer = runCatching {
            RemoteEngine.hook(EngineHooks.ACTION, buildJsonObject {
                put("kind", "notif_accept"); put("accept", true); reason?.let { put("reason", it) }
                ride.price?.let { put("price", it) }; ride.minutes?.let { put("minutes", it) }
                put("provider", "jeeny"); put("pending", false); put("source", "notif")
            }, cfg)
        }.getOrNull() ?: return false
        return (answer["tap"] as? JsonPrimitive)?.content == "false"
    }

    /**
     * Sends Jeeny's accept action, which starts its main activity. From Android 14 the sender's own right to start an
     * activity in the background (Sabbaq's overlay permission, its bound accessibility service) counts only when the
     * sender opts in; on a locked screen Sabbaq is not visible, so Android 16 needs «always», not «if visible».
     */
    private fun send(intent: PendingIntent): Boolean = runCatching {
        val options = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic().apply {
            @Suppress("DEPRECATION")
            setPendingIntentBackgroundActivityStartMode(
                if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }.toBundle() else null
        intent.send(this, 0, null, null, null, null, options)
    }.isSuccess

    private fun titleOf(n: Notification?): String? = n?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    /** «Current Ride» and the policy's Jeeny trip phrases (a localized title is added remotely). */
    private fun tripTitles(cfg: EngineConfig) = NotificationProof.titles(runCatching { cfg.policy.list("jeeny.active_ride") }.getOrDefault(emptyList()))

    companion object {
        /** The longest the phone is kept awake for one notification offer (wait plus decision). */
        private const val WAKE_MAX_MS = 2_500L
        /** The listener is bound now (between onListenerConnected and onListenerDisconnected). */
        @Volatile var connected = false
            private set
        @Volatile private var lost = false

        /** Access granted but the listener not bound (KeeperService, every minute): ask Android to bind it again. */
        fun rebindIfLost(context: android.content.Context) {
            if (connected || !NotificationAccess.isGranted(context)) return
            runCatching { NotificationListenerService.requestRebind(android.content.ComponentName(context, SabbaqNotificationService::class.java)) }
        }

        /** An offer notification older than this (e.g. replayed when the listener connects) is stale and not acted on. */
        private const val OFFER_FRESH_MS = 25_000L
        /** No second decision on the same offer notification within this window (Jeeny re-posts the heads-up). */
        private const val ACT_COOLDOWN_MS = 120_000L

        private val actedKeys = ActedKeys()

        /**
         * The offer notifications already decided, so a re-post of the same offer is not decided twice; a removed
         * notification releases its claims, so the next offer with the same fare and minutes under the same key is decided.
         */
        internal class ActedKeys {
            private val acted = object : LinkedHashMap<String, Long>(16, 0.75f, false) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 64
            }

            /** True, and remembered, when [key] was not decided in the last [ACT_COOLDOWN_MS]. */
            @Synchronized fun claim(key: String, nowMs: Long): Boolean {
                val at = acted[key]
                if (at != null && nowMs - at < ACT_COOLDOWN_MS) return false
                acted[key] = nowMs
                return true
            }

            /** Forgets every claim of notification [key] (its identities start "key|"): its offer ended. */
            @Synchronized fun release(key: String) {
                acted.keys.removeAll { it.startsWith("$key|") }
            }
        }
    }
}
