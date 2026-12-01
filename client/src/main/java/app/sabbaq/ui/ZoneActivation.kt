package app.sabbaq.ui

import app.sabbaq.core.engine.zones.ZoneLimit
import app.sabbaq.service.zones.ZoneWarmer
import app.sabbaq.ui.map.GeoPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The reference's activation of a zone saved «pending» by older versions: it waits switched off while its streets are
 * cached, then switches on. The wait takes up to a minute and ran on the zone page's scope, so leaving the page
 * cancelled it and the zone stayed off. It runs here, outside any page; the finished warm-up is applied by the driver
 * panel (SettingsScreen) to the conditions as they are then, so nothing typed meanwhile is overwritten.
 */
internal object ZoneActivation {
    data class Finished(val exclude: Boolean, val points: List<GeoPoint>, val name: String, val ok: Boolean, val names: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _warming = MutableStateFlow<List<GeoPoint>?>(null)
    val warming: StateFlow<List<GeoPoint>?> = _warming.asStateFlow()
    private val _finished = MutableStateFlow<List<Finished>>(emptyList())
    val finished: StateFlow<List<Finished>> = _finished.asStateFlow()

    /** The last result, said on the zone page (text, is a warning). */
    val notice = MutableStateFlow<Pair<String, Boolean>?>(null)

    /** False while another zone is being prepared (one at a time, as before). */
    fun start(exclude: Boolean, zone: EditableZone): Boolean {
        if (_warming.value != null) return false
        _warming.value = zone.points
        val mine = ++generation
        job = scope.launch {
            // A cancellation (another account's sign-in, [clear]) ends here: runCatching swallowed it and the result was
            // added to the next account's draft (audit 28 C-03). Any other failure is a zone not prepared.
            // The warming itself is cancelled with this preparation (audit 28 C-03): awaited alone, it ran on in the
            // warmer's own scope and kept its lock after [clear].
            val warming = ZoneWarmer.warmAsync(zone.corners()).also { warmingNow = it }
            val result = try { warming.await() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { null }
            if (mine != generation) return@launch
            _warming.value = null
            _finished.update { it + Finished(exclude, zone.points, zone.name, result?.ok == true, result?.names ?: 0) }
        }
        return true
    }

    /** The preparation running now, so another account's sign-in can stop it ([clear]). */
    private var job: kotlinx.coroutines.Job? = null
    private var warmingNow: kotlinx.coroutines.Deferred<*>? = null

    /** Each preparation's turn; [clear] moves it on, so a result that still arrives belongs to no one. */
    private var generation = 0

    fun taken(done: Finished) = _finished.update { it - done }

    /** Another account: a zone the last one was preparing is not added to the new one's draft (audit A5-10). */
    fun clear() {
        // The preparation itself stops too (audit 04 3.5): left running, it kept the next account from preparing any zone
        // until it ended, and then added its result.
        generation++
        job?.cancel()
        job = null
        warmingNow?.cancel()
        warmingNow = null
        _warming.value = null
        _finished.value = emptyList()
        notice.value = null
    }

    /**
     * [draft] with the zone switched on (within the administration's limit), or null when the zone is no longer there.
     * A zone that could not be prepared is switched on anyway (owner, 2026-10-31).
     */
    fun applyTo(draft: FilterDraft, done: Finished, maxActive: Int): Pair<FilterDraft, Boolean>? {
        val list = draft.zones(done.exclude).toMutableList()
        val i = list.indexOfFirst { it.points == done.points }
        if (i < 0) return null
        val rest = ZoneJson.write(list.filterIndexed { k, _ -> k != i })
        val others = if (done.exclude) ZoneLimit.activeCount(draft.zonesJson, rest) else ZoneLimit.activeCount(rest, draft.excludeZonesJson)
        val allowed = ZoneLimit.canActivate(others, maxActive)
        list[i] = list[i].copy(pending = false, active = allowed)
        return draft.withZones(done.exclude, list) to allowed
    }
}
