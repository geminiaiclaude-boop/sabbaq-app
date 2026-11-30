package app.sabbaq.service

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import app.sabbaq.Settings
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.telemetry.TelemetryStage

/**
 * The accessibility service switched off is seen when the system setting changes, not at the next keeper check
 * (audit 32-05): an observer on the enabled services list, held while the keeper runs. Every «lost» is judged after
 * [SETTLE_MS] (the service ending and a new instance binding, as after an update or a settings refresh, is not a loss),
 * and only while the driver wants monitoring and no service is connected; a service back cancels the alert at once.
 */
object A11yBindingMonitor {
    /** Long enough for Android to bind the service again after a rebind, short enough to warn within two seconds. */
    const val SETTLE_MS = 1_600L
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var observer: ContentObserver? = null
    @Volatile private var appContext: Context? = null

    private val judge = Runnable {
        val ctx = appContext ?: return@Runnable
        if (SabbaqA11yService.instance != null) { runCatching { A11yLostAlert.cancel(ctx) }; return@Runnable }
        if (!Settings.monitoringWanted) return@Runnable
        TelemetryRepository.trace(TelemetryStage.SERVICE_DESTROYED, if (A11yLostAlert.accessibilityEnabled(ctx)) "a11y_unbound" else "a11y_switched_off")
        runCatching { A11yLostAlert.show(ctx) }
    }

    /** The service ended or the setting changed: judged once, after the settle time, whatever comes in between. */
    fun lostSoon(context: Context) {
        appContext = context.applicationContext
        main.removeCallbacks(judge)
        main.postDelayed(judge, SETTLE_MS)
    }

    fun register(context: Context) {
        if (observer != null) return
        val ctx = context.applicationContext
        appContext = ctx
        val o = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = lostSoon(ctx)
        }
        runCatching {
            ctx.contentResolver.registerContentObserver(AndroidSettings.Secure.getUriFor(AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, o)
            ctx.contentResolver.registerContentObserver(AndroidSettings.Secure.getUriFor(AndroidSettings.Secure.ACCESSIBILITY_ENABLED), false, o)
            observer = o
        }
    }

    fun unregister(context: Context) {
        val o = observer ?: return
        observer = null
        main.removeCallbacks(judge)
        runCatching { context.applicationContext.contentResolver.unregisterContentObserver(o) }
    }
}
