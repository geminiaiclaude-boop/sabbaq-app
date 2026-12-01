package app.sabbaq.service.zones

import app.sabbaq.core.engine.DestinationMode
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.engine.DecisionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * «تجنّب هذه الوجهة» on the excluded-zone alert (audit 31-08): the accepted ride's destination joins the avoided words
 * (destExcludeKeywords, split as the engine splits), and the word list is switched on, so the same destination is
 * refused by name next time even before its place is known. Not exported: only Sabbaq's own notification sends it.
 */
class AvoidDestinationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val dest = intent.getStringExtra(EXTRA_DEST)?.trim()?.take(80).orEmpty()
        if (dest.isEmpty()) return
        val app = context.applicationContext
        val done = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            try {
                val cfg = Settings.engineConfig
                if (!fits(cfg)) return@launch
                val have = cfg.destExcludeKeywords.split(*DecisionEngine.LIST_SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
                val joined = (have + dest).distinctBy { DecisionEngine.fold(it) }.joinToString(", ")
                val ok = Settings.saveEngineConfig(cfg.copy(destExcludeKeywords = joined, destExcludeEnabled = true, destHomeMode = DestinationMode.EXCLUDE))
                runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(ExcludeZoneAlerts.NOTIFICATION_ID) }
                val ar = LocaleManager.isArabic()
                Toast.makeText(app, if (ok) (if (ar) "أُضيفت «$dest» إلى الوجهات التي تتجنبها" else "\"$dest\" added to the destinations you avoid")
                    else (if (ar) "تعذّر الحفظ" else "Could not save"), Toast.LENGTH_SHORT).show()
            } finally { done.finish() }
        }
    }

    companion object {
        const val EXTRA_DEST = "dest"

        /** The avoided-words rule can take it: the driver's words are not the «go to» list in use. */
        fun fits(cfg: app.sabbaq.core.engine.EngineConfig): Boolean =
            cfg.destHomeMode == app.sabbaq.core.engine.DestinationMode.EXCLUDE || !cfg.includeActive
    }
}
