package app.sabbaq.fleet

import app.sabbaq.core.engine.RideApps
import android.content.Context
import android.os.SystemClock
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.network.SupabaseClient
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The engine policy the administration publishes (0031): fetched with the fleet data and on every
 * instant push, kept on the device so it applies offline and from the first frame after a restart.
 *
 * Safety on the phone: a reply that fails [EnginePolicy.parse] never replaces the policy in use; a
 * policy under which the reader keeps failing (three failures in ten minutes) is dropped for the
 * built-in one and never taken again on this phone; the server rolls a bad policy back for everyone.
 */
object EnginePolicyRepository {
    private const val PREFS = "sabbaq_engine_policy"
    private const val KEY_POLICY = "policy_v1"
    private const val KEY_BLOCKED = "blocked_v1"
    private const val FAILURE_WINDOW_MS = 10 * 60_000L
    private const val FAILURE_LIMIT = 3

    @Volatile private var appContext: Context? = null
    @Volatile private var current: EnginePolicy = EnginePolicy.DEFAULT
    /** The server's answer [current] was parsed from ("" for the built-in values): the remote engine parses it too. */
    @Volatile private var currentRaw: String = ""
    @Volatile private var blocked: Set<Int> = emptySet()
    private val failures = ArrayDeque<Long>()

    /** Called after the policy in use changes (the accessibility service re-applies the ride apps' packages). */
    @Volatile var onChange: (() -> Unit)? = null

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        blocked = prefs.getStringSet(KEY_BLOCKED, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
        prefs.getString(KEY_POLICY, null)?.let(::decode)?.let { o ->
            EnginePolicy.parse(o).getOrNull()?.takeIf { it.version !in blocked }?.let { current = it; currentRaw = o.toString() }
        }
        RideApps.usePolicy(current)
        // The remote engine's package loads from the phone's own files: it reads offline from the first screen.
        RemoteEngine.onPolicy(app, current, currentRaw)
    }

    /** The policy the engine reads with now. */
    fun policy(): EnginePolicy = current

    /**
     * Asks the server which policy applies to this phone (the active one, or a candidate it was
     * chosen for) and switches to it. Version 0 means none: the built-in values.
     */
    /** True when the server answered; a policy refused here is an answer too, not a reason to retry. */
    suspend fun refresh(): Boolean {
        val o = SupabaseClient.enginePolicy().getOrNull() ?: return false
        val version = (o["version"] as? JsonPrimitive)?.intOrNull ?: return true
        val next = if (version == 0) EnginePolicy.DEFAULT else EnginePolicy.parse(o).getOrElse { error ->
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_refused", detail = "v=$version")
            return true
        }
        if (next.version in blocked) return true
        apply(next, o)
        return true
    }

    /** The reader threw while reading with a published policy: three times in ten minutes drops it here. */
    fun readerFailed() {
        val policy = current
        if (policy.version == 0) return
        val now = SystemClock.elapsedRealtime()
        val drop = synchronized(failures) {
            failures.addLast(now)
            while (failures.isNotEmpty() && now - failures.first() > FAILURE_WINDOW_MS) failures.removeFirst()
            failures.size >= FAILURE_LIMIT
        }
        if (!drop) return
        synchronized(failures) { failures.clear() }
        blocked = blocked + policy.version
        TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_dropped_local", detail = "v=${policy.version}")
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putStringSet(KEY_BLOCKED, blocked.map { it.toString() }.toSet())?.remove(KEY_POLICY)?.apply()
        switchTo(EnginePolicy.DEFAULT, "")
    }

    private fun apply(next: EnginePolicy, raw: JsonObject) {
        if (next == current) return
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_POLICY, raw.toString())?.apply()
        switchTo(next, raw.toString())
        TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_applied", detail = "v=${next.version}")
    }

    private fun switchTo(next: EnginePolicy, raw: String) {
        // Counters gathered so far are sent now, so few of them carry the new policy's tag.
        TelemetryRepository.flushNow()
        current = next
        currentRaw = if (next.version == 0) "" else raw
        RideApps.usePolicy(next)
        appContext?.let { RemoteEngine.onPolicy(it, next, currentRaw) }
        runCatching { onChange?.invoke() }
    }

    private fun decode(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull()
}
