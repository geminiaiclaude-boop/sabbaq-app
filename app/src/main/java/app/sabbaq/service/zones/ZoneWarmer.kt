package app.sabbaq.service.zones

import app.sabbaq.BuildConfig
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.zones.ZoneCacheWarm
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.core.engine.zones.ZoneName
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Fills the place cache with the names inside a zone before it is switched on (the reference's
 * `ZH.resolver`): OpenStreetMap's named streets and places inside the polygon first; when it
 * names nothing, up to 24 grid points inside the zone reverse geocoded (60 calls at most, 1.1 s
 * apart as OpenStreetMap asks). Only the zone's corners leave the phone, never the driver's position.
 */
object ZoneWarmer {
    /** Outcome of one warming: [ok] false when it could not run; [names] the cached names now inside the zone. */
    /** [complete]: the map servers answered; a warming they did not answer is retried. */
    data class Result(val ok: Boolean, val added: Int, val names: Int, val complete: Boolean = true)

    private val lock = Mutex()

    /** A zone the driver just saved is waiting: the background road warm-up gives way to it. */
    // Atomic: two zones saved together raced the volatile «++»/«--» and could leave it above zero for good, which
    // stopped the road warm-up forever.
    private val zonesWaiting = java.util.concurrent.atomic.AtomicInteger(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val WAIT_MS = 90_000L

    /**
     * Runs [warm] in the app's own scope, so the cache still fills when the screen that asked is
     * closed; the zone then stays waiting and its next «تكييش وتفعيل» finds the names at once.
     */
    fun warmAsync(polygon: List<DoubleArray>): Deferred<Result> = scope.async { warm(polygon) }

    /**
     * [warm], then again after each of [ZoneCacheWarm.RETRY_DELAYS_MS] while the map servers did not
     * answer, so a first failure never leaves a zone without its names. A zone still incomplete stays
     * remembered and is retried after the app restarts ([retryPending]). [onEach] sees every attempt.
     */
    fun warmUntilDone(polygon: List<DoubleArray>, onEach: (Result) -> Unit = {}): Job = scope.launch {
        val key = ZoneCacheWarm.cornersKey(polygon)
        ZoneStore.setNamesPending(key, true)
        var r = warm(polygon)
        onEach(r)
        for (wait in ZoneCacheWarm.RETRY_DELAYS_MS) {
            if (ZoneCacheWarm.warmDone(r.ok, r.complete)) break
            delay(wait)
            r = warm(polygon)
            onEach(r)
        }
        if (ZoneCacheWarm.warmDone(r.ok, r.complete)) ZoneStore.setNamesPending(key, false)
    }

    @Volatile private var lastPendingRetry = 0L

    /** Zones left incomplete before, warmed again at most every 30 minutes (called on each location fix). */
    fun retryPending() {
        val now = System.currentTimeMillis()
        if (now - lastPendingRetry < 30 * 60_000L) return
        lastPendingRetry = now
        for (key in ZoneStore.namesPending()) {
            val polygon = ZoneCacheWarm.parseCornersKey(key)
            if (polygon == null) ZoneStore.setNamesPending(key, false) else warmUntilDone(polygon)
        }
    }

    suspend fun warm(polygon: List<DoubleArray>): Result = withContext(Dispatchers.IO) {
        if (polygon.size < 3) return@withContext Result(false, 0, 0)
        // One warming at a time; a second waits up to 90 s as the reference's tryLock does.
        zonesWaiting.incrementAndGet()
        val locked = try {
            withTimeoutOrNull(WAIT_MS) { lock.lock(); true }
        } finally {
            zonesWaiting.decrementAndGet()
        } ?: return@withContext Result(false, 0, 0)
        try {
            // The city's own names file first: instant and offline (owner, 2026-11-11: preparing a zone was slow and
            // failed when the public map servers did not answer). The servers stay the fallback outside a city's file.
            val local = CityIndexStore.localNames(polygon)
            val found = local ?: runCatching { overpass(polygon) }.getOrNull()
            var added = 0
            val osm = ZoneCacheWarm.newEntries(found.orEmpty(), ZoneStore.cache().keys)
            ZoneStore.addWarmed(osm, if (local != null) "warm_city_names" else "warm_osm")
            added += osm.size
            // `ZH.provider`: Google Places around each grid point, only when the administration
            // switched it on (the server answers "disabled" otherwise and the step stops at once).
            var calls = 1
            val radius = ZoneCacheWarm.placesRadius(polygon)
            for (p in ZoneCacheWarm.grid(polygon)) {
                if (calls >= ZoneCacheWarm.MAX_CALLS) break
                val places = SupabaseClient.zonePlaces(p[0], p[1], radius) ?: break
                calls++
                val inside = places.filter { ZoneCacheWarm.inside(it.points[0][0], it.points[0][1], polygon) }
                val entries = ZoneCacheWarm.newEntries(inside, ZoneStore.cache().keys)
                ZoneStore.addWarmed(entries, "warm_places")
                added += entries.size
                delay(200L)
            }
            // Street by street only when no list of names covered the zone at all (names already cached count).
            if (found.isNullOrEmpty()) {
                for (p in ZoneCacheWarm.grid(polygon)) {
                    if (calls >= ZoneCacheWarm.MAX_CALLS) break
                    calls++
                    val names = runCatching { reverseRoads(p[0], p[1]) }.getOrDefault(emptyList())
                    val entries = ZoneCacheWarm.newEntries(names.map { ZoneName(it, listOf(p)) }, ZoneStore.cache().keys)
                    ZoneStore.addWarmed(entries, "warm_nominatim")
                    added += entries.size
                    delay(1_100L)
                }
            }
            Result(true, added, ZoneCacheWarm.namesInside(ZoneStore.cache(), polygon).size, complete = found != null)
        } finally {
            if (locked) lock.unlock()
        }
    }

    /**
     * `ZH.parser`: the named streets and places on the straight road from the driver to each
     * active destination zone («على الطريق»), in squares of the corridor's half width, 60 squares
     * at most, 1.2 s apart. Runs again only when the zones change or the driver leaves the 2 km
     * cell; skipped while another warming runs. Only the squares' corners leave the phone.
     */
    suspend fun warmCorridor(config: EngineConfig, driver: DoubleArray?, force: Boolean = false): Int = withContext(Dispatchers.IO) {
        val zonesJson = config.destZonesJson
        val zones = ZoneGeo.polygons(zonesJson)
        if (zones.isEmpty() || driver == null) return@withContext 0
        val signature = ZoneCacheWarm.corridorSignature(zonesJson, driver[0], driver[1])
        if (!force && ZoneStore.corridorSignature() == signature) return@withContext 0
        if (!lock.tryLock()) return@withContext 0
        try {
            val half = config.corridorHalfWidthKm
            val step = ZoneCacheWarm.corridorStepKm(half)
            var added = 0
            var calls = 0
            for (z in zones) {
                val corners = List(z.lats.size) { doubleArrayOf(z.lats[it], z.lngs[it]) }
                val c = ZoneCacheWarm.centroid(corners)
                for (p in ZoneCacheWarm.corridorPoints(driver[0], driver[1], c[0], c[1], zonesJson, step)) {
                    if (calls >= ZoneCacheWarm.MAX_CALLS || zonesWaiting.get() > 0) break
                    calls++
                    val square = ZoneCacheWarm.box(p[0], p[1], half)
                    val found = runCatching { overpass(square) }.getOrNull().orEmpty()
                    val entries = ZoneCacheWarm.newEntries(found, ZoneStore.cache().keys)
                    ZoneStore.addWarmed(entries, "warm_corridor_osm")
                    added += entries.size
                    delay(1_200L)
                }
                if (calls >= ZoneCacheWarm.MAX_CALLS || zonesWaiting.get() > 0) break
            }
            // Cut short for a saved zone: not marked done, so the next pass covers the rest.
            if (zonesWaiting.get() == 0) ZoneStore.saveCorridorSignature(signature)
            added
        } finally {
            lock.unlock()
        }
    }

    /**
     * The reference service's loop: every 90 s while the engine runs with destination zones and
     * «على الطريق» on, [warmCorridor] (which does nothing when nothing changed).
     */
    fun corridorLoop(config: () -> EngineConfig, running: () -> Boolean): Job = scope.launch {
        while (isActive) {
            delay(runCatching { app.sabbaq.fleet.EnginePolicyRepository.policy().zones.corridorEveryMs }.getOrDefault(CORRIDOR_EVERY_MS))
            val cfg = config()
            if (running() && cfg.destZonesEnabled && cfg.destZonesOnTheWayEnabled) {
                runCatching { warmCorridor(cfg, ZoneStore.driverLocation()) }
            }
        }
    }

    private const val CORRIDOR_EVERY_MS = 90_000L

    /** `fragment.execute`: each Overpass server by POST then GET, the whole list twice with 2 s between. */
    private suspend fun overpass(polygon: List<DoubleArray>): List<ZoneName>? =
        overpassFirst(ZoneCacheWarm.overpassQuery(polygon), budgetMs = 30_000L)?.let { ZoneCacheWarm.parseOverpass(it, polygon) }

    /** The raw answer to an Overpass [query], or null when no server answered. */
    internal suspend fun overpassBody(query: String, readTimeoutMs: Int = 30_000): String? {
        val body = "data=" + URLEncoder.encode(query, "UTF-8")
        repeat(2) { round ->
            for (url in ZoneCacheWarm.OVERPASS_URLS) {
                val text = runCatching { post(url, body, readTimeoutMs) }.getOrNull() ?: runCatching { get("$url?$body", readTimeoutMs) }.getOrNull()
                if (text != null && text.trimStart().startsWith("{")) return text
            }
            if (round == 0) delay(2_000L)
        }
        return null
    }

    /**
     * For a driver waiting on a button: every Overpass server at once, the first JSON answer wins,
     * nothing after [budgetMs]. Null when none answered in time (the background warm-up keeps its
     * patient [overpassBody]).
     */
    internal suspend fun overpassFirst(query: String, budgetMs: Long = 25_000L): String? = withTimeoutOrNull(budgetMs) {
        val body = "data=" + URLEncoder.encode(query, "UTF-8")
        val answers = kotlinx.coroutines.channels.Channel<String?>(ZoneCacheWarm.OVERPASS_URLS.size)
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            ZoneCacheWarm.OVERPASS_URLS.forEach { url ->
                scope.launch { answers.send(runCatching { post(url, body, budgetMs.toInt()) }.getOrNull()?.takeIf { it.trimStart().startsWith("{") }) }
            }
            repeat(ZoneCacheWarm.OVERPASS_URLS.size) { answers.receive()?.let { return@withTimeoutOrNull it } }
            null
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    /** `fragment.validator` without a Google key: OpenStreetMap's road name at the point. */
    private fun reverseRoads(lat: Double, lng: Double): List<String> {
        val text = get("https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lng&format=jsonv2&accept-language=ar&zoom=16", 5_000) ?: return emptyList()
        val address = (Json.parseToJsonElement(text) as? JsonObject)?.get("address") as? JsonObject ?: return emptyList()
        return listOfNotNull(address["road"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() })
    }

    private fun post(url: String, body: String, readTimeoutMs: Int): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 5_000
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    internal fun get(url: String, readTimeoutMs: Int): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 5_000
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", USER_AGENT)
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private val USER_AGENT = "SabbaqDriver/${BuildConfig.VERSION_NAME} (Android)"
}
