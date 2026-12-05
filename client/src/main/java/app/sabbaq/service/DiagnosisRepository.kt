package app.sabbaq.service

import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.AcceptanceFunnel
import app.sabbaq.core.engine.FunnelSnapshot
import app.sabbaq.core.engine.FunnelVerdict
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The acceptance funnel of this device: the service feeds every step an offer passes or
 * stops at, the dashboard shows the verdict, and each change of verdict goes to telemetry as
 * HEARTBEAT "diag:<code>" so the administration sees where a driver's offers stop.
 */
object DiagnosisRepository {
    data class State(val snapshot: FunnelSnapshot, val verdict: FunnelVerdict)

    val funnel = AcceptanceFunnel { System.currentTimeMillis() }
    private val _state = MutableStateFlow(compute())
    val state: StateFlow<State> = _state.asStateFlow()
    @Volatile private var lastReported: FunnelVerdict? = null
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val throttle = TrailingThrottle(REFRESH_MS, { android.os.SystemClock.elapsedRealtime() }) { delayMs, run ->
        main.postDelayed({ runCatching(run) }, delayMs)
    }

    /**
     * Recomputes at most every 2 s unless [force] (elapsed clock), and once more at the end of the 2 s for a call it
     * dropped, so the last state of a burst shows without waiting for another event; reports a changed verdict once.
     */
    fun refresh(force: Boolean = false) = throttle.call(force, ::recompute)

    private val recomputeLock = Any()

    private fun recompute() {
        // One at a time: a forced refresh beside the trailing one could publish an older state last or report twice (A3-19).
        val next: State
        val changed: Boolean
        synchronized(recomputeLock) {
            next = compute()
            _state.value = next
            changed = next.verdict != lastReported
            if (changed) lastReported = next.verdict
        }
        if (changed) {
            runCatching {
                TelemetryRepository.trace(TelemetryStage.HEARTBEAT, reasonCode = ("diag:" + next.verdict.code).take(48),
                    detail = next.verdict.reason?.let { "r=" + it.take(60) })
            }
        }
    }

    private fun compute(): State {
        val snapshot = funnel.snapshot()
        return State(snapshot, AcceptanceFunnel.diagnose(snapshot, System.currentTimeMillis()))
    }

    private const val REFRESH_MS = 2_000L
}
