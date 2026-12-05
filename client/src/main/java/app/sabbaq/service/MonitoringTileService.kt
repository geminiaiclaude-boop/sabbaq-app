package app.sabbaq.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.Settings

/**
 * A quick-settings tile that starts and stops monitoring from the notification shade, without opening Sabbaq. It is
 * the floating control's button in another place: the same checks (MonitoringStarter), the same causes in telemetry
 * (`tile_stop`, `tile_fail.<why>`, which PendingStart forgets and keeps like the bubble's), the Accessibility setting
 * opened when that is what is missing, and Sabbaq opened for anything else. On a locked phone it asks for the unlock
 * first, so a pocket press on the lock screen cannot stop the driver's orders.
 */
class MonitoringTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        val ctx = applicationContext
        val ar = LocaleManager.isArabic()
        if (MonitoringStarter.isRunning()) {
            MonitoringStarter.stop(ctx, "tile_stop")
            toast(if (ar) "⏸️ تم إيقاف العمل" else "⏸️ Everything paused")
            changed()
            return
        }
        val why = runCatching { MonitoringStarter.start(ctx) }.getOrDefault("error")
        if (why == null) {
            toast(if (ar) "🚀 بدأ العمل" else "🚀 Monitoring started")
            changed()
            return
        }
        // Not started: the cause is recorded and the wish kept, so Sabbaq starts by itself once the phone is ready
        // (PendingStart), exactly as after the floating control's failed start.
        Settings.isActive = false
        Settings.stopMonitoring("tile_fail.$why")
        if (why == "no_a11y") {
            toast(if (ar) "فعّل خدمة الوصول لسبّاق، وسيبدأ العمل وحده بعدها" else "Turn on Sabbaq's accessibility service; it starts by itself then")
            // A sideloaded phone on Android 13+ locks the switch: the app opens on the guide that unlocks it.
            if (app.sabbaq.ui.AccessibilitySetup.requiresRestrictedSettingsGuidance(ctx)) openApp(app.sabbaq.ui.MainActivity.ROUTE_A11Y_GUIDE)
            else launch(app.sabbaq.ui.AccessibilitySetup.accessibilitySettingsIntent(ctx))
        } else {
            toast(when (why) {
                "no_session" -> if (ar) "سجّل الدخول في سبّاق لبدء العمل" else "Sign in to Sabbaq to start"
                else -> if (ar) "افتح سبّاق لبدء العمل" else "Open Sabbaq to start"
            })
            openApp()
        }
        changed()
    }

    /** After a start or stop here: the floating control shows the same state, and redraws itself from any thread. */
    private fun changed() {
        runCatching { app.sabbaq.fleet.FloatingBubble.refresh() }
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val ar = LocaleManager.isArabic()
        val running = MonitoringStarter.isRunning()
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        val state = if (running) (if (ar) "يعمل" else "On") else (if (ar) "متوقف" else "Paused")
        // The state in words under the label (Android 10+), not only the tile's colour.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = state
        tile.contentDescription = getString(R.string.tile_label) + (if (ar) "، " else ", ") + state
        runCatching { tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_sabbaq) }
        tile.updateTile()
    }

    /** The app, on [route] or its first page (audit 24 D-01: «driver» was a route nothing read). */
    private fun openApp(route: String? = null) = launch(Intent(this, app.sabbaq.ui.MainActivity::class.java)
        .apply { if (route != null) putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, route) })

    /** Opens [intent] and closes the shade; Android 14 only accepts a PendingIntent here. */
    private fun launch(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // An action of its own (audit M-06): with none and request code 0, this PendingIntent was the very one of the
        // keeper's and the bubble's notifications (extras are not part of a PendingIntent's identity), and
        // FLAG_UPDATE_CURRENT gave their tap this route, or took it from the tile.
        if (intent.action == null) intent.action = TILE_OPEN + (intent.getStringExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE) ?: "")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(PendingIntent.getActivity(this, TILE_REQUEST, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun toast(text: String) = runCatching {
        Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TILE_OPEN = "app.sabbaq.action.TILE_OPEN."
        private const val TILE_REQUEST = 7301

        /** Asks Android to redraw the tile now: monitoring changed somewhere else (the app, the bubble, the keeper). */
        fun requestRefresh(context: Context) = runCatching {
            requestListeningState(context, ComponentName(context, MonitoringTileService::class.java))
        }
    }
}
