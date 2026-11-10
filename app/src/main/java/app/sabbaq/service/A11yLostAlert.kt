package app.sabbaq.service

import app.sabbaq.notifications.NotificationAccent
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager

/**
 * The reference service's `showA11yDownAlert` + `playA11yAlarmTone` (ACTION_A11Y_LOST): the moment
 * the accessibility service goes while monitoring is on, a high-priority alert whose tap opens
 * Android's accessibility settings, and an alarm tone (tone 93, 900 ms) at most every 2 minutes.
 * Cancelled when the service is back.
 */
object A11yLostAlert {
    const val NOTIFICATION_ID = 1003
    internal const val TONE_MIN_GAP_MS = 120_000L
    /** The reference's tone number (ToneGenerator id 93) and length. */
    internal const val A11Y_LOST_TONE = 93
    internal const val TONE_MS = 900
    @Volatile private var lastToneAtMs = 0L

    fun show(context: Context) {
        val ctx = context.applicationContext
        val ar = LocaleManager.isArabic()
        val title = if (ar) "توقّف القنص ⚠️" else "Sniping stopped ⚠️"
        val text = if (ar) "خدمة الوصول متوقفة. اضغط لإعادة تفعيلها واستئناف القنص." else "Accessibility service is off. Tap to re-enable it and resume sniping."
        KeeperService.createChannels(ctx)
        val open = PendingIntent.getActivity(ctx, NOTIFICATION_ID,
            app.sabbaq.ui.AccessibilitySetup.accessibilitySettingsIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(ctx, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification) }
        playTone()
    }

    fun cancel(context: Context) {
        runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    fun accessibilityEnabled(context: Context): Boolean {
        val expectedId = ComponentName(context, SabbaqA11yService::class.java).flattenToString()
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return true
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { it.id == expectedId }
    }

    /** The alarm sounds again only after [TONE_MIN_GAP_MS]; a clock set back counts as due. */
    internal fun toneDue(lastAtMs: Long, nowMs: Long): Boolean = lastAtMs == 0L || nowMs < lastAtMs || nowMs - lastAtMs >= TONE_MIN_GAP_MS

    private fun playTone() {
        val now = System.currentTimeMillis()
        if (!toneDue(lastToneAtMs, now)) return
        lastToneAtMs = now
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            tone.startTone(A11Y_LOST_TONE, TONE_MS)
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { tone.release() } }, 1500L)
        }
    }
}
