package app.sabbaq.fleet

import app.sabbaq.BuildConfig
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
 * policy under which the reader keeps failing (three failures in ten minutes, counted for that policy only) is
 * dropped for the built-in one and not taken again on this phone by this build for seven days (a new app version or
 * the week's end lets the server's fixed policy back in); the server rolls a bad policy back for everyone.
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
    @Volatile private var blockEntries: List<PolicyBlocklist.Entry> = emptyList()
    private val blocked: Set<Int> get() = PolicyBlocklist.active(blockEntries, BuildConfig.VERSION_CODE, System.currentTimeMillis())
    private val failures = ReaderFailures(FAILURE_WINDOW_MS, FAILURE_LIMIT)

    /** Called after the policy in use changes (the accessibility service re-applies the ride apps' packages). */
    @Volatile var onChange: (() -> Unit)? = null

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedBlocks = prefs.getStringSet(KEY_BLOCKED, emptySet()).orEmpty()
        blockEntries = PolicyBlocklist.decode(savedBlocks, BuildConfig.VERSION_CODE, System.currentTimeMillis())
        // Written back at once: an older build's plain entry gets its week from now only once, and expired ones go.
        val encoded = PolicyBlocklist.encode(blockEntries)
        if (encoded != savedBlocks) prefs.edit().putStringSet(KEY_BLOCKED, encoded).apply()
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
            // Its first errors with it (audit 11 UPG-07: only the version was said, and the cause had to be guessed).
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_refused", detail = refusedDetail(version, error))
            return true
        }
        // Checked and applied under the one lock readerFailed blocks under: a version blocked in between is never
        // applied again (audit A4-18).
        val switched = synchronized(this) {
            if (next.version in blocked) return true
            apply(next, o)
        }
        if (switched) announce(next)
        return true
    }

    /** "v=<version>,e=<first errors>" within the telemetry's characters and 96 of them. */
    internal fun refusedDetail(version: Int, error: Throwable): String {
        val errors = (error as? EnginePolicy.Invalid)?.errors.orEmpty().take(3)
            .joinToString("-") { e -> e.lowercase().map { if (it in 'a'..'z' || it in '0'..'9' || it in "_.:=") it else '_' }.joinToString("") }
        return ("v=$version" + if (errors.isNotEmpty()) ",e=$errors" else "").take(96)
    }

    /** The reader threw while reading with a published policy: three times in ten minutes drops it here. */
    fun readerFailed(error: Throwable? = null) {
        val policy = current
        if (policy.version == 0) return
        // A node Android recycled or never sealed, or the ride app's process gone, says nothing about the policy (Gemini
        // 279 #136): three of them dropped a working policy, and its remote fixes, from the phone for a week.
        if (error != null && transient(error)) return
        if (!failures.record(policy.version, SystemClock.elapsedRealtime())) return
        // The part published from afar goes first (Gemini 279 #136): with screen profiles, those alone are left out and the
        // rest of the policy (its words, waits and switches) stays; a policy that still fails after that goes whole.
        if (policy.profiles.isNotEmpty()) {
            val stripped = withoutProfiles(currentRaw)
            synchronized(this) {
                if (current.version != policy.version) return
                switchTo(policy.copy(profiles = emptyList()), stripped)
            }
            announce(current)
            TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_profiles_dropped", detail = "v=${policy.version}")
            return
        }
        val now = System.currentTimeMillis()
        // Readers fail on several threads at once: the list is read and replaced under one lock, so no block is lost
        // to another thread's write (audit A2-19), and a refresh cannot apply the version between (audit A4-18).
        synchronized(this) {
            blockEntries = PolicyBlocklist.add(blockEntries, policy.version, BuildConfig.VERSION_CODE, now)
            val stillInForce = current.version == policy.version
            appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
                ?.putStringSet(KEY_BLOCKED, PolicyBlocklist.encode(blockEntries))
                ?.apply { if (stillInForce) remove(KEY_POLICY) }?.apply()
            if (!stillInForce) return
            switchTo(EnginePolicy.DEFAULT, "")
        }
        announce(EnginePolicy.DEFAULT)
        TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_dropped_local", detail = "v=${policy.version}")
    }

    /** The served policy without its screen profiles, for the remote engine to parse as the phone reads it. */
    internal fun withoutProfiles(raw: String): String = runCatching {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
        val body = o["body"] as kotlinx.serialization.json.JsonObject
        kotlinx.serialization.json.JsonObject(o + ("body" to kotlinx.serialization.json.JsonObject(body - "profiles"))).toString()
    }.getOrDefault(raw)

    /** Android's own passing failures of a window or a node, not the reader's. */
    internal fun transient(error: Throwable): Boolean {
        var e: Throwable? = error
        var depth = 0
        while (e != null && depth++ < 4) {
            val name = e.javaClass.name
            val message = e.message.orEmpty().lowercase()
            if (name == "android.os.DeadObjectException" || name == "android.os.TransactionTooLargeException") return true
            if (e is IllegalStateException && ("recycle" in message || "sealed" in message || "not attached" in message)) return true
            e = e.cause
        }
        return false
    }

    /** True when [next] is now the policy; the callers announce it after the lock ([announce]). */
    private fun apply(next: EnginePolicy, raw: JsonObject): Boolean {
        if (next == current) return false
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_POLICY, raw.toString())?.apply()
        switchTo(next, raw.toString())
        TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, "policy_applied", detail = "v=${next.version}")
        return true
    }

    /** The switch itself, under the lock: what the readers read. */
    private fun switchTo(next: EnginePolicy, raw: String) {
        // Counters gathered so far are sent now, so few of them carry the new policy's tag.
        TelemetryRepository.flushNow()
        // Failures belong to the policy they happened under: the server's fixed version starts from none.
        failures.reset()
        current = next
        currentRaw = if (next.version == 0) "" else raw
        RideApps.usePolicy(next)
    }

    /**
     * Who follows the policy hears of it after the lock (audit 03 M-06): the remote engine and the accessibility
     * service's package list (a system call) ran inside it, and a reader thread reporting a failure waited on them.
     */
    private fun announce(next: EnginePolicy) {
        if (current !== next) return
        TelemetryRepository.packagesChanged()
        appContext?.let { RemoteEngine.onPolicy(it, next, currentRaw) }
        runCatching { onChange?.invoke() }
    }

    private fun decode(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull()
}

/** Reader failures in a sliding window, each tagged with the policy it happened under; only the current one counts. */
internal class ReaderFailures(private val windowMs: Long, private val limit: Int) {
    private val times = ArrayDeque<Pair<Int, Long>>()

    /** Records a failure under [version]; true when that policy reached the limit (the record is then emptied). */
    fun record(version: Int, nowMs: Long): Boolean = synchronized(times) {
        times.addLast(version to nowMs)
        times.removeAll { (v, at) -> v != version || nowMs - at > windowMs }
        val drop = times.size >= limit
        if (drop) times.clear()
        drop
    }

    fun reset() = synchronized(times) { times.clear() }
}

/**
 * Policies this phone refused locally. Each entry names the app build that refused it and expires after a week: a
 * block kept for ever (as before) refused the server's corrected policy on this phone after any later fix, and the
 * reader failures behind it may belong to the build, not the policy. Entries saved by older builds ("5") are read as
 * blocked for this build for a week from now.
 */
internal object PolicyBlocklist {
    // A day, not a week (Gemini 279 #136): the server's fixed version comes as a new number anyway, and a policy
    // dropped by a fault of the phone's own comes back the next day.
    const val TTL_MS = 24L * 60 * 60_000L

    data class Entry(val version: Int, val versionCode: Int, val untilMs: Long)

    fun decode(saved: Set<String>, versionCode: Int, nowMs: Long): List<Entry> = saved.mapNotNull { text ->
        val parts = text.split('@')
        when (parts.size) {
            1 -> parts[0].toIntOrNull()?.let { Entry(it, versionCode, nowMs + TTL_MS) }
            3 -> {
                val version = parts[0].toIntOrNull()
                val code = parts[1].toIntOrNull()
                val until = parts[2].toLongOrNull()
                // Never later than a full block from now (audit 03 N-05): blocked while the clock ran ahead, a policy stayed
                // blocked long past its week once the clock came back.
                if (version == null || code == null || until == null) null else Entry(version, code, minOf(until, nowMs + TTL_MS))
            }
            else -> null
        }
    }.filter { it.untilMs > nowMs }

    fun encode(entries: List<Entry>): Set<String> = entries.map { "${it.version}@${it.versionCode}@${it.untilMs}" }.toSet()

    fun add(entries: List<Entry>, version: Int, versionCode: Int, nowMs: Long): List<Entry> =
        entries.filter { it.untilMs > nowMs && it.version != version } + Entry(version, versionCode, nowMs + TTL_MS)

    fun active(entries: List<Entry>, versionCode: Int, nowMs: Long): Set<Int> =
        entries.filter { it.versionCode == versionCode && it.untilMs > nowMs }.map { it.version }.toSet()
}
