package app.sabbaq.service.engine

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.sabbaq.core.engine.Decision
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.SafeAutoDecline

/**
 * Runs [SafeAutoDecline] (audit 33-23): after a human pause (600–1200 ms) the card is read again, and only if its
 * accept button and the one decline button are still there is the decline clicked through accessibility (never a
 * touch at a point); one decline per 1.5 s at most. Every decision is made with the gate open.
 */
object AutoDeclineExecutor {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastAtMs = 0L
    const val COOLDOWN_MS = 1_500L

    fun onRejected(ride: ParsedRide, decision: Decision, config: EngineConfig, gateOpen: () -> Boolean, done: (String) -> Unit) {
        if (!SafeAutoDecline.eligible(ride, decision, config)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAtMs < COOLDOWN_MS) return
        lastAtMs = now
        val accept = ride.acceptNode ?: return
        val pause = 600L + (Math.random() * 600).toLong()
        main.postDelayed({
            runCatching {
                if (!gateOpen()) return@runCatching
                if (!accept.refresh()) return@runCatching
                val button = SafeAutoDecline.findDecline(accept) ?: run { done("auto_decline_no_button"); return@runCatching }
                if (!button.refresh()) return@runCatching
                done(if (button.click()) "auto_decline_sent" else "auto_decline_refused")
            }
        }, pause)
    }
}
