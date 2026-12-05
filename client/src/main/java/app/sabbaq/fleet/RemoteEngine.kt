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
 * restarted. Speed never retires a live package for the built-in engine, nor does a failure that a restart cures; only
 * a package whose every restart fails again within its first window, three in a row, is stopped on this phone until the
 * package or the WebView changes (rc_blocked). Otherwise only the server replaces it.
 * In "shadow" the built-in engine decides and the package is compared with it (rc_agree / rc_differ).
 */
object RemoteEngine {
    private const val PREFS = "sabbaq_remote_engine"
    private const val KEY_FLOOR = "floor_v1"
    /** The package + WebView a self-test kept failing on: not loaded again until either changes (SelfTestGuard). */
    private const val KEY_FINAL = "final_v1"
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

    /**
     * One loaded isolate (audit A2-03). Every call holds the one it started on: a closed or replaced isolate's failure is
     * never counted against the package now loaded, and the configuration is recorded with the isolate it went into.
     */
    private class Active(val iso: JavaScriptIsolate) {
        /** Configuring is one call at a time per isolate, so what it holds is what [configuredKey] says. */
        val configLock = java.util.concurrent.locks.ReentrantLock()
        // The digest of what was configured, "" before any (audit A2-20: a 32-bit hash could meet another
        // configuration's, and a hash of 0 never counted as configured).
        @Volatile var configuredKey = ""
        @Volatile var lastCfg: EngineConfig? = null
        /** The policy text [configuredKey] was made with: a newer one is configured even with the same settings. */
        @Volatile var lastPolicy: String? = null
        @Volatile var closed = false
        /** Self-testing while loading: a read failing in the self-test is the load's, not the runtime's (audit 03 H-06). */
        @Volatile var testing = true
        /** Calls on the isolate now: it runs one at a time, so a call queued behind another waits its turn. */
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        /** A configuration for the main thread is queued on the loader. */
        val configuring = java.util.concurrent.atomic.AtomicBoolean()
    }

    /** A call that timed out only because another one held the isolate: no failure of the package. */
    private class QueuedTimeout : Exception()

    /**
     * One evaluation within [timeoutMs] (audit 03 N-06): a timed-out call is cancelled, not left queued on the one-thread
     * isolate, and a timeout behind another call (the main thread's hook behind a read) is not counted toward a restart.
     */
    private fun eval(a: Active, call: String, timeoutMs: Long): String? {
        val queued = a.inFlight.getAndIncrement() > 0
        val future = a.iso.evaluateJavaScriptAsync(call)
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            throw if (queued) QueuedTimeout() else e
        } finally {
            a.inFlight.decrementAndGet()
        }
    }
    @Volatile private var active: Active? = null
    @Volatile private var policyJson: String = ""
    /** The newest policy schema the loaded package reads (its `engineSchema()`, 10 for the packages built before 11). */
    @Volatile private var packageSchema: Int = 10
    @Volatile private var reloadGapMs = RELOAD_FIRST_MS
    private val retry = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sabbaq-remote-engine-retry").apply { isDaemon = true } }
    /** The package the policy names now; a load that failed is retried while it stays the same. */
    @Volatile private var wanted: EnginePolicy.EngineCodeRef? = null
    @Volatile private var appContext: Context? = null
    private val failures = ArrayDeque<Long>()
    /** Loading and configuring happen on one thread; reads come from the engine host's read thread. */
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-remote-engine").apply { isDaemon = true } }
    private val json = Json
    private val selfTests = SelfTestGuard(limit = 3)

    /** Whether reads go to the remote engine now: a loaded live package always reads, whatever the phone's speed. */
    val live: Boolean get() = state == State.READY && liveHere

    /** The engine policy in use changed (EnginePolicyRepository): load its package, or close the old one. */
    fun onPolicy(context: Context, policy: EnginePolicy, rawPolicy: String) {
        val app = context.applicationContext
        appContext = app
        policyJson = rawPolicy
        // The fast path in configure compares the policy text too (audit 03 H-06: a configure running on the old policy
        // wrote its key back after this reset, and the new policy never reached the package).
        active?.let { it.configuredKey = ""; it.lastPolicy = null }
        val ref = policy.code
        if (ref == null) { wanted = null; loader.execute { close("none") }; return }
        // The package running now, asked again: kept. A package still loading is replaced by this one (audit 03 H-06:
        // back to v5 while v6 loaded, v6 went on and was installed).
        if (ref == loaded && state == State.READY) { wanted = ref; return }
        if (ref == wanted && state == State.LOADING) return
        wanted = ref
        reloadGapMs = RELOAD_FIRST_MS
        loader.execute { load(app, ref) }
    }

    private fun load(context: Context, ref: EnginePolicy.EngineCodeRef) {
        // A load queued for a package the policy no longer names does nothing (audit 10 UPG-04: going back to the running
        // package while another was queued closed the running one, loaded the other and withdrew it: no package at all).
        if (wanted != ref) return
        close("replaced")
        // The package itself (its version and digest), not a hash of the reference that two packages could share.
        val guardKey = SelfTestGuard.key("${ref.version}:${ref.sha256.take(16)}", webViewVersion())
        if (finalKey(context) == guardKey) { state = State.FAILED; return }
        loadingKey = guardKey
        state = State.LOADING
        fun fail(why: String) {
            report("rc_load_fail", "v=${ref.version},why=${why.take(40)}")
            close(why)
            state = State.FAILED
            // Refusals no retry changes (another boundary, an older or unsigned package, no sandbox here) are final.
            if (why.startsWith("api_") || why in setOf("rollback", "unsupported", "webview_old", "sha256", "signature", "no_key", "origin")) return
            // A self-test or configure that keeps failing on the same package and WebView is not a passing fault
            // either: three in a row stop the reloads (about 48 sandbox starts a day before) until either changes.
            if ((why == "configure" || why.startsWith("selftest_")) && selfTests.failed(guardKey)) {
                markFinal(context, guardKey)
                report("rc_load_final", "v=${ref.version},why=${why.take(40)}")
                return
            }
            val gap = reloadGapMs
            reloadGapMs = minOf(gap * 2, RELOAD_MAX_MS)
            retry.schedule({ if (wanted == ref) loader.execute { if (wanted == ref && state == State.FAILED) load(context, ref) } }, gap, TimeUnit.MILLISECONDS)
        }
        if (ref.api != EngineCode.API) return fail("api_${ref.api}")
        EngineCodeSignature.rollback(ref.version, floor(context))?.let { return fail(it) }
        if (!JavaScriptSandbox.isSupported()) return fail("unsupported")
        val (file, problem) = RemoteEngineStore.fetchFile(context, ref)
        if (file == null) return fail(problem ?: "fetch")
        try {
            val connecting = JavaScriptSandbox.createConnectedInstanceAsync(context)
            val box = try {
                connecting.get(15, TimeUnit.SECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                // A sandbox that connects after the wait was given up is closed when it does (audit 10 UPG-04: it stayed
                // bound to its process for the life of the app).
                connecting.addListener({ runCatching { connecting.get().close() } }, loader)
                throw e
            }
            sandbox = box
            // The package is megabytes: the sandbox must take a script larger than one binder transaction.
            if (!box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) return fail("webview_old")
            val params = IsolateStartupParameters()
            if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) params.maxHeapSizeBytes = 96L * 1024 * 1024
            val iso = box.createIsolate(params)
            val a = Active(iso)
            active = a
            // The system may end the sandbox's process (low memory) while no offer comes: a fresh one is loaded at once,
            // not after three failed offers (audit A2-20).
            runCatching {
                iso.addOnTerminatedCallback(loader) { info ->
                    if (a.closed || a !== active) return@addOnTerminatedCallback
                    report("rc_terminated", "v=${ref.version},s=${info.status}")
                    // Another package is wanted now: this one closes with its sandbox (audit 03 M-03: left LOADING with the
                    // sandbox open); the wanted one's load is already queued by the policy that named it.
                    if (wanted != ref) { close("terminated"); return@addOnTerminatedCallback }
                    active = null; a.closed = true; state = State.LOADING
                    load(context, ref)
                }
            }
            evaluatePackage(box, iso, file)
            val api = iso.evaluateJavaScriptAsync("String($ENGINE.engineApi())").get(5, TimeUnit.SECONDS)
            if (api != EngineCode.API.toString()) return fail("api_js_$api")
            // The newest policy schema the package reads; the packages built before schema 11 have no such call and read 10.
            packageSchema = runCatching {
                iso.evaluateJavaScriptAsync("String(typeof $ENGINE.engineSchema === 'function' ? $ENGINE.engineSchema() : 10)").get(5, TimeUnit.SECONDS)
            }.getOrNull()?.trim()?.toIntOrNull() ?: 10
            hookPoints = runCatching { iso.evaluateJavaScriptAsync("$ENGINE.engineHookPoints()").get(5, TimeUnit.SECONDS) }.getOrNull()
                ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
            // What the package speaks (audit 10 UPG-10); a package built before the handshake answers nothing and is
            // taken as protocol 1, which the phone serves as before (no answer order, the wall clock).
            val shake = runCatching {
                iso.evaluateJavaScriptAsync("typeof $ENGINE.engineHandshake === 'function' ? $ENGINE.engineHandshake(${quote(HANDSHAKE)}) : ''")
                    .get(5, TimeUnit.SECONDS)
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { runCatching { json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }.getOrNull() }
            hostProtocol = (shake?.get("host") as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
            loaded = ref
            // The runtime check: the package must read each made-up offer as an offer with its fare. It is NOT compared with
            // the built-in engine, whose reading the package exists to replace.
            val cfg = EngineConfig()
            if (!configure(a, cfg, wait = true)) return fail("configure")
            for ((app, screen) in ReaderWarmup.screens) {
                val ride = readNow(a, app, null, 2400, screen, minutesSettled = true, collectAddresses = false, timeoutMs = 2000)?.ride
                if (ride?.acceptNode == null || ride.price == null) return fail("selftest_${app.name.lowercase()}")
            }
            // Warm, then measured: a live package slower than MAX_MEDIAN_MS on the made-up screens reads in shadow
            // instead (Gemini 279 #139), so a slow package never holds the phone's taps; the built-in reader decides.
            repeat(3) { for ((app, screen) in ReaderWarmup.screens) readNow(a, app, null, 2400, screen, true, false, 2000) }
            val times = ArrayList<Long>()
            repeat(3) { for ((app, screen) in ReaderWarmup.screens) {
                val t0 = SystemClock.uptimeMillis()
                readNow(a, app, null, 2400, screen, true, false, 2000)
                times += SystemClock.uptimeMillis() - t0
            } }
            val median = times.sorted().let { it.getOrElse(it.size / 2) { -1L } }
            // Withdrawn while it loaded: never installed, and the floor is not raised for it (audit 03 H-06), so the
            // package the policy went back to can still load.
            if (wanted != ref) { close("withdrawn"); return }
            a.testing = false
            val tooSlow = ref.live && median > MAX_MEDIAN_MS
            if (tooSlow) report("rc_too_slow", "v=${ref.version},ms=$median")
            liveHere = ref.live && !tooSlow
            reloadGapMs = RELOAD_FIRST_MS
            selfTests.reset()
            loadedAtMs = SystemClock.elapsedRealtime()
            // Only a live package raises the floor (audit 10 UPG-04): a shadow trial that was withdrawn shut the live
            // package before it out of the phone for good, since every package below the floor is refused.
            if (ref.live) raiseFloor(context, ref.version)
            // The package that ran before stays on the phone, so going back to it needs no download (audit 10 UPG-09).
            RemoteEngineStore.keepOnly(context, ref, lastGood?.takeIf { it != ref })
            lastGood = ref
            state = State.READY
            report(if (liveHere) "rc_live" else "rc_ready", "v=${ref.version},ms=$median,mode=${ref.mode},hp=$hostProtocol")
        } catch (e: Exception) {
            fail(e.javaClass.simpleName.take(24))
        }
    }

    /**
     * The package into the isolate: from its file where the WebView can (no copy of its megabytes on the app's heap,
     * audit 10 UPG-08), else as text.
     */
    private fun evaluatePackage(box: JavaScriptSandbox, iso: JavaScriptIsolate, file: java.io.File) {
        if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_FROM_FD)) {
            android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                iso.evaluateJavaScriptAsync(fd).get(30, TimeUnit.SECONDS)
            }
        } else iso.evaluateJavaScriptAsync(file.readText(Charsets.UTF_8)).get(30, TimeUnit.SECONDS)
    }

    /** The package and WebView now loading or loaded; when its last load completed; the package that last loaded well. */
    @Volatile private var loadingKey: String? = null
    @Volatile private var loadedAtMs = 0L
    @Volatile private var lastGood: EnginePolicy.EngineCodeRef? = null
    /**
     * Loads of one package on one WebView that each failed at run time within [FAILURE_WINDOW_MS] of loading: three in a
     * row stop the restarts (rc_blocked) until the package or the WebView changes, as a failing self-test does (audit 10
     * UPG-04: a package that fails on real screens was restarted without end, each failed read holding an offer up to
     * [READ_TIMEOUT_MS] before the built-in reader read it). A package that ran a whole window well starts the count again.
     */
    private val restarts = SelfTestGuard(limit = 3)

    private fun finalKey(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FINAL, null)

    private fun markFinal(context: Context, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FINAL, key).apply()
    }

    /** The installed WebView's version: the sandbox runs on it, so a WebView update may fix a failing self-test. */
    private fun webViewVersion(): Long = runCatching {
        android.webkit.WebView.getCurrentWebViewPackage()?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) }
    }.getOrNull() ?: 0L

    /** The highest package version this phone has run; an older one is never loaded again (EngineCodeSignature.rollback). */
    private fun floor(context: Context): Int = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_FLOOR, 0)

    private fun raiseFloor(context: Context, version: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (version > prefs.getInt(KEY_FLOOR, 0)) prefs.edit().putInt(KEY_FLOOR, version).apply()
    }

    /**
     * The driver's settings and the policy into isolate [a] when either changed since it was last configured. Only with
     * [wait] (the loader and read threads) is a configuration sent and waited for, under the isolate's lock; the main
     * thread never waits: a configuration it lacks is sent from the loader, and the phone's own decision stands meanwhile.
     */
    private fun configure(a: Active, cfg: EngineConfig, wait: Boolean): Boolean {
        // The same settings object as the last read: nothing to encode (the read path keeps its config until it changes).
        val policy = policyJson
        if (cfg === a.lastCfg && policy === a.lastPolicy && a.configuredKey.isNotEmpty()) return true
        val configJson = EngineConfigStore.encode(cfg)
        // A policy newer than the package loses only its phone-only keys (EnginePolicy.forPackage), not the package.
        val forPackage = EnginePolicy.forPackage(policy, packageSchema)
        val key = app.sabbaq.core.Num.digest(configJson + "\u0000" + forPackage)
        if (key == a.configuredKey) return true
        // One configuration queued at a time, and one that fails counts as a failed read (audit 10 UPG-03: the main thread's
        // host inputs, sent again while the package is not configured, queued a configuration each and never stopped).
        if (!wait) {
            if (a.configuring.compareAndSet(false, true)) loader.execute {
                try { if (!a.closed && !configure(a, cfg, wait = true)) failed("configure", a) } finally { a.configuring.set(false) }
            }
            return false
        }
        if (!a.configLock.tryLock(2, TimeUnit.SECONDS)) return false
        try {
            if (a.closed) return false
            if (key == a.configuredKey) return true
            val result = runCatching {
                a.iso.evaluateJavaScriptAsync("$ENGINE.engineConfigure(${quote(configJson)}, ${quote(forPackage)})").get(2, TimeUnit.SECONDS)
            }.getOrNull()
            if (result != "ok") return false
            a.configuredKey = key
            a.lastCfg = cfg
            a.lastPolicy = policy
            return true
        } finally {
            a.configLock.unlock()
        }
    }

    @Volatile private var lastShadowMs = 0L
    /**
     * Shadow comparisons are a sample (Gemini 279 #126): offers, which the package is judged on, one in [SHADOW_GAP_OFFER_MS];
     * the other screens (the map, the home screen), most of the frames, one in [SHADOW_GAP_OTHER_MS].
     */
    private const val SHADOW_GAP_OFFER_MS = 500L
    private const val SHADOW_GAP_OTHER_MS = 10_000L

    /**
     * In shadow ("shadow" mode, or a phone too slow for live), the remote engine reads the screen the built-in engine
     * has just read, on its own thread after the decision, and reports whether they agree (rc_agree / rc_differ:<field>).
     * The administration moves a package to live by its policy's mode after reading these (no server job promotes it).
     */
    fun shadow(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean, built: ParsedRide?, cfg: EngineConfig) {
        if (state != State.READY || live) return
        val a = active ?: return
        val now = SystemClock.elapsedRealtime()
        // Offers and other screens are sampled apart (audit 10 UPG-12): the screens with no offer (the map, the home
        // screen) are most of the frames, and took the one sample from the offers the package is judged on.
        val offer = built?.acceptNode != null
        if (now - (if (offer) lastShadowOfferMs else lastShadowMs) < (if (offer) SHADOW_GAP_OFFER_MS else SHADOW_GAP_OTHER_MS)) return
        if (offer) lastShadowOfferMs = now else lastShadowMs = now
        // The tree is copied here, on the read thread, before the screen moves on.
        val tree = runCatching { EngineCode.encodeTree(root, 2000) }.getOrNull() ?: return
        // On its own thread, one waiting at most (audit 10 UPG-08): a 500 ms comparison on the loader held a new policy's
        // configuration and a package's load behind it.
        shadowRunner.execute {
            if (state != State.READY || a.closed || !configure(a, cfg, wait = true)) return@execute
            val started = SystemClock.elapsedRealtime()
            val answer = readEncoded(a, app, appVersion, screenHeight, tree, minutesSettled, false, 500) ?: return@execute
            val readMs = SystemClock.elapsedRealtime() - started
            // The same reading may still be decided another way (Gemini 279 #126): the decision on the driver's own
            // conditions is compared too, the field a package is promoted on.
            val field = differs(built, answer.ride) ?: decisionDiffers(built, answer.ride, cfg)
            report(if (field == null) "rc_agree" else "rc_differ:$field", "v=${loaded?.version},ms=$readMs")
        }
    }

    @Volatile private var lastShadowOfferMs = 0L
    private val shadowRunner = java.util.concurrent.ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(1),
        { r -> Thread(r, "sabbaq-remote-engine-shadow").apply { isDaemon = true } }, java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())

    /** The first field the two readings disagree on, or null when they read the same offer. */
    internal fun differs(a: ParsedRide?, b: ParsedRide?): String? = when {
        (a?.acceptNode == null) != (b?.acceptNode == null) -> "offer"
        a == null || b == null -> null
        // Both read an offer, but not the same control to tap (audit 10 UPG-12: a package that taps the whole card
        // instead of its button agreed, as Jeeny 24.1.0's floating card would have been tapped).
        a.acceptNode != null && b.acceptNode != null && !sameTarget(a.acceptNode!!, b.acceptNode!!) -> "accept_target"
        a.price != b.price -> "price"
        a.minutes != b.minutes -> "minutes"
        a.destination != b.destination -> "destination"
        a.isActiveRide != b.isActiveRide -> "trip"
        a.payment != b.payment || a.paymentSeen != b.paymentSeen -> "payment"
        a.rating != b.rating || a.waitAndSave != b.waitAndSave -> "meta"
        else -> null
    }

    /** "decision" when the driver's conditions accept one reading of an offer and not the other; null otherwise. */
    internal fun decisionDiffers(a: ParsedRide?, b: ParsedRide?, cfg: EngineConfig): String? {
        if (a?.acceptNode == null || b?.acceptNode == null) return null
        val one = runCatching { app.sabbaq.core.engine.DecisionEngine.decide(a, cfg).accept }.getOrNull() ?: return null
        val two = runCatching { app.sabbaq.core.engine.DecisionEngine.decide(b, cfg).accept }.getOrNull() ?: return null
        return if (one != two) "decision" else null
    }

    /** The two readings name the same control: the same place on the screen (the nodes are each side's own copies). */
    private fun sameTarget(a: UiNode, b: UiNode): Boolean =
        runCatching { a.bounds() == b.bounds() }.getOrDefault(false)

    /**
     * One screen read by the remote engine, or null to read it with the built-in engine (not live, not ready, slow, or
     * failed). The tree goes as data; the answer's accept node is the caller's own live node.
     */
    /** The frame's state for the package's plan (FramePlan): time since the offer appeared, waits and rereads so far. */
    data class Frame(val elapsedMs: Long, val priceHolds: Int, val rereads: Int, val waiting: Boolean)

    fun read(app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean, collectAddresses: Boolean,
             cfg: EngineConfig, frame: Frame, timeoutMs: Long = READ_TIMEOUT_MS): EngineCode.Answer? {
        if (!live) return null
        val a = active ?: return null
        if (!configure(a, cfg, wait = !onMainThread())) { if (!onMainThread()) failed("configure", a); return null }
        return readNow(a, app, appVersion, screenHeight, root, minutesSettled, collectAddresses, timeoutMs.coerceIn(5L, READ_TIMEOUT_MS), frame)
    }

    /** The host protocol the loaded package speaks (its handshake; 1 for a package without one). */
    @Volatile var hostProtocol: Int = 1
        private set

    /** What this phone speaks, sent with the handshake (EngineCode.FEATURES is the package's side). */
    private val HANDSHAKE: String get() = kotlinx.serialization.json.buildJsonObject {
        put("api", JsonPrimitive(EngineCode.API)); put("schema", JsonPrimitive(EnginePolicy.SCHEMA)); put("host", JsonPrimitive(EngineCode.HOST_PROTOCOL))
        put("features", kotlinx.serialization.json.JsonArray(EngineCode.FEATURES.map { JsonPrimitive(it) }))
    }.toString()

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
    fun hook(point: String, input: kotlinx.serialization.json.JsonObject, cfg: EngineConfig, timeoutMs: Long = HOOK_TIMEOUT_MS,
             onMain: Boolean = onMainThread()): kotlinx.serialization.json.JsonObject? {
        if (!live || point !in hookPoints) return null
        val a = active ?: return null
        if (!configure(a, cfg, wait = !onMain)) return null
        // The main thread never queues behind another call on the isolate (audit 10 UPG-08: the hooks of one frame each
        // waited their whole timeout behind a read, up to 60 ms held); the phone's own decision stands for this one.
        if (onMain && a.inFlight.get() > 0) return null
        // One budget for every hook of a frame on the main thread (Gemini 279 #124): four hooks in a row each waited up
        // to their own timeout; together they now wait no longer than one, and past it the phone's own decision stands.
        val now = android.os.SystemClock.uptimeMillis()
        val budget = if (!onMain) timeoutMs else synchronized(frameLock) {
            if (now - frameStartMs > FRAME_WINDOW_MS) { frameStartMs = now; frameSpentMs = 0L }
            minOf(timeoutMs, FRAME_HOOK_BUDGET_MS - frameSpentMs)
        }
        if (budget <= 0L) return null
        return try {
            val answer = eval(a, "$ENGINE.engineHook(${quote(point)}, ${quote(input.toString())})", budget.coerceIn(1L, READ_TIMEOUT_MS))
            if (answer == null || answer == "null") null else json.parseToJsonElement(answer) as? kotlinx.serialization.json.JsonObject
        } catch (e: Exception) {
            if (e !is QueuedTimeout) failed("hook_${point}_${e.javaClass.simpleName}".take(24), a)
            null
        } finally {
            if (onMain) synchronized(frameLock) { frameSpentMs += android.os.SystemClock.uptimeMillis() - now }
        }
    }

    /** All of one frame's hooks on the main thread together: one hook's timeout. */
    const val FRAME_HOOK_BUDGET_MS = HOOK_TIMEOUT_MS
    /** Hooks this close together belong to one frame. */
    const val FRAME_WINDOW_MS = 100L
    private val frameLock = Any()
    private var frameStartMs = 0L
    private var frameSpentMs = 0L

    /** What one call to the package's accept cycle gave (EngineHooks.HOST). */
    sealed class HostCall {
        class Answer(val json: kotlinx.serialization.json.JsonObject) : HostCall()
        /** Not sent: the isolate is busy with another call, or not yet configured for these settings. Send it again. */
        object Busy : HostCall()
        /** Sent and no answer (a failure or a timeout, counted as a failed read): the package may have taken it. */
        object Lost : HostCall()
    }

    /**
     * One input to the package's accept cycle. Unlike [hook], an input that could not be sent is told apart ([HostCall.Busy])
     * from one that was sent and lost (audit 10 UPG-03): the phone sends the first again in order, never runs its own
     * cycle on it, and never sends the second again, which the package may have acted on.
     */
    fun host(input: kotlinx.serialization.json.JsonObject, cfg: EngineConfig, timeoutMs: Long = HOOK_TIMEOUT_MS,
             onMain: Boolean = onMainThread()): HostCall {
        if (!hosts) return HostCall.Lost
        val a = active ?: return HostCall.Lost
        if (!configure(a, cfg, wait = !onMain)) { if (!onMain) failed("configure", a); return if (onMain) HostCall.Busy else HostCall.Lost }
        if (onMain && a.inFlight.get() > 0) return HostCall.Busy
        return try {
            val answer = eval(a, "$ENGINE.engineHook(${quote(app.sabbaq.core.engine.EngineHooks.HOST)}, ${quote(input.toString())})",
                timeoutMs.coerceIn(1L, READ_TIMEOUT_MS))
            (if (answer == null || answer == "null") null else json.parseToJsonElement(answer) as? kotlinx.serialization.json.JsonObject)
                ?.let { HostCall.Answer(it) } ?: HostCall.Lost
        } catch (e: QueuedTimeout) {
            HostCall.Lost
        } catch (e: Exception) {
            failed("hook_host_${e.javaClass.simpleName}".take(24), a)
            HostCall.Lost
        }
    }

    /** The post-tap check by the package when it reads live; null for the built-in check (not live, no answer). */
    fun verify(app: RideApp, appVersion: String?, root: UiNode, cfg: EngineConfig): app.sabbaq.core.engine.PostAcceptOutcome? {
        if (!live) return null
        val a = active ?: return null
        if (!configure(a, cfg, wait = !onMainThread())) { if (!onMainThread()) failed("configure", a); return null }
        return try {
            val (tree, _) = EngineCode.encodeTree(root, 2000)
            val answer = eval(a, "$ENGINE.engineVerify(${quote(app.name.lowercase())}, ${appVersion?.let(::quote) ?: "null"}, ${quote(tree)})", READ_TIMEOUT_MS)
            answer?.let(EngineCode::decodeVerify) ?: run { failed("api", a); null }
        } catch (e: Exception) {
            if (e !is QueuedTimeout) failed(e.javaClass.simpleName.take(24), a)
            null
        }
    }

    private fun readNow(a: Active, app: RideApp, appVersion: String?, screenHeight: Int, root: UiNode, minutesSettled: Boolean,
                        collectAddresses: Boolean, timeoutMs: Long, frame: Frame = Frame(0L, 0, 0, false)): EngineCode.Answer? {
        val tree = try { EngineCode.encodeTree(root, 2000) } catch (e: Exception) { return null }
        return readEncoded(a, app, appVersion, screenHeight, tree, minutesSettled, collectAddresses, timeoutMs, frame)
    }

    private fun readEncoded(a: Active, app: RideApp, appVersion: String?, screenHeight: Int, encoded: Pair<String, List<UiNode>>, minutesSettled: Boolean,
                            collectAddresses: Boolean, timeoutMs: Long, frame: Frame = Frame(0L, 0, 0, false)): EngineCode.Answer? {
        val (tree, nodes) = encoded
        return try {
            val call = "$ENGINE.engineRead(${quote(app.name.lowercase())}, ${appVersion?.let(::quote) ?: "null"}, $screenHeight, " +
                "${quote(tree)}, $minutesSettled, $collectAddresses, ${frame.elapsedMs}, ${frame.priceHolds}, ${frame.rereads}, ${frame.waiting})"
            val answer = eval(a, call, timeoutMs) ?: run { failed("api", a); return null }
            EngineCode.decodeRide(answer, nodes).also { if (it.missReason == "api_mismatch") failed("api", a) }
        } catch (e: Exception) {
            if (e !is QueuedTimeout) failed(e.javaClass.simpleName.take(24), a)
            null
        }
    }

    /**
     * A read with no answer: three in ten minutes restart the sandbox with the same package (a V8 process can die or
     * stall), never the built-in engine in its place. A package that reads wrongly is replaced by the server.
     */
    private fun failed(why: String, a: Active) {
        // A call cut by its own isolate being closed or replaced is no failure of the package loaded now (audit A2-03),
        // nor is a read of the self-test, which fails the load on its own (audit 03 H-06).
        if (a.closed || a !== active || a.testing) return
        val ref = loaded ?: return
        val now = SystemClock.elapsedRealtime()
        val restart = synchronized(failures) {
            failures.addLast(now)
            while (failures.isNotEmpty() && now - failures.first() > FAILURE_WINDOW_MS) failures.removeFirst()
            (failures.size >= FAILURE_LIMIT).also { if (it) failures.clear() }
        }
        report("rc_read_fail", "v=${ref.version},why=$why")
        if (!restart) return
        val context = appContext ?: return
        val key = loadingKey
        if (now - loadedAtMs > FAILURE_WINDOW_MS) restarts.reset()
        if (key != null && restarts.failed(key)) {
            markFinal(context, key)
            report("rc_blocked", "v=${ref.version},why=${why.take(40)}")
            if (active === a) {
                active = null; a.closed = true; state = State.FAILED
                // Its sandbox closes on the loader, unless a package the policy named meanwhile already replaced it.
                loader.execute { if (active == null) { close("blocked"); state = State.FAILED } }
            }
            return
        }
        report("rc_restart", "v=${ref.version}")
        // No call reaches the stalled isolate while it restarts: the built-in reader reads meanwhile (audit A2-03).
        if (active === a) { active = null; a.closed = true; state = State.LOADING }
        loader.execute { if (wanted == ref) load(context, ref) }
    }

    private fun close(why: String) {
        liveHere = false
        val a = active
        active = null
        a?.closed = true
        runCatching { a?.iso?.close() }
        runCatching { sandbox?.close() }; sandbox = null
        if (why != "replaced") loaded = null
        hookPoints = emptySet()
        state = State.OFF
    }

    /**
     * Consecutive configure/self-test failures of one package on one WebView. A self-test can fail for a moment (the
     * 2 s read on a loaded phone), so one failure is retried; [limit] in a row are not a moment.
     */
    internal class SelfTestGuard(private val limit: Int) {
        private var key: String? = null
        private var count = 0

        @Synchronized fun failed(key: String): Boolean {
            if (key != this.key) { this.key = key; count = 0 }
            count += 1
            return count >= limit
        }

        @Synchronized fun reset() { key = null; count = 0 }

        companion object {
            fun key(ref: String, webView: Long): String = "$ref@$webView"
        }
    }

    /** The main thread never waits on the sandbox for a configuration (audit A3-04). */
    private fun onMainThread(): Boolean = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()

    private fun quote(s: String): String = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(s))

    /** The slowest median read a live package may have on the made-up screens before it reads in shadow only. */
    const val MAX_MEDIAN_MS = 25L

    private fun report(reason: String, detail: String) {
        runCatching { TelemetryRepository.trace(TelemetryStage.UPDATE_STATE, reason, detail = detail.take(96)) }
    }
}
