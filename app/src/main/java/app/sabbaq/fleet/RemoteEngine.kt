package app.sabbaq.fleet

import android.content.Context
import android.os.SystemClock
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineConfigStore
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.ReaderWarmup
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.UiNode
import app.sabbaq.core.engine.remote.EngineCode
import app.sabbaq.core.engine.remote.EngineCodeSignature
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The remote engine on the phone (docs/REMOTE_ENGINE_CODE.md; owner 2026-11-17: «المحرك يصلح عن بعد في جميع الجوانب»).
 * The engine policy names a signed package ([EnginePolicy.EngineCodeRef]); this loads it into Google's JavaScript sandbox
 * (V8, an isolated process, allowed by Google Play) and reads every ride-app screen with it in place of the built-in
 * engine ("live"), or beside it to compare ("shadow").
 *
 * The built-in engine is never far: a package that is not verified, not of this app's boundary ([EngineCode.API]), that
 * reads the self-test screens differently from the built-in engine, that is slow on this phone ([LIVE_LIMIT_MS]), or
 * that fails three times in ten minutes is not used, and the last of these is blocked on this phone. Any read that fails
 * or overruns [READ_TIMEOUT_MS] falls back to the built-in reader on the same screen, so no offer waits on it.
 */
object RemoteEngine {
    private const val PREFS = "sabbaq_remote_engine"
    private const val KEY_BLOCKED = "blocked_v1"
    private const val KEY_FLOOR = "floor_v1"
    /** A read that takes longer than this is abandoned for the built-in reader on the same screen. */
    const val READ_TIMEOUT_MS = 60L
    /** The median read on this phone must stay under this for the remote engine to read live (the built-in takes ~1–3 ms). */
    const val LIVE_LIMIT_MS = 12L
    private const val FAILURE_WINDOW_MS = 10 * 60_000L
    private const val FAILURE_LIMIT = 3
    private const val ENGINE = "globalThis.sabbaq_engine.app.sabbaq.core.engine.remote"

    enum class State { OFF, LOADING, READY, FAILED }

    @Volatile var state: State = State.OFF
        private set
    /** The package in the sandbox now, and whether it reads live on this phone. */
    @Volatile var loaded: EnginePolicy.EngineCodeRef? = null
        private set
    @Volatile private var liveHere = false
    @Volatile private var sandbox: JavaScriptSandbox? = null
    @Volatile private var isolate: JavaScriptIsolate? = null
    @Volatile private var configuredKey: Int = 0
    @Volatile private var policyJson: String = ""
    @Volatile private var blocked: Set<Int> = emptySet()
    @Volatile private var appContext: Context? = null
    private val failures = ArrayDeque<Long>()
    /** Loading and configuring happen on one thread; reads come from the engine host's read thread. */
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-remote-engine").apply { isDaemon = true } }
    private val json = Json

    /** Whether reads go to the remote engine now. */
    val live: Boolean get() = state == State.READY && liveHere

    /** The engine policy in use changed (EnginePolicyRepository): load its package, or close the old one. */
    fun onPolicy(context: Context, policy: EnginePolicy, rawPolicy: String) {
        val app = context.applicationContext
        appContext = app
        if (blocked.isEmpty()) blocked = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_BLOCKED, emptySet())
            .orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
        policyJson = rawPolicy
        configuredKey = 0
        val ref = policy.code
        if (ref == null || ref.version in blocked) { loader.execute { close("none") }; return }
        if (ref == loaded && state != State.FAILED) return
        loader.execute { load(app, ref) }
    }

    private fun load(context: Context, ref: EnginePolicy.EngineCodeRef) {
        close("replaced")
        state = State.LOADING
        fun fail(why: String) {
            state = State.FAILED
            report("rc_load_fail", "v=${ref.version},why=$why")
            close(why)
            state = State.FAILED
        }
        if (ref.api != EngineCode.API) return fail("api_${ref.api}")
        EngineCodeSignature.rollback(ref.version, floor(context))?.let { return fail(it) }
        if (!JavaScriptSandbox.isSupported()) return fail("unsupported")
        val (bytes, problem) = RemoteEngineStore.fetch(context, ref)
        if (bytes == null) return fail(problem ?: "fetch")
        try {
            val box = JavaScriptSandbox.createConnectedInstanceAsync(context).get(15, TimeUnit.SECONDS)
            sandbox = box
            // The package is megabytes: the sandbox must take a script larger than one binder transaction.
            if (!box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) return fail("webview_old")
            val params = IsolateStartupParameters()
            if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) params.maxHeapSizeBytes = 96L * 1024 * 1024
            val iso = box.createIsolate(params)
            isolate = iso
            iso.evaluateJavaScriptAsync(String(bytes, Charsets.UTF_8)).get(30, TimeUnit.SECONDS)
            val api = iso.evaluateJavaScriptAsync("String($ENGINE.engineApi())").get(5, TimeUnit.SECONDS)
            if (api != EngineCode.API.toString()) return fail("api_js_$api")
            loaded = ref
            // The package must read the self-test screens exactly as the built-in engine does before it reads one offer.
            val cfg = EngineConfig()
            if (!configure(cfg)) return fail("configure")
            var slowest = 0L
            val times = ArrayList<Long>()
            for ((app, screen) in ReaderWarmup.screens) {
                val built = RideApps.read(app, screen, 2400, cfg, null, { SystemClock.uptimeMillis() }, minutesSettled = true)
                val t0 = SystemClock.uptimeMillis()
                val remote = readNow(app, null, 2400, screen, minutesSettled = true, collectAddresses = false, timeoutMs = 2000)
                    ?: return fail("selftest_read")
                val t = SystemClock.uptimeMillis() - t0
                times += t; slowest = maxOf(slowest, t)
                differs(built, remote.ride)?.let { return fail("selftest_${app.name.lowercase()}_$it") }
            }
            // Warm, then measured: the median read decides whether this phone reads live with it.
            repeat(3) { for ((app, screen) in ReaderWarmup.screens) readNow(app, null, 2400, screen, true, false, 2000) }
            times.clear()
            repeat(3) { for ((app, screen) in ReaderWarmup.screens) {
                val t0 = SystemClock.uptimeMillis()
                readNow(app, null, 2400, screen, true, false, 2000)
                times += SystemClock.uptimeMillis() - t0
            } }
            val median = times.sorted().let { it.getOrElse(it.size / 2) { Long.MAX_VALUE } }
            liveHere = ref.live && median <= LIVE_LIMIT_MS
            raiseFloor(context, ref.version)
            state = State.READY
            report(if (liveHere) "rc_live" else "rc_ready", "v=${ref.version},ms=$median,mode=${ref.mode}")
        } catch (e: Exception) {
            fail(e.javaClass.simpleName.take(24))
        }
    }

    /** The highest package version this phone has run; an older one is never loaded again (EngineCodeSignature.rollback). */
    private fun floor(context: Context): Int = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_FLOOR, 0)

    private fun raiseFloor(context: Context, version: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (version > prefs.getInt(KEY_FLOOR, 0)) prefs.edit().putInt(KEY_FLOOR, version).apply()
    }

    @Volatile private var lastCfg: EngineConfig? = null

    /** The driver's settings and the policy into the sandbox when either changed since the last read. */
    private fun configure(cfg: EngineConfig): Boolean {
        val iso = isolate ?: return false
        // The same settings object as the last read: nothing to encode (the read path keeps its config until it changes).
        if (cfg === lastCfg && configuredKey != 0) return true
        val configJson = EngineConfigStore.encode(cfg)
        val key = configJson.hashCode() * 31 + policyJson.hashCode()
        if (key == configuredKey) return true
        val result = runCatching {
            iso.evaluateJavaScriptAsync("$ENGINE.engineConfigure(${quote(configJson)}, ${quote(policyJson)})").get(2, TimeUnit.SECONDS)
        }.getOrNull()
        if (result != "ok") return false
        configuredKey = key
        lastCfg = cfg
        return true
    }

    @Volatile private var lastShadowMs = 0L
    /** Shadow comparisons are a sample: one screen in [SHADOW_GAP_MS] is enough to judge a package before it goes live. */
    private const val SHADOW_GAP_MS = 1500L

    /**
     * In shadow ("shadow" mode, or a phone too slow for live), the remote engine reads the screen the built-in engine
     * has just read, on its own thread after the decision, and reports whether they agree (rc_agree / rc_differ:<field>).
     * The server's guard promotes or rolls back the package by these, as it does screen profiles.
     */
    fun shadow(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean, built: ParsedRide?, cfg: EngineConfig) {
        if (state != State.READY || live) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastShadowMs < SHADOW_GAP_MS) return
        lastShadowMs = now
        // The tree is copied here, on the read thread, before the screen moves on.
        val tree = runCatching { EngineCode.encodeTree(root, 2000) }.getOrNull() ?: return
        loader.execute {
            if (state != State.READY || !configure(cfg)) return@execute
            val answer = readEncoded(app, appVersion, screenHeight, tree, minutesSettled, false, 500) ?: return@execute
            val field = differs(built, answer.ride)
            report(if (field == null) "rc_agree" else "rc_differ:$field", "v=${loaded?.version}")
        }
    }

    /** The first field the two readings disagree on, or null when they read the same offer. */
    internal fun differs(a: ParsedRide?, b: ParsedRide?): String? = when {
        (a?.acceptNode == null) != (b?.acceptNode == null) -> "offer"
        a == null || b == null -> null
        a.price != b.price -> "price"
        a.minutes != b.minutes -> "minutes"
        a.destination != b.destination -> "destination"
        a.isActiveRide != b.isActiveRide -> "trip"
        a.payment != b.payment -> "payment"
        else -> null
    }

    /**
     * One screen read by the remote engine, or null to read it with the built-in engine (not live, not ready, slow, or
     * failed). The tree goes as data; the answer's accept node is the caller's own live node.
     */
    fun read(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean, collectAddresses: Boolean,
             cfg: EngineConfig): EngineCode.Answer? {
        if (!live) return null
        if (!configure(cfg)) { failed("configure"); return null }
        return readNow(app, appVersion, screenHeight, root, minutesSettled, collectAddresses, READ_TIMEOUT_MS)
    }

    private fun readNow(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean,
                        collectAddresses: Boolean, timeoutMs: Long): EngineCode.Answer? {
        val tree = try { EngineCode.encodeTree(root, 2000) } catch (e: Exception) { return null }
        return readEncoded(app, appVersion, screenHeight, tree, minutesSettled, collectAddresses, timeoutMs)
    }

    private fun readEncoded(app: RideApp, appVersion: String?, screenHeight: Int, encoded: Pair<String, List<UiNode>>, minutesSettled: Boolean,
                            collectAddresses: Boolean, timeoutMs: Long): EngineCode.Answer? {
        val iso = isolate ?: return null
        val (tree, nodes) = encoded
        return try {
            val call = "$ENGINE.engineRead(${quote(app.name.lowercase())}, ${appVersion?.let(::quote) ?: "null"}, $screenHeight, " +
                "${quote(tree)}, $minutesSettled, $collectAddresses)"
            val answer = iso.evaluateJavaScriptAsync(call).get(timeoutMs, TimeUnit.MILLISECONDS)
            EngineCode.decodeRide(answer, nodes).also { if (it.missReason == "api_mismatch") failed("api") }
        } catch (e: Exception) {
            failed(e.javaClass.simpleName.take(24))
            null
        }
    }

    /** A failed read: three in ten minutes blocks this package on this phone, and the built-in engine reads on. */
    private fun failed(why: String) {
        val ref = loaded ?: return
        val now = SystemClock.elapsedRealtime()
        val drop = synchronized(failures) {
            failures.addLast(now)
            while (failures.isNotEmpty() && now - failures.first() > FAILURE_WINDOW_MS) failures.removeFirst()
            failures.size >= FAILURE_LIMIT
        }
        report("rc_read_fail", "v=${ref.version},why=$why")
        if (!drop) return
        synchronized(failures) { failures.clear() }
        blocked = blocked + ref.version
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putStringSet(KEY_BLOCKED, blocked.map { it.toString() }.toSet())?.apply()
        report("rc_blocked", "v=${ref.version}")
        loader.execute { close("blocked") }
    }

    private fun close(why: String) {
        liveHere = false
        runCatching { isolate?.close() }; isolate = null
        runCatching { sandbox?.close() }; sandbox = null
        if (why != "replaced") loaded = null
        configuredKey = 0
        lastCfg = null
        state = State.OFF
    }

    private fun quote(s: String): String = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(s))

    private fun report(reason: String, detail: String) {
        runCatching { TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, reason, detail = detail.take(96)) }
    }
}
