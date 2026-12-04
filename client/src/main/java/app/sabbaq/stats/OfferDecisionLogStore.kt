package app.sabbaq.stats

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Minimal local-only event record. Intentionally excludes offer text, addresses, fares and IDs. */
@Serializable
data class OfferDecisionLogEntry(
    val timestampEpochMs: Long,
    val profileId: String,
    val outcome: DecisionLogOutcome,
    /** The reference engine decision reason keys (`failed_price`, `dest_excluded`, …). */
    val reasons: List<String> = emptyList(),
    /** The values read and the limit they missed («الأجرة 6.33 أقل من حدّك 10»); kept on the phone only. */
    val note: String? = null,
    /**
     * Why a sent tap was not confirmed (audit 31-11): one of [app.sabbaq.core.engine.UnconfirmedCause]'s, or
     * «card_still_visible» and «new_offer_appeared» in rows written before Gemini 279 #247; null for every other row.
     */
    val cause: String? = null,
    /** The fare and pickup minutes read, for «تجنّب رحلات مشابهة» (audit 32-06); on the phone only. */
    val price: Double? = null,
    val minutes: Int? = null,
    /** The area the destination names, never its exact address (DestinationMask; Gemini 279 #247); on the phone only. */
    val destination: String? = null,
    /** The area the pickup names, the same way (a driver asked «from where to where» for an accepted ride); phone only. */
    val pickup: String? = null,
)

@Serializable
enum class DecisionLogOutcome { REJECTED, MATCHED, SEMANTIC_CLICK_SENT, GESTURE_CLICK_SENT, ACCEPTED_CONFIRMED, CONFIRMATION_TIMEOUT }

/**
 * Seven-day, bounded, device-private history. It has no network or analytics integration. Kept in a file written whole
 * or not at all ([android.util.AtomicFile], Gemini 279 #247: it was one preferences string of up to 64 KB); a phone
 * updated from a build that kept it in preferences moves it over once.
 */
object OfferDecisionLogStore {
    private const val FILE = "decision_log.json"
    private const val PREFS = "sabbaq_decision_log"
    private const val KEY = "events_v1"
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    private const val MAX_ENTRIES = 300
    private const val CLOCK_SLACK_MS = 60_000L
    private const val MAX_CHARS = 65_536
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private var store: android.util.AtomicFile? = null
    /** The preferences of a build before the file: read once, emptied once the file holds the log. */
    private var legacy: SharedPreferences? = null
    @Volatile private var legacyPending = false
    private var entries = emptyList<OfferDecisionLogEntry>()
    private val _rows = kotlinx.coroutines.flow.MutableStateFlow(emptyList<OfferDecisionLogEntry>())
    /** Newest first; updates on every decision so the log screen stays live. */
    val rows: kotlinx.coroutines.flow.StateFlow<List<OfferDecisionLogEntry>> = _rows
    private val observedFingerprintHashes = LinkedHashSet<String>()
    private val loader = BackgroundLoad("sabbaq-decision-log-load")

    fun init(context: Context) = synchronized(lock) {
        if (store == null) {
            val app = context.applicationContext
            store = android.util.AtomicFile(java.io.File(app.filesDir, FILE))
            legacy = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            loader.start { synchronized(lock) { loadLocked() } }
        }
    }

    /** The file's text, else the preferences' of an older build (then emptied after the first write to the file). */
    private fun readLocked(): String? {
        runCatching { store?.readFully()?.toString(Charsets.UTF_8) }.getOrNull()?.let { return it }
        return legacy?.getString(KEY, null)?.also { legacyPending = true }
    }

    private fun writeLocked(text: String?) {
        val f = store ?: return
        if (text == null) f.delete()
        else {
            val out = f.startWrite()
            try { out.write(text.toByteArray(Charsets.UTF_8)); f.finishWrite(out) } catch (e: java.io.IOException) { f.failWrite(out); throw e }
        }
        if (legacyPending) { legacy?.edit()?.remove(KEY)?.apply(); legacyPending = false }
    }

    private fun loadLocked() {
        run {
            val raw = readLocked()?.takeIf { it.length <= MAX_CHARS }
            entries = runCatching {
                raw?.let { json.decodeFromString<List<OfferDecisionLogEntry>>(it) }
                    .orEmpty()
            }
                .getOrDefault(emptyList())
                // The same minute of the future pruneLocked keeps (audit M-12): the start dropped what pruning kept.
                .filter { it.timestampEpochMs <= System.currentTimeMillis() + CLOCK_SLACK_MS &&
                    System.currentTimeMillis() - it.timestampEpochMs <= MAX_AGE_MS }
                .takeLast(MAX_ENTRIES)
            persistLocked()
            publishLocked()
        }
    }

    /** Dedupe material is transient, process-local only, and never serialized. */
    fun recordDecision(fingerprint: String, profileId: String, rejectedReason: String, note: String? = null,
                       price: Double? = null, minutes: Int? = null, destination: String? = null, pickup: String? = null) = loader.locked(lock) {
        val rejectedReasons = listOf(rejectedReason).filter { it.isNotBlank() }
        // A 64-bit digest, and the oldest go one by one (audit A4-23: clearing all at 2048 logged the offer on screen
        // again, and 32-bit hashes of two offers could meet).
        val hash = app.sabbaq.core.Num.digest(fingerprint)
        if (!observedFingerprintHashes.add(hash)) return@locked
        while (observedFingerprintHashes.size > 2048) observedFingerprintHashes.remove(observedFingerprintHashes.first())
        appendLocked(OfferDecisionLogEntry(
            timestampEpochMs = System.currentTimeMillis(),
            profileId = safeProfile(profileId),
            outcome = if (rejectedReasons.isEmpty()) DecisionLogOutcome.MATCHED else DecisionLogOutcome.REJECTED,
            reasons = rejectedReasons.distinct().take(16),
            note = note?.take(160),
            price = price?.takeIf { it.isFinite() && it > 0.0 }, minutes = minutes?.takeIf { it >= 0 },
            destination = app.sabbaq.core.engine.DestinationMask.of(destination),
            pickup = app.sabbaq.core.engine.DestinationMask.of(pickup),
        ))
    }

    fun recordOutcome(profileId: String, outcome: DecisionLogOutcome, cause: String? = null) = loader.locked(lock) {
        if (outcome == DecisionLogOutcome.REJECTED || outcome == DecisionLogOutcome.MATCHED) return@locked
        val now = System.currentTimeMillis()
        val profile = safeProfile(profileId)
        // The offer this outcome belongs to: «قُبل» carries where the ride goes, its fare and minutes (a driver asked
        // where an accepted ride was going; the row said only «قُبل»).
        val offer = offerOf(entries, profile, now)
        appendLocked(OfferDecisionLogEntry(now, profile, outcome,
            cause = cause?.filter { it in 'a'..'z' || it == '_' }?.take(32),
            price = offer?.price, minutes = offer?.minutes, destination = offer?.destination, pickup = offer?.pickup))
    }

    /** The newest offer that matched on [profile] in the last two minutes: the one a tap or its outcome is about. */
    internal fun offerOf(rows: List<OfferDecisionLogEntry>, profile: String, now: Long): OfferDecisionLogEntry? =
        rows.lastOrNull { it.outcome == DecisionLogOutcome.MATCHED && it.profileId == profile && now - it.timestampEpochMs in 0..OFFER_WINDOW_MS }

    private const val OFFER_WINDOW_MS = 120_000L

    fun snapshot(): List<OfferDecisionLogEntry> = loader.locked(lock) {
        pruneLocked(System.currentTimeMillis())
        entries.sortedByDescending { it.timestampEpochMs }
    }

    fun clear(context: Context): Boolean = loader.locked(lock) {
        val app = context.applicationContext
        val target = store ?: android.util.AtomicFile(java.io.File(app.filesDir, FILE)).also { store = it }
        writer.cancel()
        val ok = runCatching {
            target.delete()
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).commit() && !target.baseFile.exists()
        }.getOrDefault(false)
        if (ok) { entries = emptyList(); observedFingerprintHashes.clear(); publishLocked() }
        ok
    }

    private fun publishLocked() {
        _rows.value = entries.sortedByDescending { it.timestampEpochMs }
    }

    private fun appendLocked(entry: OfferDecisionLogEntry) {
        if (store == null) return
        pruneLocked(entry.timestampEpochMs)
        entries = (entries + entry).takeLast(MAX_ENTRIES)
        persistLocked()
        publishLocked()
    }

    private fun pruneLocked(now: Long) {
        // A clock set back a little does not drop the newest decisions (audit A4-19): a minute of the future is kept.
        val kept = entries.filter { it.timestampEpochMs <= now + CLOCK_SLACK_MS && now - it.timestampEpochMs <= MAX_AGE_MS }
        if (kept.size != entries.size) { entries = kept; persistLocked() }
    }

    private val writer = LatestWrite("sabbaq-decision-log")

    private fun persistLocked() {
        val snapshot = entries.takeLast(MAX_ENTRIES)
        var fit = snapshot.size
        writer.submit(lock, encode = { fitting(snapshot) { n -> fit = n } }) { text ->
            runCatching { writeLocked(text) }
            // Memory keeps what was stored (audit M-12): the trimmed entries were trimmed again on every decision. Applied
            // only with no newer state since (LatestWrite), so [entries] is still the snapshot's list here.
            if (text != null && fit < entries.size) { entries = entries.takeLast(fit); publishLocked() }
        }
    }

    /**
     * The newest entries that fit the bound, or null when none does: past it the save was skipped, every later
     * decision with it, until a restart lost them all (audit A4-08). An entry that cannot be encoded throws: no write.
     */
    private fun fitting(snapshot: List<OfferDecisionLogEntry>, onKept: (Int) -> Unit): String? {
        var kept = snapshot
        while (kept.isNotEmpty()) {
            val serialized = json.encodeToString(kept)
            if (serialized.length <= MAX_CHARS) { onKept(kept.size); return serialized }
            kept = kept.drop(maxOf(1, kept.size / 10))
        }
        return null
    }

    private fun safeProfile(profileId: String) = profileId.filter { it.isLetterOrDigit() || it in "._-" }.take(48)
}
