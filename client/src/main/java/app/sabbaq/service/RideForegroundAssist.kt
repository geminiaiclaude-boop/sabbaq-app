package app.sabbaq.service

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import app.sabbaq.core.TelemetryStage
import app.sabbaq.telemetry.TelemetryRepository

/**
 * Brings Jeeny's offer screen to the front from its offer notification (audit 31-05), when the driver turned it on and
 * another app is in front: the notification names no destination, the window does, and the decision waits for the
 * window anyway (notif grace). Called once per offer (the notification's offer key is claimed before). Skipped on a
 * dark or locked screen (Jeeny shows its own window there, or the notification path accepts), during a call, and when
 * Jeeny is already in front. Every outcome is traced, so the fleet's numbers show whether it helps.
 */
object RideForegroundAssist {
    /** At most one pull to the front in this time (Gemini 279 #244): a driver who left Jeeny is not pulled back again and again. */
    const val COOLDOWN_MS = 3_000L
    @Volatile private var lastSentAt = Long.MIN_VALUE / 2

    internal fun coolingDown(now: Long, last: Long): Boolean = now - last < COOLDOWN_MS

    fun bring(context: Context, contentIntent: PendingIntent?, send: (PendingIntent) -> Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        val why = if (coolingDown(now, lastSentAt)) "cooldown" else skipReason(context, contentIntent)
        if (why != null) {
            TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_front_skip:$why", provider = "jeeny")
            return
        }
        val sent = send(contentIntent!!)
        if (sent) lastSentAt = now
        TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, if (sent) "notif_front" else "notif_front_failed", provider = "jeeny")
    }

    private fun skipReason(context: Context, contentIntent: PendingIntent?): String? {
        if (contentIntent == null) return "no_intent"
        if (SabbaqA11yService.rideWindowInFront()) return "in_front"
        val power = context.getSystemService(PowerManager::class.java)
        if (power != null && !power.isInteractive) return "screen_off"
        if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return "locked"
        val mode = context.getSystemService(AudioManager::class.java)?.mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE) return "call"
        return null
    }
}
