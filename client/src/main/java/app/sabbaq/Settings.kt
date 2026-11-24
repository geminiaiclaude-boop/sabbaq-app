package app.sabbaq

import android.content.Context
import android.content.SharedPreferences
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.voice.VoicePreferences
import app.sabbaq.voice.VoiceRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** إعدادات غير حساسة فقط؛ رموز الجلسات ومعرّفات الأجهزة لا تُخزَّن هنا. */
object Settings {
    @Volatile
    private var preferences: SharedPreferences? = null
    // Read without the lock on every accessibility event (audit A3-12: a save's disk write held the main thread behind it).
    @Volatile private var cachedConfig: EngineConfig? = null

    /** Saved settings may carry fields a later release removed; they must not reset the rest. */
    private val storedJson = Json { ignoreUnknownKeys = true }

    @Volatile
    private var appContext: Context? = null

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

    private val GATE_KEYS by lazy { setOf(KEY_MONITORING_WANTED, KEY_A11Y_DISCLOSURE_VERSION, KEY_SUBSCRIPTION_ENDS_AT, KEY_NEWEST_SEEN) }

    // Held in a field: SharedPreferences keeps listeners weakly.
    private val gateInputsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in GATE_KEYS) gateInputsCounter.incrementAndGet()
    }

    /**
     * Clears the in-process «active» flag only. Monitoring itself survives a process death: the session is kept
     * encrypted (SessionVault) and the paid period on the phone (rule 1.6), so the keeper resumes it on its own.
     */
    fun clearProcessAuthorizationState() {
        isActive = false
    }

    /** The driver's acceptance settings, the reference engine's field set and defaults (engine notes). */
    var engineConfig: EngineConfig
        get() = cachedConfig ?: synchronized(this) {
            cachedConfig ?: run {
                val stored = prefs().getString(KEY_ENGINE_CONFIG, null)
                // EngineConfigStore reads settings saved by older versions with their defaults.
                val value = stored?.let { app.sabbaq.core.engine.EngineConfigStore.decode(it) } ?: EngineConfig()
                cachedConfig = value
                value
            }
        }
        set(value) {
            synchronized(this) {
                val encoded = app.sabbaq.core.engine.EngineConfigStore.encode(value)
                prefs().edit().putString(KEY_ENGINE_CONFIG, encoded).apply()
                // The saved settings as the next read decodes them, at once: no read decodes them again (audit A3-12).
                cachedConfig = app.sabbaq.core.engine.EngineConfigStore.decode(encoded)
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
            if (changed && value) lastMonitoringStartedAtMs = System.currentTimeMillis()
        }

    /** The secret of the reminder's «شغّل سبّاق» now shown; empty = none (PausedOfferReminder.takeStartToken). */
    var reminderStartToken: String
        get() = runCatching { prefs().getString("reminder_start_token", "") ?: "" }.getOrDefault("")
        set(value) { runCatching { prefs().edit().putString("reminder_start_token", value).apply() } }

    /** When this administrator's app last deleted orphaned support files (0085); once a day. */
    var supportCleanupAtMs: Long
        get() = runCatching { prefs().getLong("admin_support_cleanup_at", 0L) }.getOrDefault(0L)
        set(value) { runCatching { prefs().edit().putLong("admin_support_cleanup_at", value).apply() } }

    /** When a start failed for want of something on the phone; 0 = none (PendingStart, MonitoringStarter). */
    var startPendingAtMs: Long
        get() = runCatching { prefs().getLong("monitoring_start_pending_at", 0L) }.getOrDefault(0L)
        set(value) { runCatching { prefs().edit().putLong("monitoring_start_pending_at", value).apply() } }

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
        get() {
            val value = runCatching { prefs().getLong(KEY_SUBSCRIPTION_ENDS_AT, 0L) }.getOrDefault(0L)
            // A paid period whose seal does not match was written outside Sabbaq: not known (audit A3-03).
            return if (gateSealHolds()) value else 0L
        }
        set(value) {
            synchronized(gateSealLock) {
                runCatching { prefs().edit().putLong(KEY_SUBSCRIPTION_ENDS_AT, value).apply() }
                writeGateSeal()
            }
            gateInputsCounter.incrementAndGet()
        }

    /** Screen point of the last tap the ride app confirmed; turbo can reuse it. -1 = none. */
    var lastConfirmedTapX: Int
        get() = runCatching { prefs().getInt("last_confirmed_tap_x", -1) }.getOrDefault(-1)
        set(value) { runCatching { prefs().edit().putInt("last_confirmed_tap_x", value).apply() } }
    var lastConfirmedTapY: Int
        get() = runCatching { prefs().getInt("last_confirmed_tap_y", -1) }.getOrDefault(-1)
        set(value) { runCatching { prefs().edit().putInt("last_confirmed_tap_y", value).apply() } }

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
    var clockAnchorWallMs: Long
        get() = runCatching { prefs().getLong("clock_anchor_wall", 0L) }.getOrDefault(0L)
        set(value) { runCatching { prefs().edit().putLong("clock_anchor_wall", value).apply() } }
    var clockAnchorElapsedMs: Long
        get() = runCatching { prefs().getLong("clock_anchor_elapsed", -1L) }.getOrDefault(-1L)
        set(value) { runCatching { prefs().edit().putLong("clock_anchor_elapsed", value).apply() } }
    var clockAnchorBoot: Int
        get() = runCatching { prefs().getInt("clock_anchor_boot", -1) }.getOrDefault(-1)
        set(value) { runCatching { prefs().edit().putInt("clock_anchor_boot", value).apply() } }

    /** The phone's boot count (Android 7+), -1 when it does not give one. */
    fun bootCount(): Int = appContext?.let { c ->
        runCatching { android.provider.Settings.Global.getInt(c.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    } ?: -1

    /** Newest wall-clock time seen, to refuse a clock set back to extend the subscription. */
    var newestSeenMs: Long
        get() = runCatching { prefs().getLong(KEY_NEWEST_SEEN, 0L) }.getOrDefault(0L)
        set(value) {
            synchronized(gateSealLock) {
                runCatching { prefs().edit().putLong(KEY_NEWEST_SEEN, value).apply() }
                writeGateSeal()
            }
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

    private fun gateSealText(): String =
        "${runCatching { prefs().getLong(KEY_SUBSCRIPTION_ENDS_AT, 0L) }.getOrDefault(0L)}|${runCatching { prefs().getLong(KEY_NEWEST_SEEN, 0L) }.getOrDefault(0L)}"

    private fun writeGateSeal() {
        val text = gateSealText()
        val mac = GateSeal.mac(text) ?: return
        runCatching { prefs().edit().putString(KEY_GATE_SEAL, mac).putBoolean(KEY_GATE_SEALED, true).apply() }
        gateSealChecked = text
    }

    private fun gateSealHolds(): Boolean {
        val text = gateSealText()
        if (gateSealChecked == text) return true
        synchronized(gateSealLock) {
            val saved = runCatching { prefs().getString(KEY_GATE_SEAL, null) }.getOrNull()
            if (saved == null && runCatching { prefs().getBoolean(KEY_GATE_SEALED, false) }.getOrDefault(false).not()) {
                writeGateSeal()
                return true
            }
            val mac = GateSeal.mac(text) ?: return true
            val ok = saved != null && java.security.MessageDigest.isEqual(mac.toByteArray(), saved.toByteArray())
            // Reported once per broken value, and marked before the report so nothing it reads can report again.
            if (ok) gateSealChecked = text else if (gateSealReported != text) {
                gateSealReported = text
                runCatching { app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.GATE_BLOCKED, "gate_seal_broken") }
            }
            return ok
        }
    }

    /**
     * The floating control is shown (FloatingBubble). On by default: it appears as soon as "display
     * over other apps" is allowed, its only condition (owner, 2026-10-31). «إغلاق» on the control or
     * the dashboard switch turns it off; the switch turns it on again.
     */
    var floatingBubble: Boolean
        get() = runCatching { prefs().getBoolean("floating_control_shown", true) }.getOrDefault(true)
        set(value) { runCatching { prefs().edit().putBoolean("floating_control_shown", value).apply() } }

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

    suspend fun saveEngineConfig(value: EngineConfig): Boolean = withContext(Dispatchers.IO) {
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
                    .remove(KEY_OLD_FILTERS)
                    .putBoolean(KEY_IS_ACTIVE, false)
                    .remove(KEY_A11Y_DISCLOSURE_VERSION)
                    .remove(KEY_KNOWN_SUBSCRIBER)
                    .remove(KEY_MONITORING_WANTED)
                    .remove("referral_prompt_done")
                    // C-06: the next account on this phone inherits no paid period and no admin flag.
                    .putLong(KEY_SUBSCRIPTION_ENDS_AT, 1L)
                    .remove("last_signed_in_admin")
                    // Nothing of the last account reaches the next (audit A3-12): turbo's saved point, the referral
                    // in flight, the start wish and the start tokens.
                    .remove("last_confirmed_tap_x").remove("last_confirmed_tap_y")
                    .remove("pending_referral_code").remove("referral_claim_outcome")
                    .remove("monitoring_start_pending_at").remove("monitoring_last_started_at")
                    .remove("reminder_start_token")
                    .commit()
            }.getOrDefault(false)
            if (cleared) synchronized(gateSealLock) { writeGateSeal() }
            if (cleared) cachedConfig = null
            cleared
        }
    }

    /**
     * A short buzz the moment an order is accepted, alongside the reference engine's accept tone. On by
     * default (an improvement over the reference, which only sounds the tone); the driver can turn it off
     * in «الصوت والتنبيهات». Belongs to the device like the other alert choices, so it survives sign-out.
     */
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
    private const val KEY_OLD_FILTERS = "filters"
    private const val KEY_IS_ACTIVE = "is_active"
    private const val KEY_A11Y_DISCLOSURE_VERSION = "a11y_disclosure_version"
    private const val KEY_KNOWN_SUBSCRIBER = "known_subscriber"
    private const val KEY_MONITORING_WANTED = "monitoring_wanted"
    private const val KEY_AUTOSTART_CONFIRMED = "autostart_confirmed"
    private const val KEY_SUBSCRIPTION_ENDS_AT = "subscription_ends_at"
    private const val KEY_NEWEST_SEEN = "newest_seen_ms"
    private const val KEY_GATE_SEAL = "gate_seal_v1"
    private const val KEY_GATE_SEALED = "gate_sealed_v1"
    private const val KEY_ROOT_GRANTED = "root_granted"
    private const val KEY_KEEPER_ALIVE = "keeper_alive_at"
    private const val A11Y_DISCLOSURE_VERSION = 1
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The keystore HMAC behind the tap gate's seal (Settings, audit A3-03); null when the phone's keystore gives no key. */
internal object GateSeal {
    private const val ALIAS = "sabbaq_gate_seal_v1"
    @Volatile private var key: javax.crypto.SecretKey? = null

    private fun key(): javax.crypto.SecretKey? = key ?: synchronized(this) {
        key ?: runCatching {
            val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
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
