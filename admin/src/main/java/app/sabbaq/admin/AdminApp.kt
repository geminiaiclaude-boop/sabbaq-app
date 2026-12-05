package app.sabbaq.admin

import android.app.Application
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.service.zones.ZoneStore
import app.sabbaq.support.SupportFiles
import kotlinx.coroutines.launch

/**
 * The administration app (owner, 2026-11-23): only what the admin panel reads is set up. None of the drivers' app's
 * services, jobs, telemetry or crash reports start here, so an administrator's phone never counts in the fleet's numbers.
 */
class AdminApp : Application() {
    /** The app's own work, kept for its life; one failure never cancels the rest (audit 18 M1). */
    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The per-app language set from the system's settings arrives as a configuration change (audit A3-21).
        LocaleManager.invalidate()
    }

    override fun onCreate() {
        super.onCreate()
        // An administrator signing in here is no driver (audit 18 M2).
        app.sabbaq.network.SupabaseClient.createsDriverProfile = false
        // A role's refusal is about the request, never the session (audit 23 A-01: the code lived in the shared client).
        app.sabbaq.network.SupabaseClient.FeatureException.moreRequestRefusals = AdminErrors.REQUEST_REFUSALS
        LocaleManager.restore(this)
        Settings.init(this)
        runCatching { Settings.applyNightMode() }
        // The zone editor's local stores, the inbox of server messages and the support media cache.
        ZoneStore.init(this)
        // Exports older than an hour do not stay on the phone (audit 20 U-03).
        Thread { runCatching { AdminExports.cleanup(this) } }.start()
        // The inbox is the server's notices only: the drivers' account reminders never run here (audit 05 H-07).
        // The server's notices only: the drivers' account rules are never asked for here (Gemini 279 #47).
        runCatching { NotificationCenter.init(this) }
        // The support composer stages a photo or a recording in the repository's folder (audit 19 C-01: never set up here,
        // every attachment and voice note from the administration failed).
        runCatching { app.sabbaq.support.SupportRepository.init(this) }
        runCatching { SupportFiles.init(this) }
        SupabaseClient.init(this)
        // A new process starts with no session in memory; AdminActivity resumes the saved one.
        SupabaseClient.clearSession(forget = false)
        // The city list, so a driver's page names the city a phone reports from the first open (review 2026-11-24: it
        // was read only after the zones card had been opened).
        appScope.launch {
            runCatching { app.sabbaq.admin.AdminCities.all(this@AdminApp) }
        }
    }
}
