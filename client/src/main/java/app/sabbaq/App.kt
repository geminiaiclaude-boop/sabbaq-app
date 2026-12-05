package app.sabbaq

import android.app.Application
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.support.SupportRepository
import app.sabbaq.service.KeeperService
import app.sabbaq.service.ProfileRepository
import app.sabbaq.stats.OfferDecisionLogStore
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.voice.VoiceAnnouncer

class App : Application() {
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The per-app language set from the system's settings arrives as a configuration change (audit A3-21).
        LocaleManager.invalidate()
    }

    /**
     * Android asks every app for memory before it ends any (owner 2026-12-04: «سباق في مشكله جعلت الاندرويد يقتله»; 171
     * low-memory kills in 14 days, and Sabbaq answered none). With monitoring off, the place index (rebuilt from the cache
     * on its next use) goes; with monitoring on, nothing the engine reads from is dropped.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !Settings.monitoringWanted) {
            runCatching { app.sabbaq.service.zones.ZoneStore.releaseIndex() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        LocaleManager.restore(this)
        Settings.init(this)
        runCatching { Settings.applyNightMode() }
        app.sabbaq.service.zones.ZoneStore.init(this)
        app.sabbaq.service.zones.ExcludeZoneAlerts.init(this)
        runCatching { OfferDecisionLogStore.init(this) }
        runCatching { app.sabbaq.stats.OfferStatsStore.init(this) }
        runCatching { NotificationCenter.init(this); NotificationCenter.useAccountRules() }
        runCatching { SupportRepository.init(this) }
        runCatching { ProfileRepository.init(this) }
        runCatching { TelemetryRepository.init(this) }
        runCatching { app.sabbaq.fleet.FleetRepository.init(this) }
        runCatching { app.sabbaq.celebrate.CelebrationCenter.init(this) }
        // Which marketing agent's link this install came from (0210): read once, reported in the background.
        runCatching { app.sabbaq.agents.AgentLink.onLaunch(this) }
        // Another account's licence answer wipes the device-only history of the previous one before it is shown.
        SupabaseClient.subscriptionListener = {
            runCatching { app.sabbaq.stats.AccountScope.onAccount(this, SupabaseClient.accountKey()) }
            app.sabbaq.celebrate.CelebrationCenter.observe(it)
        }
        runCatching { app.sabbaq.fleet.ZonePolicyRepository.init(this) }
        runCatching { app.sabbaq.fleet.ScreenSamples.init(this) }
        runCatching { app.sabbaq.fleet.UpdateTelemetry.recordRun(this) }
        // The APK this version was installed from stays in the cache otherwise (about 16 MB).
        runCatching { Thread({ app.sabbaq.fleet.ApkUpdater.cleanUpAfterUpdate(this, BuildConfig.VERSION_CODE.toLong()) }, "sabbaq-update-clean").start() }
        runCatching { app.sabbaq.fleet.KeepAlive.reportProcessExits(this) }
        SupabaseClient.init(this)
        VoiceAnnouncer.init(this)
        // A process that died with the alarm raised gives the driver's level back (audit A3-18).
        runCatching { app.sabbaq.service.AlarmBoost.restoreAfterDeath(this) }
        runCatching { app.sabbaq.fleet.FloatingBubble.attach(this) }
        // A new process starts with no session in memory and the runtime gate closed. The
        // saved session (encrypted) lets monitoring resume once the license is confirmed again.
        SupabaseClient.clearSession(forget = false)
        Settings.clearProcessAuthorizationState()
        KeeperService.resumeIfWanted(this)
        runCatching { app.sabbaq.fleet.KeepAlive.schedule(this) }
        runCatching { app.sabbaq.fleet.UpdateCheckJob.schedule(this) }
        runCatching { app.sabbaq.notifications.NotificationSyncJob.schedule(this) }
        runCatching { app.sabbaq.notifications.PushSetup.init(this) }
    }
}
