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
 * (V8, an isolated process, allowed by Google Play). In "live" it IS the reader: every ride-app screen is read by it, on
 * every phone, slow or fast, however differently from the built-in engine it reads (that difference is the fix). The
 * built-in reader only reads a screen the remote engine gave no answer for at all (a crash or an overrun of
 * [READ_TIMEOUT_MS]), because any reading is better than none; such reads are counted (rc_read_fail) and the sandbox is
 * restarted. Nothing on the phone ever retires a live package for the built-in engine: only the server replaces it.
 * In "shadow" the built-in engine decides and the package is compared with it (rc_agree / rc_differ).
 */
object RemoteEngine {
    private const val PREFS = "sabbaq_remote_engine"
    private const val KEY_FLOOR = "floor_v1"
    /** A read with no answer after this is read by the built-in reader on the same screen (V8 without JIT reads in ~7 ms). */
    const val READ_TIMEOUT_MS = 150L
    private const val FAILURE_WINDOW_MS = 10 * 60_000L
    /** Failed reads in [FAILURE_WINDOW_MS] after which the sandbox is restarted with the same package. */
    private const val FAILURE_LIMIT = 3
    /** A package that could not load is tried again after this, doubling up to [RELOAD_MAX_MS]. */
    private const val RELOAD_FIRST_MS = 30_000L
    private const val RELOAD_MAX_MS = 30 * 60_000L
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
    @Volatile private var reloadGapMs = RELOAD_FIRST_MS
    private val retry = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sabbaq-remote-engine-retry").apply { isDaemon = true } }
    /** The package the policy names now; a load that failed is retried while it stays the same. */
    @Volatile private var wanted: EnginePolicy.EngineCodeRef? = null
    @Volatile private var appContext: Context? = null
    private val failures = ArrayDeque<Long>()
    /** Loading and configuring happen on one thread; reads come from the engine host's read thread. */
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-remote-engine").apply { isDaemon = true } }
    private val json = Json

    /** Whether reads go to the remote engine now: a loaded live package always reads, whatever the phone's speed. */
    val live: Boolean get() = state == State.READY && liveHere

    /** The engine policy in use changed (EnginePolicyRepository): load its package, or close the old one. */
    fun onPolicy(context: Context, policy: EnginePolicy, rawPolicy: String) {
        val app = context.applicationContext
        appContext = app
        policyJson = rawPolicy
        configuredKey = 0
        val ref = policy.code
        if (ref == null) { wanted = null; loader.execute { close("none") }; return }
        if (ref == loaded && state != State.FAILED) return
        wanted = ref
        reloadGapMs = RELOAD_FIRST_MS
        loader.execute { load(app, ref) }
    }

    private fun load(context: Context, ref: EnginePolicy.EngineCodeRef) {
        close("replaced")
        state = State.LOADING
        fun fail(why: String) {
            report("rc_load_fail", "v=${ref.version},why=${why.take(40)}")
            close(why)
            state = State.FAILED
            // Refusals no retry changes (another boundary, an older or unsigned package, no sandbox here) are final.
            if (why.startsWith("api_") || why in setOf("rollback", "unsupported", "webview_old", "sha256", "signature", "no_key")) return
            val gap = reloadGapMs
            reloadGapMs = minOf(gap * 2, RELOAD_MAX_MS)
            retry.schedule({ if (wanted == ref) loader.execute { if (wanted == ref && state == State.FAILED) load(context, ref) } }, gap, TimeUnit.MILLISECONDS)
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
            hookPoints = runCatching { iso.evaluateJavaScriptAsync("$ENGINE.engineHookPoints()").get(5, TimeUnit.SECONDS) }.getOrNull()
                ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
            loaded = ref
            // The runtime check: the package must read each made-up offer as an offer with its fare. It is NOT compared with
            // the built-in engine, whose reading the package exists to replace.
            val cfg = EngineConfig()
            if (!configure(cfg)) return fail("configure")
            for ((app, screen) in ReaderWarmup.screens) {
                val ride = readNow(app, null, 2400, screen, minutesSettled = true, collectAddresses = false, timeoutMs = 2000)?.ride
                if (ride?.acceptNode == null || ride.price == null) return fail("selftest_${app.name.lowercase()}")
            }
            // Warm, then measured for the report only: speed never keeps a live package from reading.
            repeat(3) { for ((app, screen) in ReaderWarmup.screens) readNow(app, null, 2400, screen, true, false, 2000) }
            val times = ArrayList<Long>()
            repeat(3) { for ((app, screen) in ReaderWarmup.screens) {
                val t0 = SystemClock.uptimeMillis()
                readNow(app, null, 2400, screen, true, false, 2000)
                times += SystemClock.uptimeMillis() - t0
            } }
            val median = times.sorted().let { it.getOrElse(it.size / 2) { -1L } }
            liveHere = ref.live
            reloadGapMs = RELOAD_FIRST_MS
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
    /** The frame's state for the package's plan (FramePlan): time since the offer appeared, waits and rereads so far. */
    data class Frame(val elapsedMs: Long, val priceHolds: Int, val rereads: Int, val waiting: Boolean)

    fun read(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean, collectAddresses: Boolean,
             cfg: EngineConfig, frame: Frame, timeoutMs: Long = READ_TIMEOUT_MS): EngineCode.Answer? {
        if (!live) return null
        if (!configure(cfg)) { failed("configure"); return null }
        return readNow(app, appVersion, screenHeight, root, minutesSettled, collectAddresses, timeoutMs.coerceIn(5L, READ_TIMEOUT_MS), frame)
    }

    /** The hook points the loaded package answers (EngineHooks.points); read once when it loads. */
    @Volatile private var hookPoints: Set<String> = emptySet()

    /** Whether the loaded package runs the whole accept cycle itself (EngineHooks.HOST). */
    val hosts: Boolean get() = live && app.sabbaq.core.engine.EngineHooks.HOST in hookPoints

    /** A hook answer may hold the main thread this long at most; no answer in time keeps the phone's decision. */
    const val HOOK_TIMEOUT_MS = 15L

    /**
     * The package's answer at one of the cycle's decision points (EngineHooks), or null to keep the phone's own: not
     * live, no answer in time, or the package keeps it. A failed call counts as a failed read.
     */
    fun hook(point: String, input: kotlinx.serialization.json.JsonObject, cfg: EngineConfig): kotlinx.serialization.json.JsonObject? {
        if (!live || point !in hookPoints) return null
        if (!configure(cfg)) return null
        val iso = isolate ?: return null
        return try {
            val answer = iso.evaluateJavaScriptAsync("$ENGINE.engineHook(${quote(point)}, ${quote(input.toString())})")
                .get(HOOK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (answer == null || answer == "null") null else json.parseToJsonElement(answer) as? kotlinx.serialization.json.JsonObject
        } catch (e: Exception) {
            failed("hook_${point}_${e.javaClass.simpleName}".take(24))
            null
        }
    }

    /** The post-tap check by the package when it reads live; null for the built-in check (not live, no answer). */
    fun verify(app: RideApp, appVersion: String?, root: UiNode, cfg: EngineConfig): app.sabbaq.core.engine.PostAcceptOutcome? {
        if (!live) return null
        if (!configure(cfg)) { failed("configure"); return null }
        val iso = isolate ?: return null
        return try {
            val (tree, _) = EngineCode.encodeTree(root, 2000)
            val answer = iso.evaluateJavaScriptAsync("$ENGINE.engineVerify(${quote(app.name.lowercase())}, ${appVersion?.let(::quote) ?: "null"}, ${quote(tree)})")
                .get(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            EngineCode.decodeVerify(answer) ?: run { failed("api"); null }
        } catch (e: Exception) {
            failed(e.javaClass.simpleName.take(24))
            null
        }
    }

    private fun readNow(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean,
                        collectAddresses: Boolean, timeoutMs: Long, frame: Frame = Frame(0L, 0, 0, false)): EngineCode.Answer? {
        val tree = try { EngineCode.encodeTree(root, 2000) } catch (e: Exception) { return null }
        return readEncoded(app, appVersion, screenHeight, tree, minutesSettled, collectAddresses, timeoutMs, frame)
    }

    private fun readEncoded(app: RideApp, appVersion: String?, screenHeight: Int, encoded: Pair<String, List<UiNode>>, minutesSettled: Boolean,
                            collectAddresses: Boolean, timeoutMs: Long, frame: Frame = Frame(0L, 0, 0, false)): EngineCode.Answer? {
        val iso = isolate ?: return null
        val (tree, nodes) = encoded
        return try {
            val call = "$ENGINE.engineRead(${quote(app.name.lowercase())}, ${appVersion?.let(::quote) ?: "null"}, $screenHeight, " +
                "${quote(tree)}, $minutesSettled, $collectAddresses, ${frame.elapsedMs}, ${frame.priceHolds}, ${frame.rereads}, ${frame.waiting})"
            val answer = iso.evaluateJavaScriptAsync(call).get(timeoutMs, TimeUnit.MILLISECONDS)
            EngineCode.decodeRide(answer, nodes).also { if (it.missReason == "api_mismatch") failed("api") }
        } catch (e: Exception) {
            failed(e.javaClass.simpleName.take(24))
            null
        }
    }

    /**
     * A read with no answer: three in ten minutes restart the sandbox with the same package (a V8 process can die or
     * stall), never the built-in engine in its place. A package that reads wrongly is replaced by the server.
     */
    private fun failed(why: String) {
        val ref = loaded ?: return
        val now = SystemClock.elapsedRealtime()
        val restart = synchronized(failures) {
            failures.addLast(now)
            while (failures.isNotEmpty() && now - failures.first() > FAILURE_WINDOW_MS) failures.removeFirst()
            (failures.size >= FAILURE_LIMIT).also { if (it) failures.clear() }
        }
        report("rc_read_fail", "v=${ref.version},why=$why")
        if (!restart) return
        report("rc_restart", "v=${ref.version}")
        val context = appContext ?: return
        loader.execute { if (wanted == ref) load(context, ref) }
    }

    private fun close(why: String) {
        liveHere = false
        runCatching { isolate?.close() }; isolate = null
        runCatching { sandbox?.close() }; sandbox = null
        if (why != "replaced") loaded = null
        configuredKey = 0
        lastCfg = null
        hookPoints = emptySet()
        state = State.OFF
    }

    private fun quote(s: String): String = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(s))

    private fun report(reason: String, detail: String) {
        runCatching { TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, reason, detail = detail.take(96)) }
    }
}
