package app.sabbaq.fleet

import app.sabbaq.notifications.NotificationAccent
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import app.sabbaq.Settings
import app.sabbaq.core.ProcessExit
import app.sabbaq.core.StandbyBucket
import app.sabbaq.core.TelemetryStage
import app.sabbaq.receiver.WatchdogReceiver
import app.sabbaq.telemetry.TelemetryRepository

/**
 * Keeps monitoring alive against the ways Android ends it:
 * - a watchdog alarm every 15 minutes restarts the service when the system or the phone maker's
 *   cleaner killed it (the foreground service's sticky restart is skipped on many phones);
 * - swiping Sabbaq out of recent apps re-arms a restart a few seconds later;
 * - Android 11+ app hibernation ("pause app activity if unused") and the rare/restricted standby
 *   buckets are detected and shown to the driver with the screen that turns them off;
 * - every process death Android recorded (ApplicationExitInfo) is reported with its reason, so the
 *   fleet report shows which phones and versions are being killed and why.
 */
object KeepAlive {
    private const val WATCHDOG_MS = 15 * 60_000L
    private const val REQUEST_WATCHDOG = 4101
    private const val REQUEST_SOON = 4102
    private const val KEY_SEEN_EXITS = "seen_exits"
    private const val PREFS = "sabbaq_fleet"
    private const val KEY_LAST_EXIT = "last_exit_ts"
    private const val KEY_LAST_NUDGE = "last_kill_nudge"
    private const val KEY_LAST_NUDGE_BLOCKED = "last_kill_nudge_blocked"
    const val NUDGE_SENT = "kill_nudge"
    const val NUDGE_BLOCKED = "kill_nudge_blocked"

    /** The telemetry reason of a kill nudge: sent, or blocked because the driver turned Sabbaq's notifications off. */
    fun nudgeReason(notificationsEnabled: Boolean): String = if (notificationsEnabled) NUDGE_SENT else NUDGE_BLOCKED

    private const val KEY_RETRIES = "restart_retries"
    private const val MAX_RETRIES = 5
    private const val FIRST_RETRY_MS = 2_000L

    /**
     * Arms the next watchdog check while the driver wants monitoring; cancels it otherwise. A
     * one-shot alarm allowed while idle, re-armed by every check: repeating alarms do not fire in Doze.
     */
    fun schedule(context: Context) {
        val app = context.applicationContext
        val alarms = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending = pending(app, REQUEST_WATCHDOG)
        // The soon-restart alarm goes too (audit 03 N-05): set just before monitoring stopped, it still woke the watchdog.
        if (!Settings.monitoringWanted) { alarms.cancel(pending); alarms.cancel(pending(app, REQUEST_SOON)); return }
        runCatching { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + WATCHDOG_MS, pending) }
    }

    /**
     * The reference engine's restart after an unrequested stop (task swiped away, service
     * destroyed by the system): 2, 4, 8, 16 and 32 seconds, then the 15-minute watchdog takes
     * over. An exact alarm when Android allows one, otherwise the nearest allowed while idle.
     */
    fun restartWithBackoff(context: Context) {
        if (!Settings.monitoringWanted) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val retries = prefs.getInt(KEY_RETRIES, 0)
        if (retries >= MAX_RETRIES) return
        prefs.edit().putInt(KEY_RETRIES, retries + 1).apply()
        val alarms = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = SystemClock.elapsedRealtime() + FIRST_RETRY_MS * (1L shl retries)
        val pending = pending(app, REQUEST_SOON)
        val exact = Build.VERSION.SDK_INT < 31 || runCatching { alarms.canScheduleExactAlarms() }.getOrDefault(false)
        runCatching {
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending)
        }.recoverCatching { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending) }
    }

    enum class WatchdogStep { RESTART, RESET_RETRIES }

    /**
     * What the 15-minute watchdog does: restart a stopped service, or, finding it running, clear the restart backoff;
     * a service Android brought back without a start command left the counter at its last value, and after five
     * restarts the next unrequested stop was never restarted.
     */
    fun watchdogStep(serviceRunning: Boolean): WatchdogStep = if (serviceRunning) WatchdogStep.RESET_RETRIES else WatchdogStep.RESTART

    /** A successful start clears the backoff, like the reference's crash_retry_count reset. */
    fun startedOk(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_RETRIES, 0).apply()
    }

    private fun pending(context: Context, request: Int): PendingIntent =
        PendingIntent.getBroadcast(context, request, Intent(context, WatchdogReceiver::class.java).setAction(WatchdogReceiver.ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Android 11+: true when the system may hibernate Sabbaq for being "unused". */
    fun hibernationOn(context: Context): Boolean = Build.VERSION.SDK_INT >= 30 &&
        runCatching { !context.packageManager.isAutoRevokeWhitelisted }.getOrDefault(false)

    /** The screen where the driver turns off "pause app activity if unused". */
    fun hibernationIntent(context: Context): Intent = app.sabbaq.ui.SettingsHighlight.forApp(context,
        Intent(if (Build.VERSION.SDK_INT >= 30) Intent.ACTION_AUTO_REVOKE_PERMISSIONS else android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** App standby bucket (API 28+), or 10 (active) when unknown. */
    fun standbyBucket(context: Context): Int = if (Build.VERSION.SDK_INT >= 28) runCatching {
        (context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).appStandbyBucket
    }.getOrDefault(10) else 10

    /** Device and keep-alive state for the fleet report (lowercase, telemetry detail contract). */
    fun deviceInfo(context: Context): String {
        val maker = Build.MANUFACTURER.orEmpty().lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(12).ifEmpty { "unknown" }
        val bat = runCatching { (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName) }
            .getOrDefault(false)
        val ram = runCatching {
            val info = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
            ((info.totalMem + 512L * 1024 * 1024) / (1024L * 1024 * 1024)).coerceIn(0, 64)
        }.getOrDefault(0L)
        // Sabbaq's own memory now, in MB (owner 2026-12-04: «سباق في مشكله جعلت الاندرويد يقتله»): with the kills' own
        // figure (reportProcessExits) it shows whether Sabbaq holds more than it should when Android ends it.
        val pss = runCatching { (android.os.Debug.getPss() / 1024L).coerceIn(0L, 9_999L) }.getOrDefault(0L)
        return "mf=$maker,bkt=${StandbyBucket.letter(standbyBucket(context))},hib=${if (hibernationOn(context)) 1 else 0}," +
            "bat=${if (bat) 1 else 0},ram=$ram,wd=${if (Settings.monitoringWanted) 1 else 0},pss=$pss"
    }

    /**
     * Reports each process death Android recorded since the last report (API 30+): reason and the
     * process importance at the time. Read once per process start.
     */
    fun reportProcessExits(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val ctx = context.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val since = prefs.getLong(KEY_LAST_EXIT, 0L)
        // The exits already reported, by time and process (audit 03 N-05): with the newest time alone, a clock set back
        // made every later exit «older» and none was reported again.
        val seen = prefs.getString(KEY_SEEN_EXITS, null)?.split(',')?.filter { it.isNotEmpty() }?.toHashSet()
        val all = runCatching {
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getHistoricalProcessExitReasons(ctx.packageName, 0, 16)
        }.getOrNull().orEmpty()
        val exits = all.filter { if (seen != null) "${it.timestamp}:${it.pid}" !in seen else it.timestamp > since }
        if (exits.isEmpty()) return
        prefs.edit().putLong(KEY_LAST_EXIT, maxOf(since, exits.maxOf { it.timestamp }))
            .putString(KEY_SEEN_EXITS, all.joinToString(",") { "${it.timestamp}:${it.pid}" }).apply()
        // The first run only anchors the timestamp, so an install never replays old history.
        if (since == 0L) return
        for (exit in exits.sortedBy { it.timestamp }) {
            val reason = ProcessExit.reason(exit.reason)
            val proc = if (exit.processName.orEmpty().contains(':')) "svc" else "main"
            TelemetryRepository.trace(TelemetryStage.PROCESS_EXIT, reason,
                // The process's memory when Android ended it, in MB (pss, rss): a kill of a Sabbaq that held too much shows here.
                detail = "imp=${exit.importance},p=$proc,sys=${if (ProcessExit.isSystemKill(reason)) 1 else 0}," +
                    "pss=${(exit.pss / 1024L).coerceIn(0L, 9_999L)},rss=${(exit.rss / 1024L).coerceIn(0L, 9_999L)}", provider = "sabbaq")
        }
        val kills = exits.count { ProcessExit.isSystemKill(ProcessExit.reason(it.reason)) }
        if (kills > 0 && app.sabbaq.Settings.monitoringWanted) runCatching { nudgeAfterKills(ctx, kills) }
    }

    /**
     * Android ended Sabbaq in the background: if a setting that stops this is still open, say so once a day and
     * open the readiness list. The driver changes nothing else; Sabbaq never asks twice in a day.
     */
    private fun nudgeAfterKills(ctx: Context, kills: Int) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_NUDGE, 0L) < 24 * 60 * 60_000L) return
        val pending = app.sabbaq.ui.DeviceSetupUi.pendingKeys().isNotEmpty() || !app.sabbaq.ui.PowerSetup.isBatteryUnrestricted(ctx)
        val ar = app.sabbaq.LocaleManager.isArabic()
        val family = app.sabbaq.ui.DeviceSetupUi.family
        // Phones without a known maker screen (Motorola among them) still keep apps alive when locked in recent apps.
        val text = when {
            pending && ar -> "أوقف أندرويد سبّاق في الخلفية $kills مرة. افتح سبّاق وأكمل إعدادات جهازك ليبقى يعمل."
            pending -> "Android stopped Sabbaq in the background $kills times. Open Sabbaq and finish your phone's settings to keep it running."
            family == app.sabbaq.core.engine.DeviceSetup.Family.OTHER && ar -> "أوقف أندرويد سبّاق $kills مرة. ثبّت سبّاق في قائمة التطبيقات الأخيرة (القفل) ليبقى يعمل."
            family == app.sabbaq.core.engine.DeviceSetup.Family.OTHER -> "Android stopped Sabbaq $kills times. Lock Sabbaq in your recent apps to keep it running."
            else -> return
        }
        // Notifications off: nothing would show, so the nudge is not counted as sent (the next kill tries again) and the
        // administration sees why the driver was never told, once a day.
        val enabled = runCatching { androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled() }.getOrDefault(true)
        if (nudgeReason(enabled) == NUDGE_BLOCKED) {
            if (now - prefs.getLong(KEY_LAST_NUDGE_BLOCKED, 0L) >= 24 * 60 * 60_000L) {
                prefs.edit().putLong(KEY_LAST_NUDGE_BLOCKED, now).apply()
                TelemetryRepository.trace(TelemetryStage.PAUSED, NUDGE_BLOCKED, detail = "k=$kills,p=${if (pending) 1 else 0}", provider = "sabbaq")
            }
            return
        }
        prefs.edit().putLong(KEY_LAST_NUDGE, now).apply()
        app.sabbaq.service.KeeperService.createChannels(ctx)
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
            android.app.PendingIntent.getActivity(ctx, 1093, it, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = androidx.core.app.NotificationCompat.Builder(ctx, app.sabbaq.service.KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(if (ar) "سبّاق توقف في الخلفية" else "Sabbaq was stopped in the background")
            .setContentText(text).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq).setColor(NotificationAccent.NAVY).setAutoCancel(true)
            .apply { if (open != null) setContentIntent(open) }.build()
        ctx.getSystemService(android.app.NotificationManager::class.java)?.notify(1093, notification)
        TelemetryRepository.trace(TelemetryStage.PAUSED, NUDGE_SENT, detail = "k=$kills,p=${if (pending) 1 else 0}", provider = "sabbaq")
    }
}
