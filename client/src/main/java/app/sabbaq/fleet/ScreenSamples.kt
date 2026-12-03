package app.sabbaq.fleet

import android.content.Context
import android.os.SystemClock
import app.sabbaq.BuildConfig
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.ScreenSampler
import app.sabbaq.core.engine.UiNode
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Executors

/**
 * Sends the redacted structure (ScreenSampler) of offer screens Sabbaq could not use for a reason
 * other than the driver's conditions: a half-read offer, a tap that was not sent, a tap Android
 * did not confirm. At most 20 a day, one per layout a day, one attempt per reason every
 * 10 minutes; plain map/menu screens, trip screens and condition rejections are never sent.
 * A sample that could not be uploaded (offline, server busy) waits in [SampleOutbox] on disk and is sent again by
 * [BackgroundRetry]; it was counted against the day's budget once, when captured, and is never lost to a bad moment.
 */
object ScreenSamples {
    private const val PREFS = "sabbaq_fleet"
    private const val KEY_DAY = "samples_day"
    private const val KEY_COUNT = "samples_count"
    private const val KEY_SENT = "samples_sent"
    private const val DAILY_CAP = 20
    private const val REASON_GAP_MS = 10 * 60_000L

    /** Reader misses that mean "an offer was on screen but could not be read". */
    private val NOT_OFFERS = setOf("not_offer_screen", "online_screen", "trip_screen")

    @Volatile private var appContext: Context? = null
    private val lastAttempt = HashMap<String, Long>()
    /** The one thread that walks a live accessibility tree off the main thread (also ShadowTester's). */
    // A background thread, not the lowest priority (audit 11 UPG-06): at the lowest it often walked the window after the
    // offer card had gone, and the sample showed another screen.
    internal val walker = Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "sabbaq-sampler").apply { isDaemon = true }
    }

    /** A sample without a single word: the server stores none (0099), so it takes no place of the day's few (audit 11 UPG-06). */
    internal fun wordless(sample: ScreenSampler.Sample): Boolean = sample.nodes.none { it.className != "SabbaqRead" && !it.text.isNullOrBlank() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private const val OUTBOX_FILE = "screen_samples_outbox.json"
    private const val RETRY_KEY = "screen_samples"
    @Volatile private var outbox: SampleOutbox? = null

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val file = java.io.File(app.filesDir, OUTBOX_FILE)
        val box = SampleOutbox(
            read = { if (file.exists()) file.readText() else null },
            write = { text ->
                val tmp = java.io.File(app.filesDir, "$OUTBOX_FILE.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            },
        )
        outbox = box
        // Samples left from the last run go out once the process is up (off the main thread: the box can be large).
        scope.launch { if (box.size() > 0) BackgroundRetry.retry(RETRY_KEY) { drainOutbox() } }
    }

    /** Uploads one sample; a failure that retrying can fix keeps it in the outbox instead of dropping it. */
    private fun deliver(body: JsonObject) {
        scope.launch {
            if (sentFor(SupabaseClient.ingestScreenSample(body)) == SampleOutbox.Sent.DONE) return@launch
            val box = outbox ?: return@launch
            box.add(body, System.currentTimeMillis())
            BackgroundRetry.retry(RETRY_KEY) { drainOutbox() }
        }
    }

    // Signed out, nothing is sent and nothing retried (audit 03 M-06); the samples wait for the next session's start.
    private suspend fun drainOutbox(): Boolean = if (!SupabaseClient.hasSavedSession()) true else
        outbox?.drain(System.currentTimeMillis()) { body -> sentFor(SupabaseClient.ingestScreenSample(body)) } ?: true

    /** Stored, or refused for good (REJECTED): done. Offline, server trouble or no session: keep and retry. */
    internal fun sentFor(result: Result<Boolean>): SampleOutbox.Sent =
        if (result.isSuccess || SupabaseClient.featureFailureOf(result.exceptionOrNull()) == SupabaseClient.FeatureFailure.REJECTED) SampleOutbox.Sent.DONE
        else SampleOutbox.Sent.KEEP

    fun eligibleMiss(reason: String): Boolean = reason !in NOT_OFFERS

    /**
     * One rejected offer's screen a day per kind ("check_price", "check_time"), with a last node
     * "SabbaqRead" holding what the reader took (`p=6.33,m=4`): the administration compares it
     * with the screen to see whether the fare and time were read right.
     */
    fun captureRejected(provider: String, packageName: String?, kind: String, screen: UiNode?, read: String) {
        val app = appContext ?: return
        screen ?: return
        if (!RideApps.isListed(packageName)) return
        val key = "check_$kind"
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dayKey = "${key}_day"
        if (prefs.getString(dayKey, null) == today() || !budgetLeft(app)) return
        prefs.edit().putString(dayKey, today()).apply()
        runCatching {
            walker.execute {
                runCatching {
                    // The window is still the one decided on (audit 03 N-02): a screen the app moved to meanwhile (the
                    // driver's wallet or account) is never walked word for word.
                    if (!screen.refresh()) return@runCatching
                    val cap = missCap(screen)
                    val base = ScreenSampler.capture(screen, emptySet(), verbatim = true, maxNodes = cap)
                    val nodes = base.nodes.take(cap - 1) + ScreenSampler.Node("SabbaqRead", "", intArrayOf(0, 0, 0, 0), false, true, read.take(40), 0)
                    val sample = ScreenSampler.Sample(nodes, ScreenSampler.signature(nodes), base.capped || base.nodes.size > cap - 1)
                    if (wordless(sample) || !markSent(app, sample.signature)) return@runCatching
                    val body = encode(provider, targetVersion(app, packageName), key, sample)
                    deliver(body)
                }
            }
        }
    }

    private class Remembered(val at: Long, val provider: String, val packageName: String?, val reason: String, val sample: ScreenSampler.Sample)
    @Volatile private var remembered: Remembered? = null
    @Volatile private var lastRememberAt = 0L

    /**
     * Keeps, in memory only, the redacted structure of the last half-read offer (at most every
     * 2 s): if the driver then accepts it by hand, [sendManualAccept] sends exactly that screen.
     */
    fun remember(provider: String, packageName: String?, reason: String, screen: UiNode?) {
        screen ?: return
        if (!RideApps.isListed(packageName)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRememberAt < 2_000L) return
        lastRememberAt = now
        runCatching {
            walker.execute {
                runCatching {
                    val sample = learningSample(screen, reason)
                    remembered = Remembered(now, provider, packageName, reason, sample)
                }
            }
        }
    }

    /**
     * The driver accepted by hand the offer Sabbaq could not read: its remembered screen goes to
     * the learning samples as "manual_<reason>", the strongest proof that the screen was an offer.
     * Counted against the daily budget; nothing is sent when no offer was remembered in [maxAgeMs].
     */
    fun sendManualAccept(maxAgeMs: Long) {
        val app = appContext ?: return
        runCatching {
            // The same single thread as remember(), so a capture still running is finished first.
            walker.execute {
                runCatching {
                    val r = remembered ?: return@runCatching
                    remembered = null
                    if (SystemClock.elapsedRealtime() - r.at > maxAgeMs || !budgetLeft(app)) return@runCatching
                    val sample = ScreenSampler.Sample(r.sample.nodes, ScreenSampler.manualSignature(r.sample.signature))
                    if (wordless(sample) || !markSent(app, sample.signature)) return@runCatching
                    val key = ("manual_" + r.reason.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }).take(32)
                    val body = encode(r.provider, targetVersion(app, r.packageName), key, sample)
                    deliver(body)
                }
            }
        }
    }

    /** Captures [screen] off the main thread when the reason is due; never throws. */
    fun capture(provider: String, packageName: String?, reason: String, screen: UiNode?) {
        val app = appContext ?: return
        screen ?: return
        if (!RideApps.isListed(packageName)) return
        val key = reason.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(32).ifEmpty { return }
        val now = SystemClock.elapsedRealtime()
        synchronized(lastAttempt) {
            val last = lastAttempt[key]
            if (last != null && now - last < REASON_GAP_MS) return
            lastAttempt[key] = now
        }
        if (!budgetLeft(app)) return
        runCatching {
            walker.execute {
                runCatching {
                    if (!screen.refresh()) return@runCatching
                    val sample = learningSample(screen, key)
                    if (wordless(sample) || !markSent(app, sample.signature)) return@runCatching
                    val body = encode(provider, targetVersion(app, packageName), key, sample)
                    deliver(body)
                }
            }
        }
    }

    /**
     * A learning sample built from a ride-app offer notification's text lines (Jeeny posts its offer as a notification
     * when the screen is off or locked or it has no overlay window). The lines have no node tree, so the words are kept
     * verbatim as [ScreenSampler.captureLines] redacts them; sent at most once a day per layout, against the daily budget,
     * one attempt per reason every 10 minutes, exactly like [capture].
     */
    fun captureNotification(provider: String, packageName: String?, reason: String, lines: List<String>) {
        val app = appContext ?: return
        // A listed ride app's notification only, as every other capture (audit 03 M-06).
        if (!RideApps.isListed(packageName)) return
        if (lines.none { it.isNotBlank() }) return
        val key = reason.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(32).ifEmpty { return }
        val now = SystemClock.elapsedRealtime()
        synchronized(lastAttempt) {
            val last = lastAttempt[key]
            if (last != null && now - last < REASON_GAP_MS) return
            lastAttempt[key] = now
        }
        if (!budgetLeft(app)) return
        runCatching {
            walker.execute {
                runCatching {
                    val sample = ScreenSampler.captureLines(lines, emptySet(), verbatim = true)
                    if (wordless(sample) || !markSent(app, sample.signature)) return@runCatching
                    val body = encode(provider, targetVersion(app, packageName), key, sample)
                    deliver(body)
                }
            }
        }
    }

    /** Screens of a running trip: the rider's name and number are on them, and they teach no offer reading. */
    private val TRIP_SCREENS = setOf("no_directions", "trip_mode_stuck")

    /**
     * An offer screen as it is, without what names a person (ScreenSampler.verbatim; owner, 2026-11-14: «لا تحجب شي يساعد
     * في تطوير التطبيق»); a trip screen keeps the redacted text it always had.
     */
    private fun learningSample(screen: UiNode, reason: String) =
        if (reason in TRIP_SCREENS) ScreenSampler.capture(screen, ScreenSampler.vocabulary(FleetRepository.lexicon().words + EnginePolicyRepository.policy().samplerWords))
        else ScreenSampler.capture(screen, emptySet(), verbatim = true, maxNodes = missCap(screen))

    /**
     * A missed offer's sample walks as many nodes as the reader itself (300/400/600 by screen height, 0114 stores up to
     * 601), so a screen profile is never tried on a tree that lacks the button the reader saw (engine review #32).
     */
    internal fun missCap(screen: UiNode): Int =
        app.sabbaq.core.engine.JeenyScreenReader.nodeCap(runCatching { screen.bounds().bottom }.getOrDefault(0))

    private fun today(): String = LocalDate.now(ZoneOffset.UTC).toString()

    private fun budgetLeft(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString(KEY_DAY, null) != today() || prefs.getInt(KEY_COUNT, 0) < DAILY_CAP
    }

    /** Counts the sample against today's budget; false when this layout was already sent today. */
    @Synchronized
    private fun markSent(context: Context, signature: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sameDay = prefs.getString(KEY_DAY, null) == today()
        val count = if (sameDay) prefs.getInt(KEY_COUNT, 0) else 0
        val sent = if (sameDay) prefs.getStringSet(KEY_SENT, emptySet()).orEmpty() else emptySet()
        if (count >= DAILY_CAP || signature in sent) return false
        prefs.edit().putString(KEY_DAY, today()).putInt(KEY_COUNT, count + 1).putStringSet(KEY_SENT, sent + signature).apply()
        return true
    }

    private fun targetVersion(context: Context, packageName: String?): String? = packageName?.let { pkg ->
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, 0).versionName
        }.getOrNull()?.filter { it.isLetterOrDigit() && it.code < 128 || it in "._-" }?.take(32)?.ifEmpty { null }
    }

    internal fun encode(provider: String, targetVersion: String?, reason: String, sample: ScreenSampler.Sample): JsonObject = buildJsonObject {
        put("provider", provider.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(32).ifEmpty { "unknown" })
        targetVersion?.let { put("target_app_version", it) }
        put("app_version", BuildConfig.VERSION_NAME.filter { it.isLetterOrDigit() && it.code < 128 || it in "._-" }.take(32))
        put("reason", reason)
        put("signature", sample.signature)
        if (sample.capped) put("capped", true)
        // The screen the sample came from (Gemini 279 #135): its size in pixels and the phone's language, so a replay
        // reads it at the real height and an Arabic or English layout is told apart. No other device data.
        runCatching {
            val m = android.content.res.Resources.getSystem().displayMetrics
            putJsonObject("meta") {
                put("sw", m.widthPixels)
                put("sh", m.heightPixels)
                put("loc", java.util.Locale.getDefault().language.filter { it in 'a'..'z' }.take(8))
            }
        }
        putJsonArray("nodes") {
            for (n in sample.nodes) addJsonObject {
                put("c", n.className)
                put("v", n.viewId)
                putJsonArray("b") { n.bounds.forEach { add(it) } }
                put("k", n.clickable)
                put("e", n.enabled)
                n.text?.let { put("t", it) }
                n.description?.let { put("cd", it) }
                put("d", n.depth)
                // The parent's index, so a replay builds the tree the phone walked (audit A1-22).
                put("p", n.parent)
            }
        }
    }
}
