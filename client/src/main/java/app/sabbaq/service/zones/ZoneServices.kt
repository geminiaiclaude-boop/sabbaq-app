package app.sabbaq.service.zones

import app.sabbaq.fleet.BackgroundRetry
import app.sabbaq.fleet.EnginePolicyRepository
import app.sabbaq.ui.ConnectivityState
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
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.zones.PoiIndex
import app.sabbaq.core.engine.zones.ZoneEnvironment
import app.sabbaq.core.engine.zones.ZoneName
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    /** Entries the fleet's shared memory sent (0148); only these are replaced by a later fetch. */
    private const val SHARED_SOURCE = "shared"


    /** Where the live engine placed each new destination and how fast (0119), drained into DEVICE_INFO `place_lookup`. */
    val lookups = app.sabbaq.core.engine.zones.PlaceLookupStats()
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
    /**
     * Addresses that failed every try, by when (elapsed clock): asked again only after [GAVE_UP_MS], the background
     * retry's own longest step (audit M-10: dropped from the queue and from [recentRequests], the next frame showing the
     * address queued it again, three more lookups every time it was on screen).
     */
    private val gaveUp = LinkedHashMap<String, Long>()
    private const val GAVE_UP_MS = 30 * 60_000L
    private const val GAVE_UP_MAX = 200
    private val loaded = java.util.concurrent.CountDownLatch(1)

    /** Writers merge into the loaded cache, never into the empty one the app starts with. */
    private fun awaitLoaded() { runCatching { loaded.await(10, java.util.concurrent.TimeUnit.SECONDS) } }

    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun init(context: Context) {
        // Once per process (audit 28 H-06: a second call read the cache again over the first).
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cacheFile = File(app.filesDir, CACHE_FILE)
        // The district outlines on their own thread, alongside the address cache (audit 28 H-06): read after it, they
        // waited for a 4,000-name file the zone stage does not need for them.
        Thread({ runCatching { CityIndexStore.loadDistricts(app) } }, "sabbaq-districts").apply { isDaemon = true }.start()
        Thread({
            try {
                runCatching {
                    val text = cacheFile?.takeIf { it.exists() }?.readText()
                    if (!text.isNullOrBlank()) {
                        // A file that does not read is set aside, not read again at every start (U-01); the cache then
                        // fills again from the phones and the lookups.
                        val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { e ->
                            cacheFile?.let { f -> runCatching { f.renameTo(File(f.parentFile, "$CACHE_FILE.broken")) } }
                            throw e
                        }
                        // Writers wait for this outside the lock, so the lock is free; what a writer stored after
                        // its wait ran out stays (it wins over the disk copy).
                        val merged = synchronized(lock) {
                            CacheMerge.loaded(parsed, cacheRoot, MAX_CACHE_KEYS).also { cacheRoot = it }
                        }
                        // Built outside the lock (audit 28 M-01), before the latch opens, so the first offer has it.
                        publishIndex(merged)
                    }
                }
            } finally {
                loaded.countDown()
            }
        }, "sabbaq-zone-cache").apply { isDaemon = true }.start()
    }

    /** The last saved position, however old, as the reference engine uses `driver_lat/lng` (see [fixAgeMs]). */
    /** The saved position held in memory (audit 33-08): read from disk once, kept with every save. */
    @Volatile private var cachedLoc: DoubleArray? = null
    @Volatile private var locLoaded = false

    override fun driverFixAgeMs(): Long? = fixAgeMs()

    override fun driverLocation(): DoubleArray? {
        if (locLoaded) return cachedLoc?.copyOf()
        val p = prefs ?: return null
        val loc = if (p.getLong(KEY_FIX_AT, 0L) == 0L) null else {
            val lat = java.lang.Double.longBitsToDouble(p.getLong(KEY_LAT, 0L))
            val lng = java.lang.Double.longBitsToDouble(p.getLong(KEY_LNG, 0L))
            if (lat == 0.0 && lng == 0.0) null else doubleArrayOf(lat, lng)
        }
        cachedLoc = loc
        locLoaded = true
        return loc?.copyOf()
    }

    /** Age of the saved position, or null when none was ever saved. */
    fun fixAgeMs(): Long? = prefs?.getLong(KEY_FIX_AT, 0L)?.takeIf { it > 0L }?.let { System.currentTimeMillis() - it }

    /** [fixAtMs]: when the fix was taken (a remembered fix keeps its own age; audit 28 M-06). */
    fun saveDriverLocation(lat: Double, lng: Double, fixAtMs: Long = System.currentTimeMillis()) {
        if (!app.sabbaq.core.engine.zones.FixChoice.usable(lat, lng)) return
        prefs?.edit()
            ?.putLong(KEY_LAT, java.lang.Double.doubleToRawLongBits(lat))
            ?.putLong(KEY_LNG, java.lang.Double.doubleToRawLongBits(lng))
            ?.putLong(KEY_FIX_AT, fixAtMs)
            ?.apply()
        if (prefs != null) { cachedLoc = doubleArrayOf(lat, lng); locLoaded = true }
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

    override fun poiIndex(): PoiIndex? = index ?: rebuildIndex()

    /** Lets the place index go under memory pressure (App.onTrimMemory); the cache it is built from stays. */
    fun releaseIndex() { synchronized(lock) { index = null } }

    /** The index again after [releaseIndex], built once from the cache in memory; none for an empty cache. */
    private fun rebuildIndex(): PoiIndex? {
        val root = synchronized(lock) { if (index != null) return index; cacheRoot }
        if (root.isEmpty()) return null
        val built = runCatching { PoiIndex(root) }.getOrNull() ?: return null
        val kept = synchronized(lock) { index ?: built.also { if (cacheRoot === root) index = it } }
        if (kept === built) warm(built)
        return kept
    }

    override fun districts(): List<app.sabbaq.core.engine.zones.CityIndex.District> = CityIndexStore.loadedDistricts()

    // The driver's city from the position (memoised to about 100 m in MapPackStore), never a file read per offer.
    override fun roadFactor(): Double =
        app.sabbaq.core.engine.zones.RoadCircuity.of(appContext?.let { runCatching { app.sabbaq.service.maps.MapPackStore.currentCity(it)?.id }.getOrNull() })

    override fun nowMs(): Long = System.currentTimeMillis()

    /** `b9.callback`: queue once, drop the oldest beyond 150, wake the worker. */
    /**
     * Queues the address off the caller's thread: the zone stage calls this while an offer is being decided, and the
     * queue shares [lock] with the cache's rebuild (a zone's warm-up, a new city names file), so queuing in place made
     * the offer wait for that rebuild (2026-11-22). The queue is filled a moment later instead; the offer never waits.
     */
    override fun requestGeocode(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        queueExecutor.execute { runCatching { enqueue(clean) } }
    }

    private val queueExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-geocode-queue").apply { isDaemon = true } }

    private fun enqueue(clean: String) {
        val p = prefs ?: return
        // The stored cache first, on this queue's own thread (H-06: an address asked for in the first second after a
        // cold start was queued though the cache on disk already placed it).
        runCatching { loaded.await(10, java.util.concurrent.TimeUnit.SECONDS) }
        synchronized(lock) {
            gaveUp[clean]?.let { at ->
                if (android.os.SystemClock.elapsedRealtime() - at < GAVE_UP_MS) return
                gaveUp.remove(clean)
            }
            if (!recentRequests.add(clean)) return
            if (recentRequests.size > MAX_PENDING * 2) recentRequests.remove(recentRequests.first())
            val list = pending(p)
            if (clean in list) return
            // A remembered «not found» is asked again after the server forgets its own (NotFoundAge).
            val known = cacheRoot[cacheKey(clean)]
            if (known != null && !NotFoundAge.expired(known, System.currentTimeMillis())) return
            list += clean
            while (list.size > MAX_PENDING) list.removeAt(0)
            p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString()).apply()
        }
        appContext?.let { GeocodeWorker.kick(it) }
    }

    internal fun takeNext(): String? = prefs?.let { synchronized(lock) { pending(it).firstOrNull() } }

    /** [text] is remembered as existing nowhere and not yet due to be asked again (NotFoundAge). */
    internal fun knownNotFound(text: String): Boolean {
        val o = cacheRoot[cacheKey(text)] as? JsonObject ?: return false
        val points = o["points"] as? JsonArray ?: return false
        return points.isEmpty() && !o.containsKey("name") && !NotFoundAge.expired(o, System.currentTimeMillis())
    }

    /** The address exists nowhere (Sabbaq's server asked Google): remembered as empty, asked again after 30 days (NotFoundAge). */
    internal fun finishNotFound(text: String) {
        val p = prefs ?: return
        awaitLoaded()
        synchronized(lock) {
            val list = pending(p)
            list.remove(text)
            store(text, emptyList(), notFoundAtMs = System.currentTimeMillis())
            // Its earlier failures go too (audit 28 F-02: the counts of addresses settled this way stayed for ever).
            val fails = runCatching { json.parseToJsonElement(p.getString(KEY_FAILS, "{}")!!).jsonObject.toMutableMap() }
                .getOrDefault(mutableMapOf())
            val edit = p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString())
            if (fails.remove(text) != null) edit.putString(KEY_FAILS, JsonObject(fails).toString())
            edit.apply()
        }
        settled(text)
    }

    /** Called with an address whose lookup just ended, found or not (EngineHost ends its wait for it at once). */
    @Volatile var onSettled: ((String) -> Unit)? = null

    private fun settled(text: String) { runCatching { onSettled?.invoke(text) } }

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
                if (n < MAX_FAILS) { list += text; fails[text] = JsonPrimitive(n) } else {
                    fails.remove(text)
                    gaveUp[text] = android.os.SystemClock.elapsedRealtime()
                    while (gaveUp.size > GAVE_UP_MAX) gaveUp.remove(gaveUp.keys.first())
                }
            } else {
                fails.remove(text)
                store(text, points)
            }
            p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString())
                .putString(KEY_FAILS, JsonObject(fails).toString()).apply()
        }
        // The point nearest the driver, as the zone stage takes it (audit A2-15: the first of a street's points was taken).
        val me = driverLocation()
        val point = if (me == null) points.firstOrNull()
            else points.minByOrNull { app.sabbaq.core.engine.zones.ZoneGeo.haversineKm(me[0], me[1], it[0], it[1]) }
        point?.let { ExcludeZoneAlerts.onPlaced(text, it[0], it[1]) }
        settled(text)
    }

    /** Stores an address placed outside the queue (the post-accept check's own lookup). */
    internal fun remember(text: String, points: List<DoubleArray>) {
        if (points.isEmpty()) return
        awaitLoaded()
        synchronized(lock) {
            store(text, points)
            // Placed now: the queue does not ask for it again (audit 28 M-03).
            dropPending(text)
        }
    }

    /** [text] already has points in the cache. */
    internal fun placed(text: String): Boolean =
        (cacheRoot[cacheKey(text)] as? JsonObject)?.let { PoiIndex.points(it).isNotEmpty() } == true

    /** Takes [text] off the queue without counting a failure. */
    internal fun drop(text: String) {
        synchronized(lock) { dropPending(text) }
    }

    /** Under [lock]. */
    private fun dropPending(text: String) {
        val p = prefs ?: return
        val list = pending(p)
        if (!list.remove(text)) return
        p.edit().putString(KEY_PENDING, JsonArray(list.map { JsonPrimitive(it) }).toString()).apply()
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

    /**
     * Places from the fleet's shared memory (0148, audit 31-09), keyed as the server folds them: a key this phone does
     * not know is added, and one that came from the server before is replaced (a moved point); the phone's own answers
     * and warmed names are kept as they are.
     */
    internal fun addShared(places: List<Pair<String, List<DoubleArray>>>) {
        awaitLoaded()
        if (places.isEmpty()) return
        synchronized(lock) {
            val map = LinkedHashMap(cacheRoot)
            for ((key, pts) in places) {
                val old = map[key] as? JsonObject
                if (old != null && old["source"]?.let { (it as? JsonPrimitive)?.content } != SHARED_SOURCE) continue
                map[key] = buildJsonObject {
                    put("source", SHARED_SOURCE)
                    put("points", buildJsonArray { pts.take(5).forEach { add(buildJsonObject { put("lat", it[0]); put("lng", it[1]) }) } })
                }
            }
            while (map.size > MAX_CACHE_KEYS) map.remove(map.keys.first())
            write(JsonObject(map))
        }
    }

    /** Called under [lock], after [awaitLoaded] was waited for outside it: the loader needs the lock to publish. */
    private fun store(text: String, points: List<DoubleArray>, notFoundAtMs: Long? = null) {
        val value = buildJsonObject {
            put("points", buildJsonArray {
                points.take(5).forEach { add(buildJsonObject { put("lat", it[0]); put("lng", it[1]) }) }
            })
            notFoundAtMs?.let { put(NotFoundAge.KEY, it) }
        }
        val map = LinkedHashMap(cacheRoot)
        map[cacheKey(text)] = value
        while (map.size > MAX_CACHE_KEYS) map.remove(map.keys.first())
        write(JsonObject(map))
    }

    /** Publishes [root] at once; the file is written on its own thread, the newest copy only (the caller may be the accessibility thread). */
    private fun write(root: JsonObject) {
        cacheRoot = root
        indexBuilder.submit(root)
        diskWriter.submit(root)
    }

    /**
     * The index is rebuilt off [lock] and off the caller's thread (audit 28 M-01: up to 4,000 keys were indexed inside
     * the lock the offer's queue also takes, once per warmed square). Writes in a row build once, for the newest root.
     */
    private val indexExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-zone-index").apply { isDaemon = true } }
    private val indexBuilder = LatestWriter<JsonObject>({ indexExecutor.execute(it) }) { root -> publishIndex(root) }

    /** [root]'s index, published only while [root] is still the cache (an older build never replaces a newer one). */
    private fun publishIndex(root: JsonObject) {
        val built = runCatching { PoiIndex(root) }.getOrNull() ?: return
        val current = synchronized(lock) { (cacheRoot === root).also { if (it) index = built } }
        if (current) warm(built)
    }

    /** The new index's spelling map is built on the cache's own thread, never while an offer waits (PoiIndex.warmSkeletons). */
    private fun warm(idx: PoiIndex?) {
        idx ?: return
        runCatching { diskExecutor.execute { runCatching { idx.warmSkeletons(EnginePolicyRepository.policy().skeletonWords) } } }
    }

    private val diskExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "sabbaq-zone-cache-write").apply { isDaemon = true } }
    private val diskWriter = LatestWriter<JsonObject>({ diskExecutor.execute(it) }) { root ->
        runCatching {
            val file = cacheFile ?: return@runCatching
            // The one atomic write of the app (audit 28 U-01): its own temporary file, synced, never left behind.
            app.sabbaq.service.maps.FileWrites.writeAtomic(file, root.toString())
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
 * How long a server «not found» is believed on the phone: the server keeps its empty answers 30 days
 * (0112 purge) and the phone kept them forever, so an address Google learned later was never asked again.
 * An empty entry saved before this rule has no time and counts as expired once.
 */
internal object NotFoundAge {
    const val KEY = "nf_at"
    const val TTL_MS = 30L * 24 * 60 * 60 * 1000

    fun expired(entry: kotlinx.serialization.json.JsonElement, nowMs: Long): Boolean {
        val o = entry as? JsonObject ?: return false
        val points = o["points"] as? JsonArray
        // A placed address or a warmed name is never re-asked.
        if (points == null || points.isNotEmpty() || o.containsKey("name")) return false
        val at = (o[KEY] as? JsonPrimitive)?.content?.toLongOrNull() ?: return true
        return nowMs - at !in 0 until TTL_MS
    }
}

/** One worker at a time: a kick while one runs does nothing; the one that ends looks for work left once more. */
internal class SingleFlight(private val hasWork: () -> Boolean) {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Runs [launch] unless a run is active; [launch] calls its argument when its run ended normally or not. */
    fun start(launch: (finished: () -> Unit) -> Unit) {
        if (!running.compareAndSet(false, true)) return
        launch {
            running.set(false)
            // Work queued between the last take and the reset found the flag still set: start again for it.
            if (hasWork()) start(launch)
        }
    }
}

/**
 * Geocodes the queue one address at a time, at most one request a second (the Nominatim
 * usage policy), biased to Saudi Arabia, Jordan and the driver's region. Only the offer's
 * address and a coarse box (position rounded to 0.5°, ±1°) leave the device, never the fix itself.
 */
object GeocodeWorker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Check-then-act on a job from reader threads and the main thread started two workers on the same queue head
    // (double server and Nominatim requests, a failure counted twice): one flag, taken atomically.
    private val flight = SingleFlight { ZoneStore.takeNext() != null }

    fun kick(context: Context) {
        val app = context.applicationContext
        flight.start { finished -> scope.launch { try { work(app) } finally { finished() } } }
    }

    private suspend fun work(app: Context) {
        kotlinx.coroutines.coroutineScope {
            // Each address once per pass (audit 28 M-02: a failure went to the back of a one-address queue and was asked
            // again at once, so three tries were spent in milliseconds).
            val tried = HashSet<String>()
            while (isActive) {
                val text = ZoneStore.takeNext() ?: break
                if (!tried.add(text)) break
                // Placed meanwhile (the watch's own lookup, a warm-up): nothing to ask (M-03).
                if (ZoneStore.placed(text)) { ZoneStore.drop(text); continue }
                val near = ZoneStore.driverLocation()
                val answer = lookup(app, text, near)
                if (answer.serverSaidNone) { ZoneStore.finishNotFound(text); continue }
                // No network is not the address's failure: it stays at the head, and the queue runs again once the
                // phone is online (M-02).
                if (answer.points.isEmpty() && !ConnectivityState.isOnline(app)) {
                    BackgroundRetry.retry("geocode_queue") {
                        ConnectivityState.isOnline(app).also { if (it) kick(app) }
                    }
                    break
                }
                ZoneStore.finish(text, answer.points)
                contribute(text, answer, near)
                // Nominatim's one request a second is kept by its own gate (ZoneWarmer.nominatimTurn), so an answer from
                // the phone's geocoder or the server does not wait (audit A2-14).
            }
        }
    }

    /**
     * One unambiguous point is shared (0120): served to every driver once a second phone agrees. Several points (a name
     * found in more than one place) are never shared; nor is anything when the policy dropped Sabbaq's server. Off the
     * caller's path. The watch's own lookup shares too (audit 28 M-03).
     */
    private fun contribute(text: String, answer: Answer, near: DoubleArray?) {
        if (!answer.fromServer && answer.points.size == 1 && near != null && "server" in EnginePolicyRepository.policy().zones.geocodeOrder) {
            val point = answer.points[0]
            scope.launch { runCatching { SupabaseClient.geocodeContribute(text, point, near) } }
        }
    }

    /**
     * The zone editor's place search: up to five named results near the driver, from the phone's
     * geocoder and then OpenStreetMap. Only the typed text and a coarse box leave the phone.
     */
    suspend fun searchPlaces(context: Context, text: String): List<Pair<String, DoubleArray>> = withContext(Dispatchers.IO) {
        val near = ZoneStore.driverLocation()
        val local = CityIndexStore.suggestLocal(text, 5).mapNotNull { p -> p.points.firstOrNull()?.let { p.name to it } }
        (local + runCatching { androidPlaces(context.applicationContext, text, near) }.getOrDefault(emptyList())
            .ifEmpty { CityIndexStore.suggestRemote(text, 5).mapNotNull { p -> p.points.firstOrNull()?.let { p.name to it } } }
            .ifEmpty { runCatching { nominatimPlaces(text, near) }.getOrDefault(emptyList()) })
            .distinctBy { it.first }.take(8)
    }

    /**
     * Free placement when Sabbaq's server cannot answer, closing as much of the gap to paid Google
     * as free services allow: the phone's own geocoder first (Google's on most phones, free), then
     * Photon (OpenStreetMap with typo-tolerant matching), then Nominatim; answers outside the
     * driver's region (±1°) are dropped so a same-named street in another city never wins.
     */
    private class Answer(val points: List<DoubleArray>, val fromServer: Boolean = false, val serverSaidNone: Boolean = false)

    /**
     * Every source in the policy's order (schema 5), Sabbaq's server among them where the order puts it (audit A2-14: the
     * server was always asked first, and asked even when the order dropped it). The built-in order is the server, the
     * phone's geocoder, Photon, Nominatim. The server's «not found» ends the search, as before.
     */
    private suspend fun lookup(context: Context, text: String, near: DoubleArray?): Answer {
        val rules = EnginePolicyRepository.policy().zones
        fun local(points: List<DoubleArray>) = if (near == null) points
            else points.filter { kotlin.math.abs(it[0] - near[0]) <= rules.regionDeg && kotlin.math.abs(it[1] - near[1]) <= rules.regionDeg }
        for (source in rules.geocodeOrder) {
            val found = when (source) {
                "server" -> when (val server = runCatching { SupabaseClient.geocodeResolve(ZoneStore.sharedKey(text), text, near) }
                    .getOrDefault(SupabaseClient.GeocodeAnswer.Unavailable)) {
                    is SupabaseClient.GeocodeAnswer.Found -> return Answer(server.points, fromServer = true)
                    SupabaseClient.GeocodeAnswer.NotFound -> return Answer(emptyList(), fromServer = true, serverSaidNone = true)
                    SupabaseClient.GeocodeAnswer.Unavailable -> emptyList()
                }
                // Each answer only when it names the place (GeocodeCheck): a service's nearest guess for a street it
                // does not know (a station, a clinic, the city's centre) was kept as the destination (2026-11-24).
                "phone" -> local(runCatching { androidGeocoder(context, text, near) }.getOrDefault(emptyList()))
                "photon" -> local(CityIndexStore.suggestRemote(text, 3)
                    .filter { app.sabbaq.core.engine.zones.GeocodeCheck.sameName(text, it.names) }.flatMap { it.points.take(1) })
                "nominatim" -> local(runCatching { nominatim(text, near) }.getOrDefault(emptyList()))
                else -> emptyList()
            }
            if (found.isNotEmpty()) return Answer(found)
        }
        return Answer(emptyList())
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

    /** The region around the driver the policy sets (audit 28 F-01: a fixed degree ignored `zones.region_deg`). */
    private fun regionDeg(): Double = EnginePolicyRepository.policy().zones.regionDeg

    /**
     * The phone's geocoder near the driver (position rounded to 0.5°, the policy's region around it), waiting at most 8 s
     * (F-01: a hung Google service held the address queue). Android 13+ answers by callback; before it the call blocks
     * and is bounded by the service's own timeout.
     */
    @Suppress("DEPRECATION")
    private fun fromLocationName(geocoder: Geocoder, text: String, near: DoubleArray?): List<android.location.Address>? {
        val d = regionDeg()
        val box = near?.let { val lat = Math.round(it[0] * 2.0) / 2.0; val lng = Math.round(it[1] * 2.0) / 2.0; doubleArrayOf(lat - d, lng - d, lat + d, lng + d) }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val done = java.util.concurrent.CountDownLatch(1)
            val out = java.util.concurrent.atomic.AtomicReference<List<android.location.Address>?>(null)
            val listener = object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<android.location.Address>) { out.set(addresses); done.countDown() }
                override fun onError(errorMessage: String?) { done.countDown() }
            }
            if (box != null) geocoder.getFromLocationName(text, 5, box[0], box[1], box[2], box[3], listener)
            else geocoder.getFromLocationName(text, 5, listener)
            done.await(8, java.util.concurrent.TimeUnit.SECONDS)
            return out.get()
        }
        return if (box != null) geocoder.getFromLocationName(text, 5, box[0], box[1], box[2], box[3]) else geocoder.getFromLocationName(text, 5)
    }

    @Suppress("DEPRECATION")
    private fun androidPlaces(context: Context, text: String, near: DoubleArray?): List<Pair<String, DoubleArray>> {
        if (!Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(context)
        val found = fromLocationName(geocoder, text, near)
        return found.orEmpty().map { a ->
            (a.getAddressLine(0) ?: listOfNotNull(a.featureName, a.locality).joinToString("، ")) to doubleArrayOf(a.latitude, a.longitude)
        }
    }

    private suspend fun nominatimPlaces(text: String, near: DoubleArray?): List<Pair<String, DoubleArray>> =
        nominatimJson(text, near).mapNotNull { o ->
            val lat = o["lat"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val lng = o["lon"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val name = o["display_name"]?.jsonPrimitive?.content.orEmpty()
            if (lat == null || lng == null) null else name to doubleArrayOf(lat, lng)
        }

    private suspend fun nominatimReverse(lat: Double, lng: Double): String? {
        // The map services' one client and Nominatim's one-a-second turn (ZoneWarmer.get; audit 02 I-05).
        val body = ZoneWarmer.get("https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lng&format=jsonv2&zoom=14&accept-language=ar,en", 8_000)
            ?: return null
        val o = Json.parseToJsonElement(body) as? JsonObject ?: return null
        val address = o["address"] as? JsonObject
        return listOf("suburb", "neighbourhood", "quarter", "city_district", "town", "city")
            .firstNotNullOfOrNull { k -> address?.get(k)?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } }
            ?: o["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    }

    /**
     * One immediate lookup for the post-accept exclude check (the reference's online step):
     * Sabbaq's server, then OpenStreetMap, then the phone's geocoder; the answer is cached.
     */
    suspend fun resolveNow(context: Context, text: String): DoubleArray? = withContext(Dispatchers.IO) {
        if (ZoneStore.knownNotFound(text)) return@withContext null
        val near = ZoneStore.driverLocation()
        val answer = lookup(context.applicationContext, text, near)
        // «Exists nowhere» remembered as the queue remembers it, so the watch's next try does not ask the network again;
        // and the point nearest the driver, as ZoneStore.finish and the zone stage take it (audit M-10).
        if (answer.serverSaidNone) { ZoneStore.finishNotFound(text); return@withContext null }
        val points = answer.points
        ZoneStore.remember(text, points)
        contribute(text, answer, near)
        if (near == null) points.firstOrNull()
        else points.minByOrNull { app.sabbaq.core.engine.zones.ZoneGeo.haversineKm(near[0], near[1], it[0], it[1]) }
    }

    private suspend fun nominatim(text: String, near: DoubleArray?): List<DoubleArray> =
        nominatimJson(text, near).mapNotNull { o ->
            val lat = o["lat"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val lng = o["lon"]?.jsonPrimitive?.content?.toDoubleOrNull()
            // Every name the map gives the answer (`namedetails`), Latin and Arabic, and its display name.
            val names = listOfNotNull(o["display_name"]?.jsonPrimitive?.content) +
                ((o["namedetails"] as? JsonObject)?.values?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty())
            if (lat == null || lng == null || !app.sabbaq.core.engine.zones.GeocodeCheck.sameName(text, names)) null
            else doubleArrayOf(lat, lng)
        }

    private suspend fun nominatimJson(text: String, near: DoubleArray?): List<JsonObject> {
        val q = URLEncoder.encode(text, "UTF-8")
        val box = near?.let {
            val lat = Math.round(it[0] * 2.0) / 2.0
            val lng = Math.round(it[1] * 2.0) / 2.0
            val d = regionDeg()
            "&viewbox=${lng - d},${lat + d},${lng + d},${lat - d}"
        }.orEmpty()
        val body = ZoneWarmer.get("https://nominatim.openstreetmap.org/search?q=$q&format=jsonv2&limit=5&namedetails=1&countrycodes=sa,jo&accept-language=ar,en$box", 8_000)
            ?: return emptyList()
        return runCatching { Json.parseToJsonElement(body).jsonArray.mapNotNull { it as? JsonObject } }.getOrDefault(emptyList())
    }

    @Suppress("DEPRECATION")
    private fun androidGeocoder(context: Context, text: String, near: DoubleArray?): List<DoubleArray> {
        if (!Geocoder.isPresent()) return emptyList()
        // Asked in the address's own script, so the names it answers with can be compared with the address.
        // The script most of its letters are in (audit 28 H-01): one Arabic letter in a Latin address asked in Arabic.
        val arabic = text.count { it in '\u0600'..'\u06FF' }
        val latin = arabic * 2 < text.count { it.isLetter() }
        val geocoder = Geocoder(context, if (latin) java.util.Locale.ENGLISH else java.util.Locale("ar"))
        val found = fromLocationName(geocoder, text, near)
        // A national short address («JBSA2696», queued alone by the zone stage) carries no name to compare: its answer is
        // kept when it is a building or street, never the city or district centre a geocoder falls back to.
        val code = app.sabbaq.core.engine.zones.PlusCodes.nationalCode(text)?.takeIf { it.length == text.trim().length }
        return found.orEmpty().filter { a ->
            if (code != null) !a.thoroughfare.isNullOrBlank() || (!a.featureName.isNullOrBlank() && a.featureName != a.locality &&
                a.featureName != a.subLocality && a.featureName != a.adminArea)
            else app.sabbaq.core.engine.zones.GeocodeCheck.sameName(text, listOfNotNull(a.featureName, a.thoroughfare, a.premises,
                a.subLocality, a.getAddressLine(0)))
        }.map { doubleArrayOf(it.latitude, it.longitude) }
    }
}

/** How the address cache read from disk joins what was stored before the read finished. */
internal object CacheMerge {
    /** [disk] then [memory] (memory wins on a shared key), the oldest keys dropped beyond [max]. */
    fun loaded(disk: JsonObject, memory: JsonObject, max: Int): JsonObject {
        // A disk copy over the bound is trimmed as well (F-02: it was returned whole when nothing was in memory).
        if (memory.isEmpty() && disk.size <= max) return disk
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

    /**
     * Watches while a geographic rule is on and the engine may tap ([engineOn]: monitoring on, the gate open); off with
     * monitoring off (audit M-05: GPS and network ran all day while the accessibility service stayed bound).
     */
    fun update(config: EngineConfig, engineOn: Boolean) {
        if (config.zoneStageOn && engineOn && hasPermission(context)) start() else stop()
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

    /** The fix kept now, so a coarser or older answer from another provider does not replace it (audit 28 M-04). */
    @Volatile private var kept: app.sabbaq.core.engine.zones.FixChoice.Fix? = null

    override fun onLocationChanged(location: Location) {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
        if (ageMs > 30 * 60_000L) return
        val fix = app.sabbaq.core.engine.zones.FixChoice.Fix(location.latitude, location.longitude,
            location.elapsedRealtimeNanos / 1_000_000L, if (location.hasAccuracy()) location.accuracy else null)
        if (!app.sabbaq.core.engine.zones.FixChoice.better(fix, kept)) return
        kept = fix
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
