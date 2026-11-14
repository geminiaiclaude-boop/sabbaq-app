package app.sabbaq.service.zones

import app.sabbaq.fleet.EnginePolicyRepository
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.sabbaq.BuildConfig
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.zones.PoiIndex
import app.sabbaq.core.engine.zones.ZoneEnvironment
import app.sabbaq.core.engine.zones.ZoneName
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The device half of the reference engine's zones: the driver's last position, the address → point cache
 * (`address_poi_cache`), the geocoding queue (`pending_addresses`, 150 entries) and the worker
 * that fills the cache from Sabbaq's server (shared answers, Google behind it), then
 * OpenStreetMap Nominatim, then Android's geocoder.
 */
object ZoneStore : ZoneEnvironment {
    private const val PREFS = "sabbaq_zones"
    private const val KEY_LAT = "driver_lat"
    private const val KEY_LNG = "driver_lng"
    private const val KEY_FIX_AT = "driver_fix_at"
    private const val KEY_PENDING = "pending_addresses"
    private const val KEY_FAILS = "pending_fail_counts"
    private const val KEY_CORRIDOR = "corridor_warm_signature"
    private const val KEY_NAMES_PENDING = "zones_names_pending"
    private const val MAX_NAMES_PENDING = 20
    private const val CACHE_FILE = "address_poi_cache.json"
    private const val MAX_PENDING = 150
    private const val MAX_CACHE_KEYS = 4000
    private const val MAX_FAILS = 3
    private const val MAX_WARM_POINTS = 40

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var cacheFile: File? = null
    @Volatile private var cacheRoot: JsonObject = JsonObject(emptyMap())
    @Volatile private var index: PoiIndex? = null
    @Volatile private var appContext: Context? = null
    /** Addresses already queued this session: the decision asks again on every frame of the same offer. */
    private val recentRequests = LinkedHashSet<String>()
    private val loaded = java.util.concurrent.CountDownLatch(1)

    /** Writers merge into the loaded cache, never into the empty one the app starts with. */
    private fun awaitLoaded() { runCatching { loaded.await(10, java.util.concurrent.TimeUnit.SECONDS) } }

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cacheFile = File(app.filesDir, CACHE_FILE)
        Thread({
            try {
                runCatching {
                    val text = cacheFile?.takeIf { it.exists() }?.readText()
                    if (!text.isNullOrBlank()) {
                        val parsed = json.parseToJsonElement(text).jsonObject
                        // Writers wait for this outside the lock, so the lock is free; what a writer stored after
                        // its wait ran out stays (it wins over the disk copy).
                        synchronized(lock) {
                            val merged = CacheMerge.loaded(parsed, cacheRoot, MAX_CACHE_KEYS)
                            cacheRoot = merged
                            index = PoiIndex(merged)
                        }
                    }
                }
            } finally {
                loaded.countDown()
            }
        }, "sabbaq-zone-cache").apply { isDaemon = true }.start()
    }

    /** The last saved position, however old, as the reference engine uses `driver_lat/lng` (see [fixAgeMs]). */
    override fun driverLocation(): DoubleArray? {
        val p = prefs ?: return null
        if (p.getLong(KEY_FIX_AT, 0L) == 0L) return null
        val lat = java.lang.Double.longBitsToDouble(p.getLong(KEY_LAT, 0L))
        val lng = java.lang.Double.longBitsToDouble(p.getLong(KEY_LNG, 0L))
        return if (lat == 0.0 && lng == 0.0) null else doubleArrayOf(lat, lng)
    }

    /** Age of the saved position, or null when none was ever saved. */
    fun fixAgeMs(): Long? = prefs?.getLong(KEY_FIX_AT, 0L)?.takeIf { it > 0L }?.let { System.currentTimeMillis() - it }

    fun saveDriverLocation(lat: Double, lng: Double) {
        prefs?.edit()
            ?.putLong(KEY_LAT, java.lang.Double.doubleToRawLongBits(lat))
            ?.putLong(KEY_LNG, java.lang.Double.doubleToRawLongBits(lng))
            ?.putLong(KEY_FIX_AT, System.currentTimeMillis())
            ?.apply()
    }

    /** Corners of zones whose street names are not fetched in full yet ([ZoneCacheWarm.cornersKey]). */
    fun namesPending(): Set<String> = prefs?.getStringSet(KEY_NAMES_PENDING, emptySet())?.toSet() ?: emptySet()

    @Synchronized fun setNamesPending(key: String, pending: Boolean) {
        val p = prefs ?: return
        val next = namesPending().toMutableSet()
        if (pending) next += key else next -= key
        p.edit().putStringSet(KEY_NAMES_PENDING, next.take(MAX_NAMES_PENDING).toSet()).apply()
    }

    /** The zones and 2 km cell the road to the destination zones was last warmed for. */
    fun corridorSignature(): String? = prefs?.getString(KEY_CORRIDOR, null)

    fun saveCorridorSignature(signature: String) {
        prefs?.edit()?.putString(KEY_CORRIDOR, signature)?.apply()
    }

    override fun poiIndex(): PoiIndex? = index

    override fun nowMs(): Long = System.currentTimeMillis()

    /** `b9.callback`: queue once, drop the oldest beyond 150, wake the worker. */
    override fun requestGeocode(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val p = prefs ?: return
        synchronized(lock) {
            if (!recentRequests.add(clean)) return
            if (recentRequests.size > MAX_PENDING * 2) recentRequests.remove(recentRequests.first())
            val list = pending(p)
            if (clean in list) return
            if (cacheKey(clean) in cacheRoot) return
            list += clean
            while (list.size > MAX_PENDING) list.removeAt(0)
            p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString()).apply()
        }
        appContext?.let { GeocodeWorker.kick(it) }
    }

    fun pendingCount(): Int = prefs?.let { synchronized(lock) { pending(it).size } } ?: 0

    fun cachedCount(): Int = cacheRoot.size

    internal fun takeNext(): String? = prefs?.let { synchronized(lock) { pending(it).firstOrNull() } }

    /** The address exists nowhere (Sabbaq's server asked Google): remembered as empty, never asked again. */
    internal fun finishNotFound(text: String) {
        val p = prefs ?: return
        awaitLoaded()
        synchronized(lock) {
            val list = pending(p)
            list.remove(text)
            store(text, emptyList())
            p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString()).apply()
        }
    }

    /** Folded cache key the server shares with every driver. */
    internal fun sharedKey(text: String): String = cacheKey(text)

    /** Removes [text] from the queue; on failure it goes to the back until it failed three times. */
    internal fun finish(text: String, points: List<DoubleArray>) {
        val p = prefs ?: return
        if (points.isNotEmpty()) awaitLoaded()
        synchronized(lock) {
            val list = pending(p)
            list.remove(text)
            val fails = runCatching { json.parseToJsonElement(p.getString(KEY_FAILS, "{}")!!).jsonObject.toMutableMap() }
                .getOrDefault(mutableMapOf())
            if (points.isEmpty()) {
                recentRequests.remove(text)
                val n = (fails[text]?.jsonPrimitive?.content?.toIntOrNull() ?: 0) + 1
                if (n < MAX_FAILS) { list += text; fails[text] = JsonPrimitive(n) } else fails.remove(text)
            } else {
                fails.remove(text)
                store(text, points)
            }
            p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString())
                .putString(KEY_FAILS, JsonObject(fails).toString()).apply()
        }
        points.firstOrNull()?.let { ExcludeZoneAlerts.onPlaced(text, it[0], it[1]) }
    }

    /** Stores an address placed outside the queue (the post-accept check's own lookup). */
    internal fun remember(text: String, points: List<DoubleArray>) {
        if (points.isEmpty()) return
        awaitLoaded()
        synchronized(lock) { store(text, points) }
    }

    /** The cache as stored (folded key → points, and the display name for warmed entries). */
    fun cache(): JsonObject = cacheRoot

    /**
     * Stores the names a zone warming found (`ZH.callback`): new keys only, written once, each
     * with its display name, points (up to [MAX_WARM_POINTS]) and source.
     */
    internal fun addWarmed(entries: Map<String, ZoneName>, source: String) {
        awaitLoaded()
        if (entries.isEmpty()) return
        synchronized(lock) {
            val map = LinkedHashMap(cacheRoot)
            for ((key, n) in entries) {
                if (key in map) continue
                map[key] = buildJsonObject {
                    put("name", n.name)
                    put("source", source)
                    put("points", buildJsonArray {
                        n.points.take(MAX_WARM_POINTS).forEach { add(buildJsonObject { put("lat", it[0]); put("lng", it[1]) }) }
                    })
                }
            }
            while (map.size > MAX_CACHE_KEYS) map.remove(map.keys.first())
            write(JsonObject(map))
        }
    }

    /** Called under [lock], after [awaitLoaded] was waited for outside it: the loader needs the lock to publish. */
    private fun store(text: String, points: List<DoubleArray>) {
        val value = buildJsonObject {
            put("points", buildJsonArray {
                points.take(5).forEach { add(buildJsonObject { put("lat", it[0]); put("lng", it[1]) }) }
            })
        }
        val map = LinkedHashMap(cacheRoot)
        map[cacheKey(text)] = value
        while (map.size > MAX_CACHE_KEYS) map.remove(map.keys.first())
        write(JsonObject(map))
    }

    /** Publishes [root] at once; the file is written on its own thread, the newest copy only (the caller may be the accessibility thread). */
    private fun write(root: JsonObject) {
        cacheRoot = root
        index = PoiIndex(root)
        diskWriter.submit(root)
    }

    private val diskExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-zone-cache-write").apply { isDaemon = true } }
    private val diskWriter = LatestWriter<JsonObject>({ diskExecutor.execute(it) }) { root ->
        runCatching {
            val file = cacheFile ?: return@runCatching
            val tmp = File(file.parentFile, "$CACHE_FILE.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    /** National short addresses are stored lower-cased; every other address by its folded text. */
    private fun cacheKey(text: String): String =
        if (NATIONAL.matches(text)) text.lowercase() else DecisionEngine.fold(text)

    private fun pending(p: SharedPreferences): MutableList<String> = runCatching {
        json.parseToJsonElement(p.getString(KEY_PENDING, "[]")!!).jsonArray.map { it.jsonPrimitive.content }.toMutableList()
    }.getOrDefault(mutableListOf())

    private val NATIONAL = Regex("[A-Za-z]{4}[0-9]{4}")
}

/**
 * Geocodes the queue one address at a time, at most one request a second (the Nominatim
 * usage policy), biased to Saudi Arabia, Jordan and the driver's region. Only the offer's
 * address and a coarse box (position rounded to 0.5°, ±1°) leave the device, never the fix itself.
 */
object GeocodeWorker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    fun kick(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            while (isActive) {
                val text = ZoneStore.takeNext() ?: break
                val near = ZoneStore.driverLocation()
                // Sabbaq's server first: one shared answer for every driver, Google behind it (the policy may reorder or drop it).
                if ("server" in EnginePolicyRepository.policy().zones.geocodeOrder) {
                    when (val server = runCatching { SupabaseClient.geocodeResolve(ZoneStore.sharedKey(text), text, near) }
                        .getOrDefault(SupabaseClient.GeocodeAnswer.Unavailable)) {
                        is SupabaseClient.GeocodeAnswer.Found -> { ZoneStore.finish(text, server.points); continue }
                        SupabaseClient.GeocodeAnswer.NotFound -> { ZoneStore.finishNotFound(text); continue }
                        SupabaseClient.GeocodeAnswer.Unavailable -> Unit
                    }
                }
                ZoneStore.finish(text, freeLookup(app, text, near))
                delay(1_100L)
            }
        }
    }

    /**
     * The zone editor's place search: up to five named results near the driver, from the phone's
     * geocoder and then OpenStreetMap. Only the typed text and a coarse box leave the phone.
     */
    suspend fun searchPlaces(context: Context, text: String): List<Pair<String, DoubleArray>> = withContext(Dispatchers.IO) {
        val near = ZoneStore.driverLocation()
        val local = CityIndexStore.suggestLocal(text, 5).map { it.name to it.points[0] }
        (local + runCatching { androidPlaces(context.applicationContext, text, near) }.getOrDefault(emptyList())
            .ifEmpty { CityIndexStore.suggestRemote(text, 5).map { it.name to it.points[0] } }
            .ifEmpty { runCatching { nominatimPlaces(text, near) }.getOrDefault(emptyList()) })
            .distinctBy { it.first }.take(8)
    }

    /**
     * Free placement when Sabbaq's server cannot answer, closing as much of the gap to paid Google
     * as free services allow: the phone's own geocoder first (Google's on most phones, free), then
     * Photon (OpenStreetMap with typo-tolerant matching), then Nominatim; answers outside the
     * driver's region (±1°) are dropped so a same-named street in another city never wins.
     */
    private suspend fun freeLookup(context: Context, text: String, near: DoubleArray?): List<DoubleArray> {
        val rules = EnginePolicyRepository.policy().zones
        fun local(points: List<DoubleArray>) = if (near == null) points
            else points.filter { kotlin.math.abs(it[0] - near[0]) <= rules.regionDeg && kotlin.math.abs(it[1] - near[1]) <= rules.regionDeg }
        // The free sources in the policy's order (schema 5); the built-in order is the phone's geocoder, Photon, Nominatim.
        for (source in rules.geocodeOrder) {
            val found = when (source) {
                "phone" -> local(runCatching { androidGeocoder(context, text, near) }.getOrDefault(emptyList()))
                "photon" -> local(CityIndexStore.suggestRemote(text, 3).flatMap { it.points.take(1) })
                "nominatim" -> local(runCatching { nominatim(text, near) }.getOrDefault(emptyList()))
                else -> emptyList()
            }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    /** A name for a drawn zone from its centre («اقترح الاسم من الخريطة»): district, else locality. */
    @Suppress("DEPRECATION")
    suspend fun placeName(context: Context, lat: Double, lng: Double): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (!Geocoder.isPresent()) return@runCatching null
            Geocoder(context.applicationContext).getFromLocation(lat, lng, 1)?.firstOrNull()?.let { a ->
                listOf(a.subLocality, a.locality, a.subAdminArea, a.thoroughfare).firstOrNull { !it.isNullOrBlank() }
            }
        }.getOrNull() ?: runCatching { nominatimReverse(lat, lng) }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun androidPlaces(context: Context, text: String, near: DoubleArray?): List<Pair<String, DoubleArray>> {
        if (!Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(context)
        val found = if (near != null) {
            val lat = Math.round(near[0] * 2.0) / 2.0
            val lng = Math.round(near[1] * 2.0) / 2.0
            geocoder.getFromLocationName(text, 5, lat - 1.0, lng - 1.0, lat + 1.0, lng + 1.0)
        } else geocoder.getFromLocationName(text, 5)
        return found.orEmpty().map { a ->
            (a.getAddressLine(0) ?: listOfNotNull(a.featureName, a.locality).joinToString("، ")) to doubleArrayOf(a.latitude, a.longitude)
        }
    }

    private fun nominatimPlaces(text: String, near: DoubleArray?): List<Pair<String, DoubleArray>> =
        nominatimJson(text, near).mapNotNull { o ->
            val lat = o["lat"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val lng = o["lon"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val name = o["display_name"]?.jsonPrimitive?.content.orEmpty()
            if (lat == null || lng == null) null else name to doubleArrayOf(lat, lng)
        }

    private fun nominatimReverse(lat: Double, lng: Double): String? {
        val conn = URL("https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lng&format=jsonv2&zoom=14&accept-language=ar,en")
            .openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("User-Agent", "SabbaqDriver/${BuildConfig.VERSION_NAME} (Android)")
            if (conn.responseCode != 200) return null
            val o = Json.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() }) as? JsonObject ?: return null
            val address = o["address"] as? JsonObject
            listOf("suburb", "neighbourhood", "quarter", "city_district", "town", "city")
                .firstNotNullOfOrNull { k -> address?.get(k)?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } }
                ?: o["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * One immediate lookup for the post-accept exclude check (the reference's online step):
     * Sabbaq's server, then OpenStreetMap, then the phone's geocoder; the answer is cached.
     */
    suspend fun resolveNow(context: Context, text: String): DoubleArray? = withContext(Dispatchers.IO) {
        val near = ZoneStore.driverLocation()
        val server = runCatching { SupabaseClient.geocodeResolve(ZoneStore.sharedKey(text), text, near) }
            .getOrDefault(SupabaseClient.GeocodeAnswer.Unavailable)
        val points = when (server) {
            is SupabaseClient.GeocodeAnswer.Found -> server.points
            SupabaseClient.GeocodeAnswer.NotFound -> emptyList()
            SupabaseClient.GeocodeAnswer.Unavailable -> freeLookup(context.applicationContext, text, near)
        }
        ZoneStore.remember(text, points)
        points.firstOrNull()
    }

    private fun nominatim(text: String, near: DoubleArray?): List<DoubleArray> =
        nominatimJson(text, near).mapNotNull { o ->
            val lat = o["lat"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val lng = o["lon"]?.jsonPrimitive?.content?.toDoubleOrNull()
            if (lat == null || lng == null) null else doubleArrayOf(lat, lng)
        }

    private fun nominatimJson(text: String, near: DoubleArray?): List<JsonObject> {
        val q = URLEncoder.encode(text, "UTF-8")
        val box = near?.let {
            val lat = Math.round(it[0] * 2.0) / 2.0
            val lng = Math.round(it[1] * 2.0) / 2.0
            "&viewbox=${lng - 1.0},${lat + 1.0},${lng + 1.0},${lat - 1.0}"
        }.orEmpty()
        val url = URL("https://nominatim.openstreetmap.org/search?q=$q&format=jsonv2&limit=5&countrycodes=sa,jo&accept-language=ar,en$box")
        val conn = url.openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("User-Agent", "SabbaqDriver/${BuildConfig.VERSION_NAME} (Android)")
            if (conn.responseCode != 200) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            Json.parseToJsonElement(body).jsonArray.mapNotNull { it as? JsonObject }
        } finally {
            conn.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun androidGeocoder(context: Context, text: String, near: DoubleArray?): List<DoubleArray> {
        if (!Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(context)
        val found = if (near != null) {
            val lat = Math.round(near[0] * 2.0) / 2.0
            val lng = Math.round(near[1] * 2.0) / 2.0
            geocoder.getFromLocationName(text, 5, lat - 1.0, lng - 1.0, lat + 1.0, lng + 1.0)
        } else geocoder.getFromLocationName(text, 5)
        return found.orEmpty().map { doubleArrayOf(it.latitude, it.longitude) }
    }
}

/** How the address cache read from disk joins what was stored before the read finished. */
internal object CacheMerge {
    /** [disk] then [memory] (memory wins on a shared key), the oldest keys dropped beyond [max]. */
    fun loaded(disk: JsonObject, memory: JsonObject, max: Int): JsonObject {
        if (memory.isEmpty()) return disk
        val map = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(disk)
        for ((k, v) in memory) { map.remove(k); map[k] = v }
        while (map.size > max) map.remove(map.keys.first())
        return JsonObject(map)
    }
}

/**
 * Hands the newest value to [write] on [run]'s thread; values submitted while a write waits replace it, so a burst of
 * stores writes the file once, with the last copy.
 */
internal class LatestWriter<T : Any>(private val run: (Runnable) -> Unit, private val write: (T) -> Unit) {
    private val next = java.util.concurrent.atomic.AtomicReference<T?>(null)

    fun submit(value: T) {
        if (next.getAndSet(value) != null) return
        runCatching { run(Runnable { next.getAndSet(null)?.let(write) }) }.onFailure { next.set(null) }
    }
}

/**
 * Keeps the driver's position fresh while a geographic rule is on (the reference engine's `driver_lat/lng`):
 * network and GPS updates every 15 s or 50 m. Needs the location permission; without it the
 * zone stage sees no position and treats the driver as unknown.
 */
class DriverLocationTracker(private val context: Context) : LocationListener {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    @Volatile private var running = false

    fun update(config: EngineConfig) {
        if (config.zoneStageOn && hasPermission(context)) start() else stop()
    }

    @SuppressLint("MissingPermission")
    private fun start() {
        if (running) return
        val m = manager ?: return
        if (!hasPermission(context)) return
        running = true
        // Registered whether the provider is on or not: one switched off when the service connected (location off in
        // the quick settings) delivers as soon as the driver turns it on, instead of never.
        val all = runCatching { m.allProviders }.getOrDefault(emptyList()).orEmpty()
        for (provider in providersToWatch(all)) {
            runCatching { m.requestLocationUpdates(provider, 15_000L, 50f, this, Looper.getMainLooper()) }
            runCatching { m.getLastKnownLocation(provider)?.let(::onLocationChanged) }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { manager?.removeUpdates(this) }
    }

    override fun onLocationChanged(location: Location) {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
        if (ageMs > 30 * 60_000L) return
        ZoneStore.saveDriverLocation(location.latitude, location.longitude)
        // The driver's city is downloaded ahead of the zone editor and of the offers naming it.
        CityIndexStore.ensure(context)
        app.sabbaq.service.maps.MapPackStore.ensure(context)
        // Zones whose names failed earlier (no connection, busy map servers) are tried again.
        ZoneWarmer.retryPending()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit
    @SuppressLint("MissingPermission")
    override fun onProviderEnabled(provider: String) {
        if (!running || !hasPermission(context)) return
        runCatching { manager?.getLastKnownLocation(provider)?.let(::onLocationChanged) }
    }
    override fun onProviderDisabled(provider: String) = Unit

    companion object {
        /** The providers the tracker listens to, among those the phone has, enabled or not. */
        fun providersToWatch(available: List<String>): List<String> =
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER).filter { it in available }

        fun hasPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
}
