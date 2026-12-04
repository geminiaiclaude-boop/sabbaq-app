package app.sabbaq

import android.content.Context
import android.content.SharedPreferences
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.voice.VoicePreferences
import app.sabbaq.voice.VoiceRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** إعدادات غير حساسة فقط؛ رموز الجلسات ومعرّفات الأجهزة لا تُخزَّن هنا. */
object Settings {
    @Volatile
    private var preferences: SharedPreferences? = null
    // Read without the lock on every accessibility event (audit A3-12: a save's disk write held the main thread behind it).
    @Volatile private var cachedConfig: EngineConfig? = null

    /** Saved settings may carry fields a later release removed; they must not reset the rest. */

    @Volatile
    private var appContext: Context? = null
    /** The application context once Settings is set up (for paths with no context of their own, as the notification accept). */
    val context: Context? get() = appContext

    fun init(context: Context) {
        appContext = context.applicationContext
        synchronized(this) {
            preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .also { it.registerOnSharedPreferenceChangeListener(gateInputsListener) }
            cachedConfig = null
            gateInputsCounter.incrementAndGet()
        }
    }

    /**
     * Bumped whenever a tap-gate input is written, by any path: the gate is worked out when its inputs change, not when
     * an offer arrives (owner, 2026-11-22: «ليس وقت هذه الأسئلة عند ظهور الطلب»; EngineGate.open).
     */
    // Bumped from the main thread, binder threads and IO alike: an atomic counter, so no bump is lost (audit A3-02).
    private val gateInputsCounter = java.util.concurrent.atomic.AtomicInteger()
    val gateInputsVersion: Int get() = gateInputsCounter.get()

    /** A gate input that is not a setting changed (the licence's forced update, audit 03 H-08): the gate is worked out again. */
    fun gateInputsChanged() { gateInputsCounter.incrementAndGet() }

    private val GATE_KEYS by lazy { setOf(KEY_MONITORING_WANTED, KEY_A11Y_DISCLOSURE_VERSION, KEY_SUBSCRIPTION_ENDS_AT, KEY_NEWEST_SEEN) }

    // Held in a field: SharedPreferences keeps listeners weakly.
    private val gateInputsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in GATE_KEYS) gateInputsCounter.incrementAndGet()
        if (key == null || key == KEY_FLOATING_SHOWN) floatingShownFlow.value = floatingBubble
    }

    /**
     * The floating control's show or hide choice as it changes, from the control's own close button too (audit 04 7.7:
     * the dashboard asked the system for it every second instead).
     */
    private val floatingShownFlow = kotlinx.coroutines.flow.MutableStateFlow(true)
    val floatingShown: kotlinx.coroutines.flow.StateFlow<Boolean> get() = floatingShownFlow.also { it.value = floatingBubble }

    /**
     * Clears the in-process «active» flag only. Monitoring itself survives a process death: the session is kept
     * encrypted (SessionVault) and the paid period on the phone (rule 1.6), so the keeper resumes it on its own.
     */
    fun clearProcessAuthorizationState() {
        isActive = false
    }

    /** The driver's acceptance settings, the reference engine's field set and defaults (engine notes). */
    // Read-only (audit F-08 / D-03): every write goes through saveEngineConfig under its lock; a setter under another
    // lock, unused, could have raced it.
    val engineConfig: EngineConfig
        get() = cachedConfig ?: synchronized(this) {
            cachedConfig ?: run {
                val stored = prefs().getString(KEY_ENGINE_CONFIG, null)
                // EngineConfigStore reads settings saved by older versions with their defaults.
                val value = stored?.let { app.sabbaq.core.engine.EngineConfigStore.decode(it) } ?: EngineConfig()
                cachedConfig = value
                value
            }
        }

    var isActive: Boolean
        get() = prefs().getBoolean(KEY_IS_ACTIVE, false)
        set(value) {
            // The accessibility service re-asserts false on every blocked event; writing only
            // on change keeps that hot path from queuing a disk write per event.
            val current = prefs()
            if (current.getBoolean(KEY_IS_ACTIVE, false) != value || !current.contains(KEY_IS_ACTIVE)) {
                current.edit().putBoolean(KEY_IS_ACTIVE, value).apply()
                appContext?.let { app.sabbaq.service.MonitoringTileService.requestRefresh(it) }
            }
        }

    /**
     * The driver's own choice to keep monitoring on, kept across restarts. [isActive] is the
     * runtime gate the accessibility service reads; it is only re-opened after the license is
     * confirmed again, while this flag survives so monitoring resumes on its own.
     */
    var monitoringWanted: Boolean
        get() = runCatching { prefs().getBoolean(KEY_MONITORING_WANTED, false) }.getOrDefault(false)
        set(value) {
            val changed = runCatching { prefs().getBoolean(KEY_MONITORING_WANTED, false) != value }.getOrDefault(true)
            runCatching { prefs().edit().putBoolean(KEY_MONITORING_WANTED, value).apply() }
            gateInputsCounter.incrementAndGet()
            // The administration sees the new state now, not at the next 5-minute heartbeat.
            if (changed) runCatching { app.sabbaq.telemetry.TelemetryRepository.heartbeatNow() }
            // The quick-settings tile shows the new state even when the change came from the app or the bubble.
            if (changed) appContext?.let { app.sabbaq.service.MonitoringTileService.requestRefresh(it) }
            // The start time is written by the keeper once it really runs (audit F-04: a start Android refused counted
            // as the driver's first start, and the setup reminders took it for one).
        }

    /** The secret of the reminder's «شغّل سبّاق» now shown; empty = none (PausedOfferReminder.takeStartToken). */
    /** This phone's tap methods and their confirmations (AdaptiveTapOrder.export), kept across restarts. */
    var adaptiveTapCounts: String
        get() = runCatching { prefs().getString("adaptive_tap_counts", "") ?: "" }.getOrDefault("")
        set(value) { runCatching { prefs().edit().putString("adaptive_tap_counts", value).apply() } }

    var reminderStartToken: String
        get() = runCatching { prefs().getString("reminder_start_token", "") ?: "" }.getOrDefault("")
        set(value) { runCatching { prefs().edit().putString("reminder_start_token", value).apply() } }

    /** When a start failed for want of something on the phone; 0 = none (PendingStart, MonitoringStarter). */
    var startPendingAtMs: Long
        get() = runCatching { prefs().getLong("monitoring_start_pending_at", 0L) }.getOrDefault(0L)
        set(value) { runCatching { prefs().edit().putLong("monitoring_start_pending_at", value).apply() } }

    /** The installed ride app was looked at once for the first choice of the target app (audit 33-17). */
    var targetAppAutoChecked: Boolean
        get() = runCatching { prefs().getBoolean("target_app_auto_checked", false) }.getOrDefault(false)
        set(value) { runCatching { prefs().edit().putBoolean("target_app_auto_checked", value).apply() } }

    /** When the driver last switched monitoring on; 0 = never (SetupReminders). */
    var lastMonitoringStartedAtMs: Long
        get() = runCatching { prefs().getLong("monitoring_last_started_at", 0L) }.getOrDefault(0L)
        set(value) { runCatching { prefs().edit().putLong("monitoring_last_started_at", value).apply() } }

    /**
     * Turns monitoring off and records why (`PAUSED monitoring_off:<cause>`): a driver's offers met
     * «service_paused» for a night with nothing saying what had stopped it (2026-11-02).
     */
    fun stopMonitoring(cause: String) {
        val was = monitoringWanted
        monitoringWanted = false
        // Off by a cause, not dead: the next start measures no gap from the last minute it ran (KeeperGap).
        keeperAliveAtMs = 0L
        when {
            app.sabbaq.core.engine.PendingStart.forgets(cause) -> startPendingAtMs = 0L
            app.sabbaq.core.engine.PendingStart.remembers(cause) && !(cause.startsWith("auto_fail.") && startPendingAtMs > 0L) ->
                startPendingAtMs = System.currentTimeMillis()
        }
        if (was) runCatching {
            app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.PAUSED, "monitoring_off:$cause")
        }
    }

    /**
     * Subscription end (wall-clock epoch ms) saved from the last licence answer; 0 = not known
     * yet. With [newestSeenMs] it is all the tap gate needs (the reference engine's isSnipingAllowedNow).
     */
    var subscriptionEndsAtMs: Long
        // A paid period whose seal does not match was written outside Sabbaq: not known (audit A3-03).
        get() = synchronized(gateSealLock) { if (gateSealHoldsLocked()) sealedStored().ends else 0L }
        set(value) {
            sealedWrite { it.copy(ends = value) }
            gateInputsCounter.incrementAndGet()
        }

    /** Screen point of the last tap the ride app confirmed; turbo can reuse it. -1 = none. */
    var lastConfirmedTapX: Int
        get() = runCatching { prefs().getInt("last_confirmed_tap_x", -1) }.getOrDefault(-1)
        set(value) { runCatching { prefs().edit().putInt("last_confirmed_tap_x", value).apply() } }
    var lastConfirmedTapY: Int
        get() = runCatching { prefs().getInt("last_confirmed_tap_y", -1) }.getOrDefault(-1)
        set(value) { runCatching { prefs().edit().putInt("last_confirmed_tap_y", value).apply() } }

    /** The marketing agent of this install (0210, AgentLink): none, found, reported, done. */
    var agentState: String?
        get() = runCatching { prefs().getString("agent_state", null) }.getOrNull()
        set(value) { runCatching { prefs().edit().apply { if (value.isNullOrBlank()) remove("agent_state") else putString("agent_state", value) }.apply() } }
    /** The agent's link slug read at the first launch. */
    var agentSlug: String?
        get() = runCatching { prefs().getString("agent_slug", null) }.getOrNull()
        set(value) { runCatching { prefs().edit().apply { if (value.isNullOrBlank()) remove("agent_slug") else putString("agent_slug", value) }.apply() } }
    /** apk or play: where the slug was read. */
    var agentChannel: String?
        get() = runCatching { prefs().getString("agent_channel", null) }.getOrNull()
        set(value) { runCatching { prefs().edit().apply { if (value.isNullOrBlank()) remove("agent_channel") else putString("agent_channel", value) }.apply() } }
    /** The random id this install was reported with, before any account. */
    var agentInstallId: String?
        get() = runCatching { prefs().getString("agent_install_id", null) }.getOrNull()
        set(value) { runCatching { prefs().edit().apply { if (value.isNullOrBlank()) remove("agent_install_id") else putString("agent_install_id", value) }.apply() } }

    /** An invite code waiting to be claimed once the account exists (none is typed at sign-in any more). */
    var pendingReferralCode: String?
        get() = runCatching { prefs().getString("pending_referral_code", null) }.getOrNull()
        set(value) { runCatching { prefs().edit().apply { if (value.isNullOrBlank()) remove("pending_referral_code") else putString("pending_referral_code", value) }.apply() } }

    /** Result of claiming that code ("ok" or the server's reason), shown once on the referral page. */
    var referralClaimOutcome: String?
        get() = runCatching { prefs().getString("referral_claim_outcome", null) }.getOrNull()
        set(value) { runCatching { prefs().edit().apply { if (value == null) remove("referral_claim_outcome") else putString("referral_claim_outcome", value) }.apply() } }

    /**
     * The last licence answer's server time with the monotonic clock and the boot it was read in (TrustedClock, audit
     * A1-01). Not a gate input of its own: EngineGate reads it on each check, and a new anchor drops its window.
     */
    // Sealed with the paid period (audit C-01): the server's time decides the clock (SnipingGate), so an anchor edited
    // on a rooted phone with the clock set back would stretch the period. A broken seal reads as no anchor.
    val clockAnchorWallMs: Long get() = synchronized(gateSealLock) { if (gateSealHoldsLocked()) sealedStored().anchorWall else 0L }
    val clockAnchorElapsedMs: Long get() = synchronized(gateSealLock) { if (gateSealHoldsLocked()) sealedStored().anchorElapsed else -1L }
    val clockAnchorBoot: Int get() = synchronized(gateSealLock) { if (gateSealHoldsLocked()) sealedStored().anchorBoot else -1 }

    /** The three parts of the server-time anchor, written and sealed together. */
    fun setClockAnchor(wallMs: Long, elapsedMs: Long, boot: Int) =
        sealedWrite { it.copy(anchorWall = wallMs, anchorElapsed = elapsedMs, anchorBoot = boot) }

    /** The phone's boot count (Android 7+), -1 when it does not give one. */
    fun bootCount(): Int = appContext?.let { c ->
        runCatching { android.provider.Settings.Global.getInt(c.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    } ?: -1

    /** Newest wall-clock time seen, to refuse a clock set back to extend the subscription. */
    var newestSeenMs: Long
        get() = runCatching { prefs().getLong(KEY_NEWEST_SEEN, 0L) }.getOrDefault(0L)
        set(value) {
            sealedWrite { it.copy(newest = value) }
            gateInputsCounter.incrementAndGet()
        }

    /*
     * The tap gate's two saved times are sealed (audit A3-03): an HMAC of both by a key Android keeps in its keystore,
     * which no app and no file copy can read. A rooted phone can edit the preferences file, not forge the seal, so a paid
     * period written by hand reads as unknown and the gate waits for the server. The first run after this update seals
     * what is saved (nothing told it apart before). A phone whose keystore gives no key keeps the old behaviour.
     */
    private val gateSealLock = Any()
    @Volatile private var gateSealChecked: String? = null
    @Volatile private var gateSealReported: String? = null

    /** The sealed gate inputs as stored: the paid period, the newest time seen and the server-time anchor (seal v2). */
    private data class SealedInputs(val ends: Long, val newest: Long, val anchorWall: Long, val anchorElapsed: Long, val anchorBoot: Int) {
        val text: String get() = "v2|$ends|$newest|$anchorWall|$anchorElapsed|$anchorBoot"
        /** What the first seal (v1, before the anchor was sealed) covered. */
        val legacyText: String get() = "$ends|$newest"
    }

    private fun sealedStored(): SealedInputs = runCatching {
        val p = prefs()
        SealedInputs(p.getLong(KEY_SUBSCRIPTION_ENDS_AT, 0L), p.getLong(KEY_NEWEST_SEEN, 0L), p.getLong(KEY_ANCHOR_WALL, 0L),
            p.getLong(KEY_ANCHOR_ELAPSED, -1L), p.getInt(KEY_ANCHOR_BOOT, -1))
    }.getOrDefault(SealedInputs(0L, 0L, 0L, -1L, -1))

    /**
     * Writes the sealed inputs and their seal in one edit (audit H-01: two edits, and a process killed between them left a
     * value with the old seal). Over a broken seal the other inputs are not carried into the new seal as they stand (they
     * were written outside Sabbaq): the paid period and the anchor start unknown, so a later honest write cannot seal a
     * forged period (audit C-01).
     */
    private fun sealedWrite(change: (SealedInputs) -> SealedInputs) = synchronized(gateSealLock) {
        val stored = sealedStored()
        val base = if (gateSealHoldsLocked()) stored else SealedInputs(0L, stored.newest, 0L, -1L, -1)
        val next = change(base)
        val mac = GateSeal.mac(next.text)
        runCatching {
            val e = prefs().edit().putLong(KEY_SUBSCRIPTION_ENDS_AT, next.ends).putLong(KEY_NEWEST_SEEN, next.newest)
                .putLong(KEY_ANCHOR_WALL, next.anchorWall).putLong(KEY_ANCHOR_ELAPSED, next.anchorElapsed).putInt(KEY_ANCHOR_BOOT, next.anchorBoot)
            // The first seal goes with the first v2 written (audit 02 C-01): left, deleting v2 had v1 vouch for forged anchors.
            if (mac != null) e.putString(KEY_GATE_SEAL2, mac).putBoolean(KEY_GATE_SEALED, true).remove(KEY_GATE_SEAL)
            e.apply()
        }
        if (mac != null) gateSealChecked = next.text
    }

    /**
     * Whether the stored inputs are Sabbaq's own, read and checked under [gateSealLock] (audit H-01: the text was read
     * outside it, so a write between read the new seal against the old text and closed a paid driver's gate). A first
     * seal (v1) that holds is carried to v2; with no seal at all the first run after the seal arrived seals what is
     * stored, unless this phone's key already existed or a seal was ever written: then the seal was removed by hand
     * (audit C-01: deleting both seal lines had any period sealed as genuine). A phone whose keystore gives no key keeps
     * the old behaviour.
     */
    private fun gateSealHoldsLocked(): Boolean {
        val s = sealedStored()
        val text = s.text
        if (gateSealChecked == text) return true
        val p = runCatching { prefs() }.getOrNull() ?: return true
        val saved = runCatching { p.getString(KEY_GATE_SEAL2, null) }.getOrNull()
        val ok = if (saved != null) {
            val mac = GateSeal.mac(text) ?: return true
            java.security.MessageDigest.isEqual(mac.toByteArray(), saved.toByteArray())
        } else {
            val legacy = runCatching { p.getString(KEY_GATE_SEAL, null) }.getOrNull()
            val legacyMac = GateSeal.mac(s.legacyText) ?: return true
            when {
                legacy != null -> java.security.MessageDigest.isEqual(legacyMac.toByteArray(), legacy.toByteArray())
                runCatching { p.getBoolean(KEY_GATE_SEALED, false) }.getOrDefault(false) || GateSeal.keyExisted -> false
                else -> true
            }.also { good -> if (good) sealNow(s) }
        }
        // Reported once per broken value, and marked before the report so nothing it reads can report again.
        if (ok) gateSealChecked = text else if (gateSealReported != text) {
            gateSealReported = text
            runCatching { app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.GATE_BLOCKED, "gate_seal_broken") }
        }
        return ok
    }

    private fun sealNow(s: SealedInputs) {
        val mac = GateSeal.mac(s.text) ?: return
        runCatching { prefs().edit().putString(KEY_GATE_SEAL2, mac).putBoolean(KEY_GATE_SEALED, true).remove(KEY_GATE_SEAL).apply() }
        gateSealChecked = s.text
    }

    /**
     * The floating control is shown (FloatingBubble). On by default: it appears as soon as "display
     * over other apps" is allowed, its only condition (owner, 2026-10-31). «إغلاق» on the control or
     * the dashboard switch turns it off; the switch turns it on again.
     */
    private const val KEY_FLOATING_SHOWN = "floating_control_shown"

    var floatingBubble: Boolean
        get() = runCatching { prefs().getBoolean(KEY_FLOATING_SHOWN, true) }.getOrDefault(true)
        set(value) { runCatching { prefs().edit().putBoolean(KEY_FLOATING_SHOWN, value).apply() } }

    var floatingBubbleX: Int
        get() = runCatching { prefs().getInt("floating_bubble_x", 0) }.getOrDefault(0)
        set(value) { runCatching { prefs().edit().putInt("floating_bubble_x", value).apply() } }

    var floatingBubbleY: Int
        get() = runCatching { prefs().getInt("floating_bubble_y", 200) }.getOrDefault(200)
        set(value) { runCatching { prefs().edit().putInt("floating_bubble_y", value).apply() } }

    /** The driver confirmed the phone maker's auto-start setting (it cannot be read back). */
    /** A phone-maker setting the screen showed as set (DeviceSetup), or the driver said so after a check could not tell. */
    fun deviceSetupDone(key: String): Boolean = runCatching { prefs().getBoolean("device_setup_done_$key", false) }.getOrDefault(false)
    fun markDeviceSetupDone(key: String) { runCatching { prefs().edit().putBoolean("device_setup_done_$key", true).apply() } }
    fun deviceSetupTried(key: String): Boolean = runCatching { prefs().getBoolean("device_setup_tried_$key", false) }.getOrDefault(false)
    fun markDeviceSetupTried(key: String) { runCatching { prefs().edit().putBoolean("device_setup_tried_$key", true).apply() } }

    /** The phone gave Sabbaq root once (RootShell): it may restore the accessibility service Android switched off. */
    var rootGranted: Boolean
        get() = runCatching { prefs().getBoolean(KEY_ROOT_GRANTED, false) }.getOrDefault(false)
        set(value) { runCatching { prefs().edit().putBoolean(KEY_ROOT_GRANTED, value).apply() } }

    /** The keeper's last minute alive (KeeperGap): how long monitoring was dead is measured from it on the next start. */
    var keeperAliveAtMs: Long
        get() = runCatching { prefs().getLong(KEY_KEEPER_ALIVE, 0L) }.getOrDefault(0L)
        set(value) { runCatching { prefs().edit().putLong(KEY_KEEPER_ALIVE, value).apply() } }

    var autostartConfirmed: Boolean
        get() = runCatching { prefs().getBoolean(KEY_AUTOSTART_CONFIRMED, false) }.getOrDefault(false)
        set(value) { runCatching { prefs().edit().putBoolean(KEY_AUTOSTART_CONFIRMED, value).apply() } }

    /** Consent is independent from licensing and never grants account access. */
    var a11yDisclosureAccepted: Boolean
        get() = prefs().getInt(KEY_A11Y_DISCLOSURE_VERSION, 0) == A11Y_DISCLOSURE_VERSION
        set(value) {
            prefs().edit().putInt(KEY_A11Y_DISCLOSURE_VERSION,
                if (value) A11Y_DISCLOSURE_VERSION else 0).apply()
            gateInputsCounter.incrementAndGet()
            if (!value) isActive = false
        }

    /** A validated draft is committed as one document, on IO, before the UI reports success. */
    private val saveLock = Any()

    /** The shift run the driver stepped aside by editing their limits during it (Gemini 279 #270); its next run applies. */
    val shiftOverrideKey: String?
        get() = runCatching { prefs().getString(KEY_SHIFT_OVERRIDE, null) }.getOrNull()

    suspend fun saveEngineConfig(value: EngineConfig): Boolean = withContext(Dispatchers.IO) {
        // An edit of the fare, time or hourly limits during a shift is the driver's: the shift steps aside until this run
        // of it ends (Gemini 279 #270: it wrote over the edit at once).
        val before = engineConfig
        if (app.sabbaq.core.engine.ShiftSchedule.limitsChanged(before, value)) {
            app.sabbaq.fleet.FleetRepository.shiftRun(value)?.let { (_, key) ->
                runCatching { prefs().edit().putString(KEY_SHIFT_OVERRIDE, key).apply() }
            }
        }
        // The disk write under its own lock: readers take the cached settings without waiting for it (audit A3-12).
        synchronized(saveLock) {
            val encoded = app.sabbaq.core.engine.EngineConfigStore.encode(value)
            val saved = runCatching { prefs().edit().putString(KEY_ENGINE_CONFIG, encoded).commit() }.getOrDefault(false)
            if (saved) synchronized(this@Settings) { cachedConfig = app.sabbaq.core.engine.EngineConfigStore.decode(encoded) }
            saved
        }.also { saved ->
            if (saved) withContext(Dispatchers.Main) {
                app.sabbaq.service.SabbaqA11yService.instance?.onConfigSaved()
                appContext?.let { app.sabbaq.service.KeeperService.resumeIfWanted(it) }
            }
        }
    }

    /**
     * After the account is deleted on the server nothing tied to it may stay on the
     * device. Display preferences (theme) are kept because they belong to the device.
     */
    fun clearAccountData(): Boolean {
        return synchronized(this) {
            val cleared = runCatching {
                prefs().edit()
                    .remove(KEY_ENGINE_CONFIG)
                    // Keys of older versions no code writes any more (audit D-09): removed for a phone that upgraded.
                    .remove(KEY_OLD_FILTERS)
                    .putBoolean(KEY_IS_ACTIVE, false)
                    .remove(KEY_A11Y_DISCLOSURE_VERSION)
                    .remove(KEY_KNOWN_SUBSCRIBER)
                    .remove(KEY_MONITORING_WANTED)
                    .remove("referral_prompt_done")
                    // Nothing of the last account reaches the next (audit A3-12): turbo's saved point, the referral
                    // in flight, the start wish and the start tokens.
                    .remove("last_confirmed_tap_x").remove("last_confirmed_tap_y")
                    .remove("pending_referral_code").remove("referral_claim_outcome")
                    .remove("monitoring_start_pending_at").remove("monitoring_last_started_at")
                    .remove("reminder_start_token")
                    .commit()
            }.getOrDefault(false)
            // C-06: the next account on this phone inherits no paid period, written with its seal in one edit.
            if (cleared) sealedWrite { it.copy(ends = 1L) }
            if (cleared) cachedConfig = null
            cleared
        }
    }

    /**
     * A short buzz the moment an order is accepted, alongside the reference engine's accept tone. On by
     * default (an improvement over the reference, which only sounds the tone); the driver can turn it off
     * in «الصوت والتنبيهات». Belongs to the device like the other alert choices, so it survives sign-out.
     */
    /** The «destination not found» choice was put to the driver when they first turned this zone list on (audit 31-08). */
    fun unknownPolicyAsked(exclude: Boolean): Boolean =
        runCatching { prefs().getBoolean(if (exclude) "unknown_asked_exclude" else "unknown_asked_include", false) }.getOrDefault(true)
    fun markUnknownPolicyAsked(exclude: Boolean) {
        runCatching { prefs().edit().putBoolean(if (exclude) "unknown_asked_exclude" else "unknown_asked_include", true).apply() }
    }

    /** Road alerts (audit 31-10): on only when the driver turned them on, alerted within their chosen distance. */
    var roadAlertsOn: Boolean
        get() = runCatching { prefs().getBoolean("road_alerts_on", false) }.getOrDefault(false)
        set(value) { runCatching { prefs().edit().putBoolean("road_alerts_on", value).apply() } }
    var roadAlertsDistanceKm: Int
        get() = runCatching { prefs().getInt("road_alerts_km", 5) }.getOrDefault(5)
        set(value) { runCatching { prefs().edit().putInt("road_alerts_km", value).apply() } }

    var vibrateOnAccept: Boolean
        get() = runCatching { prefs().getBoolean("vibrate_on_accept", true) }.getOrDefault(true)
        set(value) { runCatching { prefs().edit().putBoolean("vibrate_on_accept", value).apply() } }

    /** A paid subscription was confirmed on this device; only hides the trial offer, grants nothing. */
    var knownSubscriber: Boolean
        get() = runCatching { prefs().getBoolean(KEY_KNOWN_SUBSCRIBER, false) }.getOrDefault(false)
        set(value) { runCatching { prefs().edit().putBoolean(KEY_KNOWN_SUBSCRIBER, value).apply() } }

    /** Spoken alerts belong to the device (like the theme), so they survive sign-out. */
    var voicePreferences: VoicePreferences
        get() = runCatching {
            val p = prefs()
            VoicePreferences(
                enabled = p.getBoolean("voice_enabled", true),
                status = p.getBoolean("voice_status", true),
                problems = p.getBoolean("voice_problems", true),
                connection = p.getBoolean("voice_connection", true),
                subscription = p.getBoolean("voice_subscription", true),
                offers = p.getBoolean("voice_offers", true),
                evenWhenSilent = p.getBoolean("voice_even_silent", false),
                volume = VoiceRules.clampVolume(p.getFloat("voice_volume", 1f)),
                tripBrief = p.getBoolean("voice_trip_brief", false),
            )
        }.getOrDefault(VoicePreferences())
        set(value) {
            runCatching {
                prefs().edit()
                    .putBoolean("voice_enabled", value.enabled)
                    .putBoolean("voice_status", value.status)
                    .putBoolean("voice_problems", value.problems)
                    .putBoolean("voice_connection", value.connection)
                    .putBoolean("voice_subscription", value.subscription)
                    .putBoolean("voice_offers", value.offers)
                    .putBoolean("voice_even_silent", value.evenWhenSilent)
                    .putFloat("voice_volume", VoiceRules.clampVolume(value.volume))
                    .putBoolean("voice_trip_brief", value.tripBrief)
                    .apply()
            }
        }

    /** Light until the driver picks another look; the phone's own dark mode no longer decides (owner, 2026-11-10). */
    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(prefs().getString("theme_mode", null) ?: ThemeMode.LIGHT.name) }
            .getOrDefault(ThemeMode.LIGHT)
        set(value) { prefs().edit().putString("theme_mode", value.name).apply(); applyNightMode(value) }

    /** Hands the chosen look to Android, so the window behind Compose and the launch splash follow it. */
    fun applyNightMode(mode: ThemeMode = themeMode) {
        val compat = when (mode) {
            ThemeMode.SYSTEM -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            ThemeMode.LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.DARK -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        }
        if (androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode() != compat) androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(compat)
        if (android.os.Build.VERSION.SDK_INT >= 31) runCatching {
            appContext?.getSystemService(android.app.UiModeManager::class.java)?.setApplicationNightMode(when (mode) {
                ThemeMode.SYSTEM -> android.app.UiModeManager.MODE_NIGHT_AUTO
                ThemeMode.LIGHT -> android.app.UiModeManager.MODE_NIGHT_NO
                ThemeMode.DARK -> android.app.UiModeManager.MODE_NIGHT_YES
            })
        }
    }

    private fun prefs(): SharedPreferences = preferences
        ?: throw IllegalStateException("يجب استدعاء Settings.init قبل استخدام الإعدادات")

    private const val PREFERENCES_NAME = "sabbaq_prefs"
    private const val KEY_ENGINE_CONFIG = "engine_config"
    private const val KEY_SHIFT_OVERRIDE = "shift_override_run"
    private const val KEY_OLD_FILTERS = "filters"
    private const val KEY_IS_ACTIVE = "is_active"
    private const val KEY_A11Y_DISCLOSURE_VERSION = "a11y_disclosure_version"
    private const val KEY_KNOWN_SUBSCRIBER = "known_subscriber"
    private const val KEY_MONITORING_WANTED = "monitoring_wanted"
    private const val KEY_AUTOSTART_CONFIRMED = "autostart_confirmed"
    private const val KEY_SUBSCRIPTION_ENDS_AT = "subscription_ends_at"
    private const val KEY_NEWEST_SEEN = "newest_seen_ms"
    private const val KEY_GATE_SEAL = "gate_seal_v1"
    private const val KEY_GATE_SEAL2 = "gate_seal_v2"
    private const val KEY_GATE_SEALED = "gate_sealed_v1"
    private const val KEY_ANCHOR_WALL = "clock_anchor_wall"
    private const val KEY_ANCHOR_ELAPSED = "clock_anchor_elapsed"
    private const val KEY_ANCHOR_BOOT = "clock_anchor_boot"
    private const val KEY_ROOT_GRANTED = "root_granted"
    private const val KEY_KEEPER_ALIVE = "keeper_alive_at"
    private const val A11Y_DISCLOSURE_VERSION = 1
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The keystore HMAC behind the tap gate's seal (Settings, audit A3-03); null when the phone's keystore gives no key. */
internal object GateSeal {
    private const val ALIAS = "sabbaq_gate_seal_v1"
    @Volatile private var key: javax.crypto.SecretKey? = null

    /** The key was already in the keystore when this process first asked for it: a seal was made on this phone before. */
    @Volatile var keyExisted: Boolean = false
        private set

    private fun key(): javax.crypto.SecretKey? = key ?: synchronized(this) {
        key ?: runCatching {
            val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keyExisted = runCatching { store.containsAlias(ALIAS) }.getOrDefault(false)
            (store.getKey(ALIAS, null) as? javax.crypto.SecretKey) ?: javax.crypto.KeyGenerator
                .getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
                .apply { init(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS, android.security.keystore.KeyProperties.PURPOSE_SIGN).build()) }
                .generateKey()
        }.getOrNull().also { key = it }
    }

    fun mac(text: String): String? = runCatching {
        val k = key() ?: return null
        val m = javax.crypto.Mac.getInstance("HmacSHA256")
        m.init(k)
        android.util.Base64.encodeToString(m.doFinal(text.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
    }.getOrNull()
}
