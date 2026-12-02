package app.sabbaq.stats

import android.content.Context
import android.content.SharedPreferences
import app.sabbaq.core.OfferStatsDay
import app.sabbaq.core.OfferStatsPeriods
import app.sabbaq.core.OfferStatsTotals
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Period totals exposed to the driver's dashboard. */
data class DriverStatsSnapshot(
    val today: OfferStatsTotals,
    val week: OfferStatsTotals,
    val month: OfferStatsTotals,
    val date: String,
)

/**
 * Device-only aggregate storage. The serialized schema contains dates and counters only;
 * offer text, addresses, identifiers and fingerprints are never persisted or uploaded.
 */
object OfferStatsStore {
    private const val PREFERENCES_NAME = "sabbaq_stats"
    private const val KEY_DAILY_AGGREGATES = "daily_aggregates"
    private const val MAX_RETAINED_DAYS = 37
    private const val MAX_SERIALIZED_CHARS = 65_536
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val isoDate = DateTimeFormatter.ISO_LOCAL_DATE
    private var preferences: SharedPreferences? = null
    private var daily = emptyMap<LocalDate, OfferStatsDay>()
    private val writer = LatestWrite("sabbaq-offer-stats")
    private val loader = BackgroundLoad("sabbaq-offer-stats-load")
    private val _snapshots = MutableStateFlow(emptySnapshot(LocalDate.now()))
    val snapshots: StateFlow<DriverStatsSnapshot> = _snapshots.asStateFlow()

    fun init(context: Context) = synchronized(lock) {
        if (preferences == null) {
            preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            loader.start { synchronized(lock) { loadLocked(); publishLocked(LocalDate.now()) } }
        } else {
            publishLocked(LocalDate.now())
        }
    }

    /** Refresh at screen resume so date/period boundaries follow the device's local date. */
    fun refresh() = loader.locked(lock) {
        if (preferences == null) return@locked
        rollAndPublishLocked(LocalDate.now())
    }

    /** Remove the device-local history after account deletion or an explicit privacy request. */
    fun clear(context: Context): Boolean = loader.locked(lock) {
        val prefs = preferences ?: context.applicationContext
            .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .also { preferences = it }
        writer.cancel()
        val cleared = runCatching { prefs.edit().remove(KEY_DAILY_AGGREGATES).commit() }.getOrDefault(false)
        if (cleared) {
            daily = emptyMap()
            publishLocked(LocalDate.now())
        }
        cleared
    }

    /** One offer the service's ledger counted as new (OfferLedger: one count per offer, as the server's). */
    fun recordVisibleCounted() = loader.locked(lock) {
        val today = LocalDate.now()
        rollLocked(today)
        updateDayLocked(today) { it.recordVisible() }
    }

    /** One offer the ledger matched, the first time it did («طابقت شروطك» counts it once). */
    fun recordMatchedCounted() = loader.locked(lock) {
        val today = LocalDate.now()
        rollLocked(today)
        updateDayLocked(today) { it.recordMatched() }
    }

    /** One offer the ledger closed as turned down, never matched. */
    fun recordRejectedCounted(reason: String) = loader.locked(lock) {
        if (reason.isBlank()) return@locked
        val today = LocalDate.now()
        rollLocked(today)
        updateDayLocked(today) { it.recordRejected(listOf(reason)) }
    }

    /** Seen and accepted offers on one local day; null when nothing was recorded that day. */
    fun totalsFor(date: LocalDate): Pair<Long, Long>? = loader.locked(lock) {
        daily[date]?.let { it.visibleOffers to it.acceptedOffers }
    }

    fun recordAcceptedConfirmed() = loader.locked(lock) {
        val today = LocalDate.now()
        rollLocked(today)
        updateDayLocked(today) { it.recordAccepted() }
    }

    /** A confirmed accept with its fare, screen state and tap speed (WinLedger, audit 33-14). */
    fun recordWin(fare: Double?, locked: Boolean, tapMs: Long?) = loader.locked(lock) {
        val today = LocalDate.now()
        rollLocked(today)
        updateDayLocked(today) { it.recordWin(fare, locked, tapMs) }
    }

    /** The last [n] days' records, newest first (days with nothing are left out). */
    fun lastDays(n: Int): List<OfferStatsDay> = loader.locked(lock) {
        runCatching { daily.entries.sortedByDescending { it.key }.take(n).map { it.value } }.getOrDefault(emptyList())
    }

    /** Today's record, or null before the store is ready. */
    fun today(): OfferStatsDay? = loader.locked(lock) { runCatching { daily[LocalDate.now()] }.getOrNull() }

    private fun updateDayLocked(today: LocalDate, update: (OfferStatsDay) -> OfferStatsDay) {
        requireInitialized()
        val current = daily[today] ?: OfferStatsDay(today.format(isoDate))
        daily = daily + (today to update(current))
        persistAndPublishLocked(today)
    }

    private fun rollAndPublishLocked(today: LocalDate) {
        rollLocked(today)
        publishLocked(today)
    }

    private fun rollLocked(today: LocalDate) {
        requireInitialized()
        val keepFrom = OfferStatsPeriods.retentionStart(today)
        // A day ahead is kept (audit M-12): a clock set back or a time zone crossed over midnight dropped today's counts
        // for good; a later day than that is no day the phone lived.
        val retained = daily.filterKeys { date -> date >= keepFrom && date <= today.plusDays(1) }
        if (retained.size != daily.size) {
            daily = retained
            persistAndPublishLocked(today)
        }
    }

    private fun loadLocked() {
        val raw = preferences?.getString(KEY_DAILY_AGGREGATES, null)
            ?.takeIf { it.length <= MAX_SERIALIZED_CHARS }
        val decoded = runCatching {
            raw?.let { json.decodeFromString<List<OfferStatsDay>>(it) }
                .orEmpty()
        }
            .getOrDefault(emptyList())
        daily = decoded.mapNotNull { row ->
            runCatching {
                LocalDate.parse(row.date, isoDate) to row.copy(
                    visibleOffers = row.visibleOffers.coerceAtLeast(0),
                    rejectedOffers = row.rejectedOffers.coerceAtLeast(0),
                    acceptedOffers = row.acceptedOffers.coerceAtLeast(0),
                    rejectionsByReason = row.rejectionsByReason.filterValues { it > 0 },
                )
            }.getOrNull()
        }.toMap()
        rollLocked(LocalDate.now())
    }

    private fun persistAndPublishLocked(today: LocalDate) {
        val rows = daily.values.sortedBy { it.date }
            .takeLast(MAX_RETAINED_DAYS)
        daily = rows.mapNotNull { row ->
            runCatching { LocalDate.parse(row.date, isoDate) to row }.getOrNull()
        }.toMap()
        // Within the bound the load accepts, the oldest days giving way: a larger file was refused whole on the next
        // start, five weeks of counts with it (audit A4-08). Encoded and written off the caller's thread (audit M-04).
        writer.submit(lock, encode = {
            var stored = rows
            var fit: String? = null
            while (stored.isNotEmpty()) {
                val text = json.encodeToString(stored)
                if (text.length <= MAX_SERIALIZED_CHARS) { fit = text; break }
                stored = stored.drop(1)
            }
            fit
        }) { text ->
            // No day left to keep: the stored days go too (audit M-12: the old ones stayed under the key).
            runCatching { if (text != null) preferences?.edit()?.putString(KEY_DAILY_AGGREGATES, text)?.apply() else preferences?.edit()?.remove(KEY_DAILY_AGGREGATES)?.apply() }
        }
        publishLocked(today)
    }

    private fun publishLocked(today: LocalDate) {
        val isoToday = today.format(isoDate)
        val weekStart = OfferStatsPeriods.weekStart(today)
        val monthStart = OfferStatsPeriods.monthStart(today)
        _snapshots.value = DriverStatsSnapshot(
            today = OfferStatsTotals.from(listOfNotNull(daily[today])),
            week = OfferStatsTotals.from(daily.filterKeys { it >= weekStart && it <= today }.values),
            month = OfferStatsTotals.from(daily.filterKeys { it >= monthStart && it <= today }.values),
            date = isoToday,
        )
    }

    private fun requireInitialized() {
        check(preferences != null) { "OfferStatsStore.init must be called before use" }
    }

    private fun emptySnapshot(today: LocalDate) = DriverStatsSnapshot(
        OfferStatsTotals(), OfferStatsTotals(), OfferStatsTotals(), today.format(isoDate),
    )
}
