package app.sabbaq.service.zones

import app.sabbaq.BuildConfig
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.zones.CityIndex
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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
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
    fun warmUntilDone(polygon: List<DoubleArray>, onEach: (Result) -> Unit = {}): Job {
        val key = ZoneCacheWarm.cornersKey(polygon)
        // A zone already being warmed is not warmed twice (M-10: the editor's warm-up and the pending retry ran the same
        // zone together); the caller waits on the one running.
        synchronized(inFlight) { inFlight[key]?.takeIf { !it.isCompleted }?.let { return it } }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { warmLoop(key, polygon, onEach) }
        synchronized(inFlight) {
            inFlight[key]?.takeIf { !it.isCompleted }?.let { return it }
            inFlight[key] = job
        }
        job.invokeOnCompletion { synchronized(inFlight) { if (inFlight[key] === job) inFlight.remove(key) } }
        job.start()
        return job
    }

    private val inFlight = HashMap<String, Job>()

    private suspend fun warmLoop(key: String, polygon: List<DoubleArray>, onEach: (Result) -> Unit) {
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

    /**
     * After a new city names file reached the phone (CityIndexStore, owner 2026-11-22): each of the driver's zones, own
     * and shared, takes the new file's names inside it, on the phone and without the map servers. Zones take their
     * names when they are warmed, so without this a file widened on the server would change nothing for zones drawn
     * before it. Only names the cache lacks are added.
     */
    fun refillFromCityNames() {
        scope.launch {
            val cfg = runCatching { app.sabbaq.fleet.FleetRepository.effectiveConfig(app.sabbaq.Settings.engineConfig) }.getOrNull() ?: return@launch
            val zones = listOf(cfg.destZonesJson, cfg.destExcludeZonesJson, cfg.globalDestExcludeZonesJson).flatMap { ZoneGeo.polygons(it) }
            // Every zone's names gathered first, then one rebuild of the place memory, not one per zone.
            val known = ZoneStore.cache().keys
            val entries = LinkedHashMap<String, ZoneName>()
            for (z in zones) {
                val polygon = z.lats.indices.map { doubleArrayOf(z.lats[it], z.lngs[it]) }
                val local = CityIndexStore.localNames(polygon) ?: continue
                ZoneCacheWarm.newEntries(local, known).forEach { (k, v) -> entries.putIfAbsent(k, v) }
            }
            if (entries.isNotEmpty()) ZoneStore.addWarmed(entries, "warm_city_names")
        }
    }

    @Volatile private var lastPendingRetry = 0L

    /** Zones left incomplete before, warmed again at most every 30 minutes (called on each location fix). */
    fun retryPending() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!app.sabbaq.service.ElapsedGate.due(lastPendingRetry, now, 30 * 60_000L)) return
        lastPendingRetry = now
        // One zone after another: all at once queued every zone on the warm-up lock, the last ones gave up after its 90 s,
        // and the corridor waited behind them all the while (audit A2-18).
        val keys = ZoneStore.namesPending()
        scope.launch {
            for (key in keys) {
                val polygon = ZoneCacheWarm.parseCornersKey(key)
                if (polygon == null) ZoneStore.setNamesPending(key, false) else warmUntilDone(polygon).join()
            }
        }
    }

    suspend fun warm(polygon: List<DoubleArray>): Result = withContext(Dispatchers.IO) {
        if (polygon.size < 3) return@withContext Result(false, 0, 0)
        // One warming at a time; a second waits up to 90 s as the reference's tryLock does.
        zonesWaiting.incrementAndGet()
        // Acquired as a flag set inside the wait, released in a finally that covers the wait itself: a timeout that fires
        // after lock() returned dropped the block's result and left the lock held for the process (audit H-02; the
        // coroutines guide's «asynchronous timeout and resources»).
        var locked = false
        try {
            try {
                withTimeoutOrNull(WAIT_MS) { lock.lock(); locked = true }
            } finally {
                zonesWaiting.decrementAndGet()
            }
            if (!locked) return@withContext Result(false, 0, 0)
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
            // Not when the city's file covers the zone (audit 28 M-10: an empty answer from the file sent up to 24
            // reverse lookups to Nominatim, half a minute on the warm-up lock, for names the same map does not have).
            if (local == null && found.isNullOrEmpty()) {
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
        val zonesJson = ZoneCacheWarm.corridorZones(config)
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
            var unanswered = false
            // Added once at the end (audit 28 M-01): each square copied the whole cache under its lock, up to 60 times.
            val found = LinkedHashMap<String, ZoneName>()
            try {
            for (z in zones) {
                // The way home: the city's names file on the phone only, never a map server (it would learn the home).
                val homeWay = z.name == ZoneCacheWarm.HOME_WAY
                val corners = List(z.lats.size) { doubleArrayOf(z.lats[it], z.lngs[it]) }
                val c = ZoneCacheWarm.centroid(corners)
                for (p in ZoneCacheWarm.corridorPoints(driver[0], driver[1], c[0], c[1], zonesJson, step)) {
                    if (calls >= ZoneCacheWarm.MAX_CALLS || zonesWaiting.get() > 0) break
                    calls++
                    val square = ZoneCacheWarm.box(p[0], p[1], half)
                    // The city names file on the phone first, as a zone's warm-up does: no map server for a square it
                    // covers, and no pause after it (audit A2-18).
                    val local = runCatching { CityIndexStore.localNames(square) }.getOrNull()
                    val asked = if (local == null && !homeWay) runCatching { overpass(square) }.getOrNull() else null
                    // A square no server answered leaves the road unfinished (audit 28 H-11: it was marked done anyway); a
                    // square on the way home the phone's file does not cover is left, not asked.
                    if (local == null && asked == null && !homeWay) unanswered = true
                    val entries = ZoneCacheWarm.newEntries(local ?: asked.orEmpty(), ZoneStore.cache().keys).filterKeys { it !in found }
                    found.putAll(entries)
                    added += entries.size
                    if (local == null && !homeWay) delay(1_200L)
                }
                if (calls >= ZoneCacheWarm.MAX_CALLS || zonesWaiting.get() > 0) break
            }
            } finally {
                // Kept even when the pass is cut short or cancelled: what was asked for is not asked again.
                ZoneStore.addWarmed(found, "warm_corridor")
            }
            // Cut short for a saved zone: not marked done, so the next pass covers the rest.
            if (zonesWaiting.get() == 0 && !unanswered) ZoneStore.saveCorridorSignature(signature)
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
            // The destination zones' ways when «on the way» is on, and the way home when the smart destination is
            // (Gemini 279 #245: it was never warmed).
            if (running() && ZoneCacheWarm.corridorZones(cfg) != "[]") {
                runCatching { warmCorridor(cfg, ZoneStore.driverLocation()) }
            }
        }
    }

    private const val CORRIDOR_EVERY_MS = 90_000L

    /** `fragment.execute`: every Overpass server at once through [overpassFirst], the first answer within 30 s. */
    private suspend fun overpass(polygon: List<DoubleArray>): List<ZoneName>? =
        overpassFirst(ZoneCacheWarm.overpassQuery(polygon), budgetMs = 30_000L)?.let { ZoneCacheWarm.parseOverpass(it, polygon) }

    /** The raw answer to an Overpass [query], or null when no server answered. */
    internal suspend fun overpassBody(query: String, readTimeoutMs: Int = 30_000): String? {
        val body = "data=" + URLEncoder.encode(query, "UTF-8")
        repeat(2) { round ->
            for (url in ZoneCacheWarm.OVERPASS_URLS) {
                // POST first, GET in the second round (M-10: a busy server that refused the POST was hit again at once
                // with the same query, up to 90 s more per server and round).
                val text = if (round == 0) runCatching { post(url, body, readTimeoutMs) }.getOrNull()
                    else runCatching { get("$url?$body", readTimeoutMs) }.getOrNull()
                // A busy server answers 200 with no elements and a «timed out» remark: not an answer (audit A2-08).
                if (text != null && text.trimStart().startsWith("{") && !CityIndex.overpassGaveUp(text)) return text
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
        // A blocking read ignores the coroutine's cancel: the servers that lost are disconnected, so their reads end now
        // and do not download on until their timeout (audit F-01).
        val open = OpenConnections()
        try {
            ZoneCacheWarm.OVERPASS_URLS.forEach { url ->
                scope.launch { answers.send(runCatching { post(url, body, budgetMs.toInt(), open) }.getOrNull()?.takeIf { it.trimStart().startsWith("{") && !CityIndex.overpassGaveUp(it) }) }
            }
            repeat(ZoneCacheWarm.OVERPASS_URLS.size) { answers.receive()?.let { return@withTimeoutOrNull it } }
            null
        } finally {
            scope.coroutineContext[Job]?.cancel()
            open.close()
        }
    }

    /** `fragment.validator` without a Google key: OpenStreetMap's road name at the point. */
    private suspend fun reverseRoads(lat: Double, lng: Double): List<String> {
        val text = get("https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lng&format=jsonv2&accept-language=ar&zoom=16", 5_000) ?: return emptyList()
        val address = (Json.parseToJsonElement(text) as? JsonObject)?.get("address") as? JsonObject ?: return emptyList()
        return listOfNotNull(address["road"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() })
    }

    /**
     * The map services' one client (Gemini 279 #58, #63, audit 02 F-01/I-05): pooled connections, one call timeout per
     * request, and a call the race lost is cancelled ([OpenConnections]), where HttpURLConnection opened a new socket per
     * request and could only be disconnected.
     */
    private val http: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder().connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
    }

    private fun call(request: okhttp3.Request, timeoutMs: Int, maxBytes: Long, open: OpenConnections? = null): String? {
        val c = http.newBuilder().readTimeout(timeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs.toLong() + 5_000L, java.util.concurrent.TimeUnit.MILLISECONDS).build().newCall(request)
        open?.add(c)
        return try {
            c.execute().use { r -> if (r.code != 200) null else bounded(r.body ?: return null, maxBytes) }
        } finally {
            open?.remove(c)
        }
    }

    private fun post(url: String, body: String, readTimeoutMs: Int, open: OpenConnections? = null): String? =
        call(okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT)
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaTypeOrNull()))
            .build(), readTimeoutMs, POST_MAX_BYTES, open)

    /** A GET to a map service; a Nominatim one waits its turn first (one a second from the whole app). */
    internal suspend fun get(url: String, readTimeoutMs: Int, maxBytes: Long = GET_MAX_BYTES): String? {
        if (url.startsWith(NOMINATIM)) nominatimTurn()
        return call(okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).build(), readTimeoutMs, maxBytes)
    }

    internal const val NOMINATIM = "https://nominatim.openstreetmap.org/"
    private const val GET_MAX_BYTES = 2L * 1024 * 1024
    private const val POST_MAX_BYTES = 16L * 1024 * 1024

    /**
     * The body as text, or null past [maxBytes] (audit A2-14: a server could send without end into memory). Read as
     * bytes and decoded once, so a character cut at a buffer edge is never broken.
     */
    internal fun bounded(body: okhttp3.ResponseBody, maxBytes: Long): String? {
        if (body.contentLength() > maxBytes) return null
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buf = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private val nominatimLock = Any()
    private var nominatimAtMs = 0L

    /**
     * One request a second to Nominatim from the whole app, as its usage policy asks (audit A2-14: the address worker,
     * the city index and the warm-up each asked on their own, at once). The caller waits its turn suspended (Gemini 279
     * #58): a sleeping thread held one of the IO threads per waiting search, and a search the driver had already left
     * (a new letter typed, the page closed) still waited and then sent its request. A cancelled wait keeps its second,
     * so the gap to the server is never shorter than [NOMINATIM_GAP_MS].
     */
    internal suspend fun nominatimTurn(clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
        // Each caller takes the next free second under the lock and waits outside it (M-10: the wait was inside the lock,
        // so every other caller queued on the monitor behind it).
        val wait = synchronized(nominatimLock) {
            val now = clock()
            val slot = maxOf(now, nominatimAtMs + NOMINATIM_GAP_MS)
            nominatimAtMs = slot
            slot - now
        }
        if (wait > 0) delay(wait)
    }

    /** The racing servers' connections; one opened after [close] is disconnected at once (M-10). */
    internal class OpenConnections {
        private val set = java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Call>()
        @Volatile private var closed = false

        fun add(call: okhttp3.Call) {
            set.add(call)
            if (closed) runCatching { call.cancel() }
        }

        fun remove(call: okhttp3.Call) {
            set.remove(call)
        }

        fun close() {
            closed = true
            set.forEach { runCatching { it.cancel() } }
        }
    }

    private const val NOMINATIM_GAP_MS = 1_100L

    private val USER_AGENT = "SabbaqDriver/${BuildConfig.VERSION_NAME} (Android)"
}
