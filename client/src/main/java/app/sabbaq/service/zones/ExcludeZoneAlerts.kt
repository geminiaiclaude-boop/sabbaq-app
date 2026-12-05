package app.sabbaq.service.zones

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.engine.zones.ExcludeZoneWatch
import app.sabbaq.service.SabbaqA11yService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Warns the driver when an accepted ride turns out to end inside an exclude zone (the reference's
 * `Mb`, see [ExcludeZoneWatch]): a high-priority notification with an alarm-like sound and
 * vibration, and a 15-second warning card over the ride app, so the ride can be cancelled there.
 */
object ExcludeZoneAlerts {
    private const val CHANNEL_ID = "sabbaq_exclude_zone_alerts"
    const val NOTIFICATION_ID = 7411

    private val watch = ExcludeZoneWatch { System.currentTimeMillis() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var appContext: Context? = null

    /**
     * A tap on this offer was confirmed (or the offer vanished after the tap): keep locating its
     * destination and warn if it lies inside an exclude zone.
     */
    /**
     * At the app's start (audit 28 H-02): after a restart of the process the context came only with the next accept, so a
     * destination accepted before it and placed now by the geocoder warned no one.
     */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Another account on the phone (M-09): the last one's accepted rides warn no one. */
    fun clear(context: Context): Boolean {
        watch.clear()
        return runCatching { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit() }.getOrDefault(false)
    }

    fun onAccepted(context: Context, destination: String?) {
        val dest = destination?.trim().orEmpty()
        if (dest.isEmpty()) return
        val app = context.applicationContext
        appContext = app
        restore(app)
        watch.recordAccepted(dest)
        save(app)
        if (!watch.applies(config())) return
        scope.launch {
            var attempt = 0
            while (true) {
                // With the precision the zone stage judges by; a point the network found was stored, so the cache tells it.
                val known = cached(dest)
                val point = known?.first
                    ?: if (attempt < ExcludeZoneWatch.NETWORK_ATTEMPTS) runCatching { GeocodeWorker.resolveNow(app, dest) }.getOrNull() else null
                val precision = known?.second ?: cached(dest)?.second ?: ExcludeZoneWatch.UNKNOWN_PRECISION_M
                when (val step = watch.attempt(config(), dest, attempt, point, precision, ZoneStore.driverLocation())) {
                    ExcludeZoneWatch.Step.Warn -> { warn(app, dest); return@launch }
                    ExcludeZoneWatch.Step.Done -> return@launch
                    is ExcludeZoneWatch.Step.Retry -> { delay(step.delayMs); attempt++ }
                }
            }
        }
    }

    /** The background geocoder placed [address]: warn if it was accepted lately and lies in an exclude zone. */
    fun onPlaced(address: String, lat: Double, lng: Double) {
        appContext?.let(::restore)
        val app = appContext ?: return
        val precision = cached(address)?.second ?: ExcludeZoneWatch.UNKNOWN_PRECISION_M
        if (watch.onPlaced(config(), address, lat, lng, precision, ZoneStore.driverLocation())) warn(app, address)
    }

    /** The settings the engine runs with: the driver's own plus the administration's shared zones. */
    @Volatile private var restored = false

    /**
     * The process may die before the address is placed; the next one still knows what was accepted. Marked restored
     * only once the list is in, under a lock: the geocoder's thread no longer sees «restored» before it is (audit A2-15).
     */
    private fun restore(context: Context) {
        if (restored) return
        synchronized(this) {
            if (restored) return
            runCatching {
                val text = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACCEPTED, null)
                if (text != null) {
                    val obj = org.json.JSONObject(text)
                    watch.restoreAccepted(obj.keys().asSequence().associateWith { obj.getLong(it) })
                }
            }
            restored = true
        }
    }

    private fun save(context: Context) {
        runCatching {
            val obj = org.json.JSONObject()
            watch.exportAccepted().forEach { (k, v) -> obj.put(k, v) }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ACCEPTED, obj.toString()).apply()
        }
    }

    private const val PREFS = "sabbaq_exclude_watch"
    private const val KEY_ACCEPTED = "accepted"

    private fun config() = app.sabbaq.fleet.FleetRepository.effectiveConfig(Settings.engineConfig)

    /**
     * The destination's place from the cache, only when it is the same name: a guess from a near spelling never sounds an
     * alarm to cancel an accepted ride (audit A2-15; the zone stage treats it as unknown too, rule 1.5).
     */
    /** The cache's exact point for [dest] and its precision in metres, or null. */
    private fun cached(dest: String): Pair<DoubleArray, Double>? {
        val me = ZoneStore.driverLocation() ?: return null
        val cfg = config()
        // The codes first, as the zone stage locates (audit 28 M-09: a Plus Code or a cached national address was asked of
        // the network again).
        app.sabbaq.core.engine.zones.PlusCodes.resolve(me[0], me[1], dest)?.let { return doubleArrayOf(it.lat, it.lng) to it.precisionM }
        app.sabbaq.core.engine.zones.PlusCodes.nationalCode(dest)
            ?.let { ZoneStore.poiIndex()?.nationalCode(it, me[0], me[1]) }?.let { return it to 40.0 }
        val r = ZoneStore.poiIndex()?.resolve(dest, me[0], me[1], cfg.destExcludeProximityMaxKm, cfg.policy.skeletonWords) ?: return null
        return r.point?.takeIf { r.matchType == "exact" }?.let { it to r.precisionM }
    }

    /** The excluded zone (the driver's own first, then the ready places) holding the destination's cached point. */
    private fun zoneOf(destination: String): String? {
        val p = cached(destination)?.first ?: return null
        val cfg = config()
        return (if (cfg.destExcludeZonesEnabled) app.sabbaq.core.engine.zones.ZoneGeo.zoneNameAt(p[0], p[1], cfg.destExcludeZonesJson) else null)
            ?: if (cfg.sharedZonesOn) app.sabbaq.core.engine.zones.ZoneGeo.zoneNameAt(p[0], p[1], cfg.globalDestExcludeZonesJson) else null
    }

    private fun warn(context: Context, destination: String) {
        val ar = LocaleManager.isArabic()
        // The zone named and said aloud (audit 31-08): the driver is in the ride app and may not read the notification.
        val zone = zoneOf(destination)
        val title = if (ar) "⚠️ رحلة داخل منطقة مستثناة" else "⚠️ Ride inside an excluded zone"
        val text = if (ar) "الرحلة المقبولة إلى «$destination» تقع داخل ${zone?.let { "«$it»" } ?: "منطقة استثناء"} — يمكنك إلغاؤها من تطبيق الرحلات."
            else "The accepted ride to \"$destination\" is inside ${zone?.let { "\"$it\"" } ?: "an exclude zone"} — you can cancel it in the ride app."
        runCatching {
            app.sabbaq.voice.VoiceAnnouncer.announce(app.sabbaq.voice.VoiceKind.Problem,
                if (ar) "الرحلة داخل ${zone ?: "منطقة مستثناة"}" else "The ride is inside ${zone ?: "an excluded zone"}")
        }
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
                    if (ar) "تنبيهات المناطق المستثناة" else "Exclude zone alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = if (ar) "تنبيه حين يتبيّن أن رحلة مقبولة تنتهي داخل منطقة تتجنبها." else "Alerts when an accepted ride turns out to be inside an exclude zone"
                    setShowBadge(true)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 600)
                    enableLights(true)
                    setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                })
            }
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .apply { open?.let { setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) } }
                // One tap adds this destination's words to the avoided names, so the next such offer is refused by name; not
                // offered while the driver's word list is the «go to» one (it would switch their include rule off).
                .apply { if (AvoidDestinationReceiver.fits(config())) addAction(0, if (ar) "تجنّب هذه الوجهة" else "Avoid this destination", PendingIntent.getBroadcast(context, NOTIFICATION_ID,
                    Intent(context, AvoidDestinationReceiver::class.java).putExtra(AvoidDestinationReceiver.EXTRA_DEST, destination),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) }
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        }
        SabbaqA11yService.instance?.showExcludeZoneWarning(title, text)
    }
}
