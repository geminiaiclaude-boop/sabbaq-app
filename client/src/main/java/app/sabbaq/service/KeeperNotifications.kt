package app.sabbaq.service
import app.sabbaq.notifications.NotificationAccent
import app.sabbaq.fleet.FloatingBubble
import android.os.PowerManager
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.fleet.KeepAlive
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.notifications.NotificationTemplates
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.voice.VoiceAnnouncer
import app.sabbaq.voice.VoiceKind
import app.sabbaq.voice.VoiceLines
import app.sabbaq.voice.VoiceRules
import java.time.Instant
import app.sabbaq.ui.MainActivity
import kotlinx.coroutines.*
import app.sabbaq.service.KeeperService.Companion.ALERT_CHANNEL_ID
import app.sabbaq.service.KeeperService.Companion.CHANNEL_ID
import app.sabbaq.service.KeeperService.Companion.NOTIFICATION_ID
import app.sabbaq.service.KeeperService.Companion.createChannels
import app.sabbaq.service.KeeperService.Companion.stopIntent

// The keeper's foreground notification and alerts, apart from its monitoring loop (audit 02 I-04).

internal fun KeeperService.createChannel() = createChannels(this)

internal fun KeeperService.updateNotification() {
    // Waiting for the network stays said while it waits (audit A3-09: any other change wrote «on» over it).
    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID,
        buildNotification(resuming = pausedForOutage, waitingForNetwork = pausedForOutage))
}

internal fun KeeperService.notifyAlert(id: Int, title: String, text: String) {
    createChannel()
    val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
        .setColor(NotificationAccent.NAVY)
        .setAutoCancel(true)
        .setContentIntent(openAppIntent())
        .build()
    runCatching { getSystemService(NotificationManager::class.java)?.notify(id, notification) }
}

internal fun KeeperService.openAppIntent() = android.app.PendingIntent.getActivity(
    this,
    0,
    Intent(this, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    },
    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
)

internal fun KeeperService.buildNotification(resuming: Boolean, waitingForNetwork: Boolean = false, a11yOff: Boolean = accessibilityWasOn == false) = NotificationCompat.Builder(this, CHANNEL_ID)
    .setContentTitle(when {
        a11yOff -> (if (LocaleManager.isArabic()) "سبّاق متوقف: إمكانية الوصول مطفأة" else "Sabbaq stopped: accessibility is off")
        waitingForNetwork -> (if (LocaleManager.isArabic()) "سبّاق متوقف مؤقتًا" else "Sabbaq is paused")
        resuming -> (if (LocaleManager.isArabic()) "سبّاق يستأنف المتابعة…" else "Sabbaq is resuming monitoring…")
        else -> (if (LocaleManager.isArabic()) "سبّاق الطلبات مفعّل" else "Sabbaq order monitoring is on")
    })
    .setContentText(when {
        a11yOff -> (if (LocaleManager.isArabic()) "اضغط لإعادة تفعيل إمكانية الوصول لسبّاق؛ يعود القبول فورًا بعدها." else "Tap to switch Sabbaq's accessibility back on; accepting resumes at once.")
        waitingForNetwork -> (if (LocaleManager.isArabic()) "بانتظار الإنترنت لتأكيد اشتراكك؛ يعود تلقائيًا عند الاتصال." else "Waiting for the internet to confirm your subscription; it returns automatically when connected.")
        resuming -> (if (LocaleManager.isArabic()) "نتحقق من اشتراكك ونعيد المتابعة تلقائيًا." else "We are verifying your subscription and resuming monitoring automatically.")
        else -> (if (LocaleManager.isArabic()) "يراقب العروض وفق الإعدادات التي اخترتها." else "It monitors orders according to the settings you chose.")
    })
    .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
    .setColor(NotificationAccent.NAVY)
    .setCategory(NotificationCompat.CATEGORY_SERVICE)
    .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
    .setOngoing(true)
    .setOnlyAlertOnce(true)
    .addAction(
        android.R.drawable.ic_media_pause,
        (if (LocaleManager.isArabic()) "إيقاف" else "Stop"),
        stopIntent(this),
    )
    .setContentIntent(if (a11yOff) A11yLostAlert.settingsIntent(this) else openAppIntent())
    .build()
