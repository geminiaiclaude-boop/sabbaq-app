package app.sabbaq.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.sabbaq.admin.AdminAppStats
import app.sabbaq.admin.AdminCode
import app.sabbaq.admin.AdminCodeStats
import app.sabbaq.admin.AdminPageOf
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AdminZones
import app.sabbaq.admin.EnginePolicyRow
import app.sabbaq.admin.EngineStats
import app.sabbaq.admin.StatsBuild
import app.sabbaq.admin.StatsTabs
import app.sabbaq.ui.EditableZone
import app.sabbaq.ui.ZoneJson
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/*
 * The state of the heavier admin screens, out of their @Composable functions (Gemini 279 #207, #211): what the server
 * answered, what is loading, and the rules of each load (one at a time, the newest asked winning, a failure kept apart
 * from the answer). Plain classes on Compose's snapshot state, so a screen reads them as its own variables
 * (`var x by holder::x`) and a JVM test drives them without a screen. The screens keep only their own drawing state
 * (dialogs, drafts being typed).
 */

/** «تشخيص الشكاوى»: the view shown, and the newest read asked owning it. */
internal class AdminTelemetryState {
    var view by mutableStateOf<TelemetryView?>(null)
    var busy by mutableStateOf(false)
    var failed by mutableStateOf(false)
    private val asked = AtomicInteger()

    /**
     * Runs [read] and shows its answer as [asView] unless a newer read was asked meanwhile; answers the result for the
     * screen to say, or null when a newer read owns the screen.
     */
    suspend fun <T> show(read: suspend () -> Result<T>, asView: (T) -> TelemetryView): Result<T>? {
        val mine = asked.incrementAndGet()
        busy = true
        val result = read()
        if (mine != asked.get()) return null
        result.fold({ view = asView(it); failed = false }, { view = null; failed = true })
        busy = false
        return result
    }
}

/** «الإحصائيات»: the period's builds, the tab's numbers, and each card's own read. */
internal class AdminStatsState(
    private val readBuilds: suspend (days: Int) -> Result<List<StatsBuild>>,
    private val readStats: suspend (days: Int, version: String?) -> Result<AdminAppStats>,
) {
    var builds by mutableStateOf<List<StatsBuild>>(emptyList())
    var stats by mutableStateOf<AdminAppStats?>(null)
    var failure by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    // Each card's read is kept as its Result: a failure draws the card with the failure and a retry, never removes it
    // (review admin #28).
    var autoheal by mutableStateOf<Result<Pair<Boolean, List<app.sabbaq.admin.AutohealStep>>>?>(null)
    var rideApps by mutableStateOf<Result<app.sabbaq.admin.AdminRideAppStats>?>(null)
    var server by mutableStateOf<Result<app.sabbaq.admin.AdminServerHealth>?>(null)
    var timing by mutableStateOf<Result<app.sabbaq.admin.AdminTimingReport>?>(null)
    var places by mutableStateOf<Result<app.sabbaq.admin.PlaceLookupReportData>?>(null)
    var notif by mutableStateOf<Result<List<app.sabbaq.admin.NotifOutcome>>?>(null)
    var tuneHistory by mutableStateOf<List<AdminRepository.AutotuneStep>>(emptyList())
    var funnel by mutableStateOf<Result<app.sabbaq.admin.JourneyReport>?>(null)

    /**
     * The numbers for [tab] over [days], and the tab to show next: the builds first, cheaply, when no tab is known yet
     * (audit 21 MED-01); an answer for a tab no longer asked is never shown under another one. [failText] words a failure.
     */
    suspend fun load(days: Int, tab: String, failText: (Throwable) -> String): String {
        val asked = StatsTabs.asked(tab)
        busy = true
        if (tab.isEmpty()) readBuilds(days).getOrNull()?.let { b ->
            builds = b
            val next = StatsTabs.next(tab, b)
            if (StatsTabs.asked(next) != asked) { busy = false; return next }
        }
        var next = tab
        readStats(days, asked).fold(
            onSuccess = { st ->
                builds = st.builds
                next = StatsTabs.next(tab, st.builds)
                if (StatsTabs.asked(next) == asked) { stats = st; failure = null } else stats = null
            },
            onFailure = { failure = failText(it) },
        )
        busy = false
        return next
    }
}

/** «المحرك عن بعد»: the policies, their numbers, and one action on them at a time. */
internal class AdminEngineState(
    private val readPolicies: suspend () -> Result<List<EnginePolicyRow>>,
    private val readStats: suspend () -> Result<List<EngineStats>>,
) {
    var policies by mutableStateOf<List<EnginePolicyRow>?>(null)
    var stats by mutableStateOf<List<EngineStats>>(emptyList())
    var policiesFailed by mutableStateOf(false)
    var statsFailed by mutableStateOf(false)
    var busy by mutableStateOf(false)
    private val acting = Mutex()
    private val asked = AtomicInteger()

    /** Both reads at once (MED-03.3); an older load's answer never replaces a newer one's. Answers the two failures. */
    suspend fun load(): Pair<Throwable?, Throwable?> {
        val mine = asked.incrementAndGet()
        val (pol, st) = coroutineScope {
            val a = async { readPolicies() }; val b = async { readStats() }
            a.await() to b.await()
        }
        if (mine != asked.get()) return null to null
        pol.fold({ policies = it; policiesFailed = false }, { policiesFailed = true })
        st.fold({ stats = it; statsFailed = false }, { statsFailed = true })
        return pol.exceptionOrNull() to st.exceptionOrNull()
    }

    /** Runs [action] unless another runs; a second tap while one runs is refused (false), not queued behind it. */
    suspend fun act(action: suspend () -> Unit): Boolean {
        if (!acting.tryLock()) return false
        busy = true
        try { action() } finally { busy = false; acting.unlock() }
        return true
    }
}

/** «أكواد التفعيل»: the counts, the batches, the page shown, and one generation at a time. */
internal class AdminCodesStateHolder(
    private val readStats: suspend () -> Result<AdminCodeStats>,
    private val readBatches: suspend () -> Result<AdminRepository.CodeBatches>,
    private val readPage: suspend (offset: Int, filter: AdminRepository.CodeFilter) -> Result<AdminPageOf<AdminCode>>,
) {
    var stats by mutableStateOf<AdminCodeStats?>(null)
    var statsFailed by mutableStateOf(false)
    var batches by mutableStateOf<AdminRepository.CodeBatches?>(null)
    var codes by mutableStateOf<List<AdminCode>?>(null)
    var hasMore by mutableStateOf(false)
    var loading by mutableStateOf(false)
    // A failed load is said with «إعادة المحاولة», not «جارٍ التحميل» for ever.
    var loadFailed by mutableStateOf(false)
    /** One generation at a time, whatever taps (audit 20 U-04). */
    val generating = app.sabbaq.admin.AdminActionGate()
    private val asked = AtomicInteger()

    suspend fun loadSummary() {
        statsFailed = false
        readStats().onSuccess { stats = it }.onFailure { statsFailed = true }
        readBatches().onSuccess { batches = it }
    }

    /** The page at [offset] for [filter]; null when a newer page was asked meanwhile (its answer is dropped). */
    suspend fun loadPage(offset: Int, filter: AdminRepository.CodeFilter): Result<AdminPageOf<AdminCode>>? {
        val mine = asked.incrementAndGet()
        loading = true
        loadFailed = false
        val result = readPage(offset, filter)
        if (mine != asked.get()) return null
        result.fold({ page -> codes = page.items; hasMore = page.hasMore }, { loadFailed = true })
        loading = false
        return result
    }
}

/** «استثناءات الوجهة الافتراضية»: the server's policy, the country shown, its list being edited, and each country's draft. */
internal class AdminZonesStateHolder(private val readPolicy: suspend () -> Result<AdminZones.Policy>) {
    var policy by mutableStateOf<AdminZones.Policy?>(null)
    var busy by mutableStateOf(false)
    var country by mutableStateOf(AdminZones.COUNTRIES.first())
    var enabled by mutableStateOf(false)
    var zones by mutableStateOf<List<EditableZone>>(emptyList())
    var maxZones by mutableStateOf("")
    var proximity by mutableStateOf("")
    /** A country's unsaved list and switch, kept while the other country is shown and while the limits are saved. */
    val drafts = mutableStateMapOf<String, Pair<Boolean, List<EditableZone>>>()
    private val loads = Mutex()

    /** The policy's limits into the fields; the list being edited stays. */
    fun showLimits(p: AdminZones.Policy) {
        policy = p
        maxZones = p.defaultMax.toString()
        proximity = p.proximityKm.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
    }

    /** The policy, and the country's own draft when it has one, else its saved list. */
    fun show(p: AdminZones.Policy) {
        showLimits(p)
        drafts[country]?.let { (on, list) -> enabled = on; zones = list; return }
        val c = p.countries[country] ?: AdminZones.Country()
        enabled = c.enabled; zones = ZoneJson.parse(c.zonesJson)
    }

    /** The other country, its zones in the same step: one frame with this country and the other's zones could save them
     * over it (audit 20 M-03). The country left keeps its draft only when it differs from the saved one. */
    fun switchCountry(next: String) {
        if (next == country) return
        policy?.let { p -> if (AdminZoneDrafts.changed(p, country, enabled, ZoneJson.write(zones))) drafts[country] = enabled to zones else drafts.remove(country) }
        country = next
        policy?.let(::show)
    }

    /** The server's policy, one read at a time; answers the failure for the screen to say. */
    suspend fun load(): Throwable? = loads.withLock {
        busy = true
        try { readPolicy().fold({ show(it); null }, { it }) } finally { busy = false }
    }
}
