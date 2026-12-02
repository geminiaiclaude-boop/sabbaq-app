package app.sabbaq.fleet

import kotlinx.coroutines.sync.withLock
import android.content.Context
import android.os.SystemClock
import app.sabbaq.BuildConfig
import app.sabbaq.core.AppRelease
import app.sabbaq.core.SharedLexicon
import app.sabbaq.core.UpdateState
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.network.FleetParser
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What the administration publishes to every app: the newest release (with the minimum version)
 * and the shared lexicon learned from the fleet. Both are cached on the device, so the minimum
 * keeps applying offline and a restart reads with the learned words at once.
 */
object FleetRepository {
    private const val PREFS = "sabbaq_fleet"
    private const val KEY_RELEASE = "release_v1"
    private const val KEY_LEXICON = "lexicon_v1"
    private const val REFRESH_INTERVAL_MS = 6 * 60 * 60_000L

    @Volatile private var appContext: Context? = null
    @Volatile private var lastRefreshAt = 0L
    private val releaseState = MutableStateFlow(AppRelease())
    @Volatile private var lexicon = SharedLexicon()
    @Volatile private var shadow = SharedLexicon()
    private class Merged(val own: EngineConfig, val lexicon: Int, val zones: ZonePolicyRepository.Policy, val result: EngineConfig, val city: String?,
                         val policy: app.sabbaq.core.engine.EnginePolicy, val shift: app.sabbaq.core.engine.Shift? = null)
    @Volatile private var merged: Merged? = null

    val release: StateFlow<AppRelease> = releaseState.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        EnginePolicyRepository.init(app)
        SocialLinks.init(app)
        OemSetupGuides.init(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_RELEASE, null)?.let { decode(it)?.let(FleetParser::release) }?.let { releaseState.value = it }
        prefs.getString(KEY_LEXICON, null)?.let(::decode)?.let { o ->
            FleetParser.lexicon(o)?.let { lexicon = it }
            shadow = FleetParser.shadow(o)
        }
    }

    fun updateState(): UpdateState = releaseState.value.state(BuildConfig.VERSION_CODE.toLong())

    /** Below the published minimum: the gate refuses taps until the driver updates. */
    /**
     * The release's minimum, or the licence answer's (audit 03 H-08: the licence's forced update reached the notice and
     * not the tap gate, which read the release checked every 6 hours alone, so an old build went on accepting).
     */
    fun updateRequired(): Boolean = updateState() == UpdateState.REQUIRED || app.sabbaq.network.SupabaseClient.appUpdateRequired

    fun lexicon(): SharedLexicon = lexicon

    /** Words the server asks every phone to test read-only (ShadowCheck). */
    fun shadow(): SharedLexicon = shadow

    /**
     * The driver's settings with the shared words and the administration's shared exclude zones
     * merged in; recomputed only when one of them changes.
     */
    /**
     * The driver's shift on at this phone's local time, or null; null too for the run the driver stepped aside by editing
     * their own limits during it (Gemini 279 #270: the shift wrote over the edit until it ended).
     */
    fun activeShift(own: EngineConfig = app.sabbaq.Settings.engineConfig): app.sabbaq.core.engine.Shift? {
        val (shift, key) = shiftRun(own) ?: return null
        return shift.takeIf { key != app.sabbaq.Settings.shiftOverrideKey }
    }

    /** The shift on now and its run's key, whatever the driver's edits. */
    fun shiftRun(own: EngineConfig = app.sabbaq.Settings.engineConfig): Pair<app.sabbaq.core.engine.Shift, String>? {
        if (own.shiftsJson.isBlank()) return null
        // Parsed once per saved list: this runs for every frame the engine reads.
        val list = shiftsParsed?.takeIf { it.first === own.shiftsJson }?.second
            ?: app.sabbaq.core.engine.ShiftSchedule.parse(own.shiftsJson).also { shiftsParsed = own.shiftsJson to it }
        val now = java.time.LocalDateTime.now()
        val day = now.dayOfWeek.value
        val minute = now.hour * 60 + now.minute
        val shift = app.sabbaq.core.engine.ShiftSchedule.active(list, day, minute) ?: return null
        return shift to app.sabbaq.core.engine.ShiftSchedule.runKey(shift, now.toLocalDate().toEpochDay(), day, minute)
    }

    /** True while a sent tap waits for its answer; the engine sets it while it runs (Gemini 279 #270). */
    @Volatile var tapPending: () -> Boolean = { false }
    @Volatile private var appliedShift: app.sabbaq.core.engine.Shift? = null
    @Volatile private var shiftChangeSeenAt = 0L

    /** The shift the floating control names: the one applied to the engine now. */
    fun appliedShiftName(): String? = appliedShift?.name

    /**
     * [now] once no tap waits for its answer, or 1.5 s after the change was first seen (ShiftSchedule.held); a change is
     * said on the floating control and, when voice alerts are on, aloud.
     */
    private fun heldShift(now: app.sabbaq.core.engine.Shift?): app.sabbaq.core.engine.Shift? {
        val applied = appliedShift
        if (now == applied) return now
        val t = SystemClock.elapsedRealtime()
        if (shiftChangeSeenAt == 0L) shiftChangeSeenAt = t
        val shown = app.sabbaq.core.engine.ShiftSchedule.held(applied, now, shiftChangeSeenAt, t, runCatching { tapPending() }.getOrDefault(false))
        if (shown != now) return shown
        appliedShift = now
        shiftChangeSeenAt = 0L
        runCatching { FloatingBubble.refresh() }
        val ar = app.sabbaq.LocaleManager.isArabic()
        val line = if (now != null) (if (ar) "بدأت وردية ${now.name}" else "Shift ${now.name} started")
            else (if (ar) "انتهت الوردية، وعادت شروطك" else "The shift ended; your own conditions are back")
        runCatching { app.sabbaq.voice.VoiceAnnouncer.announce(app.sabbaq.voice.VoiceKind.Status, line) }
        return now
    }
    @Volatile private var shiftsParsed: Pair<String, List<app.sabbaq.core.engine.Shift>>? = null

    fun effectiveConfig(own: EngineConfig): EngineConfig {
        val lex = lexicon
        val zones = ZonePolicyRepository.policy.value
        // The default zones follow the driver's city, so a new city recomputes the merge.
        val city = ZonePolicyRepository.city()
        val policy = EnginePolicyRepository.policy()
        // The shift on now (audit 33-10): its limits replace the driver's own while it holds, without touching what is saved.
        val shift = heldShift(activeShift(own))
        merged?.let { m -> if (m.own === own && m.lexicon == lex.version && m.zones === zones && m.city == city && m.policy === policy && m.shift == shift) return m.result }
        // The administration's engine policy (0031) rides with the settings; its turbo switch can turn turbo off for all.
        val result = ZonePolicyRepository.applyTo(lex.applyTo(own), city).let { c ->
            c.copy(policy = policy, turboModeEnabled = c.turboModeEnabled && policy.switches.turbo)
        }.let { app.sabbaq.core.engine.ShiftSchedule.apply(it, shift) }
        merged = Merged(own, lex.version, zones, result, city, policy, shift)
        return result
    }

    /**
     * Fetches the release, the lexicon, the zone and engine policies and the community links when the cached copy is
     * older than six hours (or [force]). Any part the server did not answer is fetched again in the background on
     * [app.sabbaq.core.RetrySchedule] (owner, 2026-11-11), so a phone offline at that moment catches up by itself.
     * True when every part was fetched (or there is nothing to fetch yet).
     */
    suspend fun refreshIfStale(force: Boolean = false): Boolean = refreshing.withLock { refreshLocked(force) }

    /** The screen, the monitoring service and the update job ask together: one round of the five fetches at a time (audit 03 M-06). */
    private val refreshing = kotlinx.coroutines.sync.Mutex()

    private suspend fun refreshLocked(force: Boolean): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!force && lastRefreshAt != 0L && now - lastRefreshAt < REFRESH_INTERVAL_MS) return true
        if (!SupabaseClient.hasSavedSession()) return true
        // A cold start by the periodic job has the session only on disk: resumed first, or every fetch below failed for
        // want of it and the retry loop ran on for nothing (audit A4-05).
        if (SupabaseClient.accountKey() == null) {
            try { SupabaseClient.restoreSession() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        }
        // Still no session (offline): the five calls would all fail for want of it (audit 03 M-06); the retry asks later.
        if (SupabaseClient.accountKey() == null) {
            if (!BackgroundRetry.running(RETRY_KEY)) BackgroundRetry.retry(RETRY_KEY) { refreshIfStale(force = true) }
            return false
        }
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var any = false
        var all = true
        SupabaseClient.appUpdateInfo().getOrNull().also { if (it == null) all = false }?.let { r ->
            val before = updateState()
            releaseState.value = r
            prefs?.edit()?.putString(KEY_RELEASE, encode(r))?.apply()
            if (updateState() != UpdateState.NONE && updateState() != before) UpdateTelemetry.offered(r)
            any = true
        }
        when (refreshLexicon()) {
            true -> any = true
            false -> Unit
            null -> all = false
        }
        if (!step { ZonePolicyRepository.refresh() }.getOrDefault(false)) all = false
        // The fleet's agreed places near the driver's zones, after the zones themselves (audit 31-09); best effort.
        appContext?.let { step { app.sabbaq.service.zones.SharedPlacesSync.run(it) } }
        // The road alerts' city follows the driver (audit 31-10).
        appContext?.let { step { app.sabbaq.roadalerts.RoadAlerts.relisten(it) } }
        if (!step { EnginePolicyRepository.refresh() }.getOrDefault(false)) all = false
        if (!step { SocialLinks.refresh() }.getOrDefault(false)) all = false
        // The makers' setup words (audit 31-16): the app's own words stand when this fails, so it never holds a retry.
        step { OemSetupGuides.refresh() }
        step { MaintenanceNotice.refresh() }
        if (any) lastRefreshAt = now
        appContext?.let { runCatching { UpdateNotifier.maybeNotify(it, releaseState.value) } }
        if (!all && !BackgroundRetry.running(RETRY_KEY)) BackgroundRetry.retry(RETRY_KEY) { refreshIfStale(force = true) }
        return all
    }

    private const val RETRY_KEY = "fleet"

    /**
     * The shared words alone, as the push asks for them (audit 11 UPG-07: a word the fleet learnt waited for the six-hour
     * refresh). True when taken, false when the answer held no list, null when the server did not answer.
     */
    suspend fun refreshLexicon(): Boolean? {
        val o = SupabaseClient.sharedLexicon().getOrNull() ?: return null
        val l = FleetParser.lexicon(o) ?: return false
        // The words themselves (audit 03 M-06): a list republished under the same version is taken too.
        if (l != lexicon) { lexicon = l; merged = null }
        shadow = FleetParser.shadow(o)
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_LEXICON, o.toString())?.apply()
        return true
    }

    private fun decode(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull()

    private fun encode(r: AppRelease): String = buildJsonObject {
        put("latest_code", r.latestCode); put("latest_name", r.latestName); put("apk_url", r.apkUrl)
        put("apk_sha256", r.apkSha256); put("apk_size", r.apkSize); put("notes_ar", r.notesAr)
        put("notes_en", r.notesEn); put("min_code", r.minCode)
    }.toString()
}
