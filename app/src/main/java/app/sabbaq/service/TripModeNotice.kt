package app.sabbaq.service

import app.sabbaq.notifications.NotificationAccent
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.core.engine.RideApp

/** Tells the driver what trip mode did, since turning the other app back on is theirs to do after the ride. */
internal object TripModeNotice {
    private const val NOTIFICATION_ID = 1091

    fun show(context: Context, other: RideApp, offline: Boolean) {
        val ctx = context.applicationContext
        val ar = LocaleManager.isArabic()
        val name = when (other) {
            RideApp.JEENY -> if (ar) "جيني" else "Jeeny"
            RideApp.PETRA -> if (ar) "بترا" else "Petra"
            RideApp.BOLT -> if (ar) "بولت" else "Bolt"
        }
        val title = if (ar) "وضع الرحلة" else "Trip mode"
        val text = when {
            offline && ar -> "توقف استقبال الطلبات في $name. شغّله من $name بعد انتهاء رحلتك."
            offline -> "$name stopped taking offers. Turn it back on in $name after your ride."
            ar -> "تعذر إيقاف الطلبات في $name. أوقفها بنفسك إن كنت في رحلة."
            else -> "Could not stop offers in $name. Stop them yourself during your ride."
        }
        KeeperService.createChannels(ctx)
        val notification = NotificationCompat.Builder(ctx, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq).setColor(NotificationAccent.NAVY)
            .setAutoCancel(true).build()
        ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
    }
}
