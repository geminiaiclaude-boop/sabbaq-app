package app.sabbaq.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.sabbaq.service.KeeperService

/** The «إيقاف سبّاق» action of Sabbaq's notifications (KeeperService.stopIntent); not exported. */
class StopMonitoringReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        KeeperService.stopFromNotification(context.applicationContext)
    }
}
