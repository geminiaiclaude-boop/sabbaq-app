package app.sabbaq.roadalerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.service.zones.ZoneStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One road alert as the server sends it (0149). */
data class RoadAlert(
    val id: String, val category: String, val lat: Double, val lng: Double, val placeName: String?, val note: String?,
    val stillThere: Int, val gone: Int, val status: String, val createdAt: String, val expiresAt: String,
    val mine: Boolean, val myVote: String?,
    /** Placed by the administration for the city (0219); older servers send nothing and it is a driver's. */
    val byAdmin: Boolean = false,
) {
    val active: Boolean get() = status == "active"
}

/**
 * Road alerts between drivers (audit 31-10, as the reference app: police and checkpoints, «still there» / «gone», each
 * driver's own alert distance; beyond it, only the driver's city is woken). Off until the driver turns it on and picks
 * a distance. A new report from the city wakes the phone (push «road_alert»); it is fetched and, once per report, the
 * driver is told when it lies within their distance. Nothing here touches the accept engine.
 */
object RoadAlerts {
    const val CHANNEL_ID = "sabbaq_road_alerts"
    private const val NOTIFICATION_ID = 7412
    private const val PREFS = "sabbaq_road_alerts"
    private const val KEY_ALERTED = "alerted"
    private const val MAX_REMEMBERED = 200
    /** The distances the driver picks from, as the reference's radius choice. */
    val DISTANCES_KM = listOf(1, 3, 5, 10, 20)

    private val json = Json { ignoreUnknownKeys = true }
    private val _nearby = MutableStateFlow<List<RoadAlert>>(emptyList())
    val nearby: StateFlow<List<RoadAlert>> = _nearby
    private val _mine = MutableStateFlow<List<RoadAlert>>(emptyList())
    val mine: StateFlow<List<RoadAlert>> = _mine

    fun city(context: Context): String? = MapPackStore.currentCity(context.applicationContext)?.id

    /** Turns alerts on (with the chosen distance) or off, on the server first; false when the server refused. */
    suspend fun setOn(context: Context, on: Boolean, distanceKm: Int = Settings.roadAlertsDistanceKm): Boolean {
        val city = city(context)
        if (on && city == null) return false
        // The server may keep the earlier city (a change within the hour): «ok» is its answer, not the call's success.
        val ok = SupabaseClient.rpcRaw("road_alerts_listen", buildJsonObject { put("p_city", city ?: ""); put("p_on", on) }).getOrNull()
            ?.let { body -> runCatching { ((json.parseToJsonElement(body) as JsonObject)["ok"] as? JsonPrimitive)?.content == "true" }.getOrDefault(false) } == true
        if (ok) { Settings.roadAlertsOn = on; if (on) Settings.roadAlertsDistanceKm = distanceKm }
        return ok
    }

    /** With each fleet refresh: the city the phone is in now, so a driver who moved city hears that city's reports. */
    suspend fun relisten(context: Context) {
        if (Settings.roadAlertsOn) setOn(context, true)
    }

    /** Fetches the city's active reports; [alert] tells the driver of new ones within their distance (the push path). */
    suspend fun refresh(context: Context, alert: Boolean) {
        if (!Settings.roadAlertsOn) return
        val city = city(context) ?: return
        val body = SupabaseClient.rpcRaw("list_active_road_alerts", buildJsonObject { put("p_city", city) }).getOrNull() ?: return
        val list = parse(body)
        val here = ZoneStore.driverLocation()
        _nearby.value = here?.let { h -> list.sortedBy { ZoneGeo.haversineKm(h[0], h[1], it.lat, it.lng) } } ?: list
        if (alert && here != null) tellNew(context.applicationContext, list, here)
    }

    suspend fun loadMine() {
        SupabaseClient.rpcRaw("list_my_road_alerts").getOrNull()?.let { _mine.value = parse(it) }
    }

    suspend fun create(context: Context, category: String, placeName: String?, note: String?): Boolean {
        val city = city(context) ?: return false
        val here = app.sabbaq.service.zones.CityIndexStore.freshLocation(context) ?: ZoneStore.driverLocation() ?: return false
        val ok = SupabaseClient.rpcRaw("create_road_alert", buildJsonObject {
            put("p_category", category); put("p_lat", here[0]); put("p_lng", here[1])
            put("p_place_name", placeName?.trim()?.take(80).orEmpty()); put("p_note", note?.trim()?.take(140).orEmpty()); put("p_city", city)
        }).isSuccess
        if (ok) { loadMine(); refresh(context, alert = false) }
        return ok
    }

    suspend fun vote(context: Context, id: String, vote: String): Boolean {
        val ok = SupabaseClient.rpcRaw("vote_road_alert", buildJsonObject { put("p_id", id); put("p_vote", vote) }).isSuccess
        if (ok) refresh(context, alert = false)
        return ok
    }

    suspend fun delete(id: String): Boolean {
        val ok = SupabaseClient.rpcRaw("delete_my_road_alert", buildJsonObject { put("p_id", id) }).isSuccess
        if (ok) loadMine()
        return ok
    }

    internal fun parse(body: String): List<RoadAlert> = runCatching {
        (json.parseToJsonElement(body) as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun d(k: String) = (o[k] as? JsonPrimitive)?.content?.toDoubleOrNull()
            fun i(k: String) = (o[k] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
            RoadAlert(s("id") ?: return@mapNotNull null, s("category") ?: return@mapNotNull null, d("lat") ?: return@mapNotNull null,
                d("lng") ?: return@mapNotNull null, s("place_name"), s("note"), i("still_there_count"), i("gone_count"),
                s("status") ?: "active", s("created_at").orEmpty(), s("expires_at").orEmpty(),
                (o["mine"] as? JsonPrimitive)?.content == "true", s("my_vote"), (o["by_admin"] as? JsonPrimitive)?.content == "true")
        }
    }.getOrDefault(emptyList())

    /** Once per report: a notification and the voice, for an active report of another driver within the distance. */
    private fun tellNew(context: Context, list: List<RoadAlert>, here: DoubleArray) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val told = prefs.getStringSet(KEY_ALERTED, emptySet()).orEmpty().toMutableSet()
        val within = list.filter { it.active && !it.mine && it.id !in told &&
            ZoneGeo.haversineKm(here[0], here[1], it.lat, it.lng) <= Settings.roadAlertsDistanceKm }
        if (within.isEmpty()) return
        val nearest = within.minBy { ZoneGeo.haversineKm(here[0], here[1], it.lat, it.lng) }
        val km = ZoneGeo.haversineKm(here[0], here[1], nearest.lat, nearest.lng)
        val ar = LocaleManager.isArabic()
        val kind = label(nearest.category, ar)
        val dist = if (km < 1.0) (if (ar) "${(km * 1000).toInt()} م" else "${(km * 1000).toInt()} m") else (if (ar) "${"%.1f".format(km)} كم" else "${"%.1f".format(km)} km")
        // The administration's alert says it is the administration's (0219).
        val title = (if (ar) "تنبيه طريق: $kind" else "Road alert: $kind") + if (nearest.byAdmin) (if (ar) " (من الإدارة)" else " (from the administration)") else ""
        val text = listOfNotNull(nearest.placeName, if (ar) "على بعد $dist" else "$dist away").joinToString(" · ")
        notify(context, title, text)
        runCatching { app.sabbaq.voice.VoiceAnnouncer.announce(app.sabbaq.voice.VoiceKind.Problem, if (ar) "$kind على بعد $dist" else "$kind, $dist away") }
        told += within.map { it.id }
        prefs.edit().putStringSet(KEY_ALERTED, told.toList().takeLast(MAX_REMEMBERED).toSet()).apply()
    }

    fun label(category: String, ar: Boolean): String = when (category) {
        "police" -> if (ar) "شرطة" else "Police"
        else -> if (ar) "حاجز مروري" else "Traffic checkpoint"
    }

    private fun notify(context: Context, title: String, text: String) = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
        val ar = LocaleManager.isArabic()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, if (ar) "تنبيهات الطريق" else "Road alerts",
                NotificationManager.IMPORTANCE_HIGH).apply { description = if (ar) "بلاغات السائقين القريبة منك" else "Drivers' reports near you" })
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title).setContentText(text)
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
            .apply { open?.let { setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) } }
            .build())
    }
}
