package app.sabbaq.service.zones

import app.sabbaq.fleet.BackgroundRetry
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import app.sabbaq.core.engine.zones.CityIndex
import app.sabbaq.core.engine.zones.CityPlace
import app.sabbaq.core.engine.zones.GeoBox
import app.sabbaq.core.engine.zones.ZoneCacheWarm
import app.sabbaq.service.ElapsedGate
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URLEncoder
import kotlin.coroutines.resume

/**
 * A value read once on first use, every caller waiting for that one read; [set] replaces it (a new download).
 */
class LoadOnce<T : Any> {
    @Volatile private var done = false
    @Volatile private var value: T? = null
    @Volatile private var failedAtMs = 0L

    /**
     * A load that returned null (no file, or a file that does not parse) is the answer for the process. A load that
     * threw (an I/O error) is tried again, at most every [RETRY_MS] (audit F-09: one passing read error left the city's
     * names or districts missing until a restart).
     */
    fun get(load: () -> T?): T? {
        if (done) return value
        synchronized(this) {
            if (!done) {
                val now = System.nanoTime() / 1_000_000
                if (failedAtMs != 0L && now - failedAtMs in 0 until RETRY_MS) return null
                try {
                    value = load()
                    done = true
                } catch (e: Exception) {
                    failedAtMs = now
                }
            }
        }
        return value
    }

    private companion object {
        const val RETRY_MS = 60_000L
    }

    fun set(next: T?) = synchronized(this) { value = next; done = true }

    /** The value when it is loaded already, without loading it. */
    fun peek(): T? = if (done) value else null
}

/**
 * The driver's city, downloaded ahead of time (`CityIndex`): the zone editor's map stays on it and
 * its search suggests names from it as the driver types, without a request per letter. Its names
 * also go to the address cache, so offers naming a district or landmark are placed at once.
 * Downloaded once a month or when the driver is in another city; only a position rounded to about
 * 5 km (to name the city) and the city's box leave the phone.
 */
object CityIndexStore {
    data class City(val name: String, val box: GeoBox, val places: List<CityPlace>)

    private const val FILE = "city_index.json"
    private const val DISTRICTS_FILE = "city_districts.json"
    private const val NAMES_FILE = "city_names.json"
    private const val NAMES_STATE_FILE = "city_names.sha"
    private const val DISTRICTS_STATE_FILE = "city_districts.sha"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val _city = MutableStateFlow<City?>(null)
    /** The loaded city, null until one was downloaded. */
    val city: StateFlow<City?> = _city
    @Volatile private var loaded = false
    @Volatile private var saved: CityIndex.Saved? = null
    @Volatile private var lastCheck = 0L

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)
    private fun districtsFile(context: Context) = File(context.applicationContext.filesDir, DISTRICTS_FILE)
    private fun namesFile(context: Context) = File(context.applicationContext.filesDir, NAMES_FILE)
    @Volatile private var appContext: Context? = null
    /** The stored names file: (city pack id, saved at, body); read from disk once, replaced on download. */
    // Read once, under a lock: the old «read» flag was set before the read finished, so a second thread (the reader
    // and the zone editor) got null and treated the stored file as missing.
    private val names = LoadOnce<Triple<String, Long, String>>()
    private val districts = LoadOnce<Triple<String, Long, List<CityIndex.District>>>()
    /** (city, saved at, places) of the stored names file: counted once per download. */
    @Volatile private var namesCount: Triple<String, Long, Int>? = null

    /** Places in the names file of the driver's current city; 0 when it has none for this city (RegionReport). */
    fun namesInCity(context: Context): Int {
        val pack = MapPackStore.currentCity(context) ?: return 0
        val stored = storedNames(context)?.takeIf { it.first == pack.id } ?: return 0
        namesCount?.takeIf { it.first == stored.first && it.second == stored.second }?.let { return it.third }
        val n = ZoneCacheWarm.cityNameGroups(stored.third)
        namesCount = Triple(stored.first, stored.second, n)
        return n
    }

    /** The outlines in memory for the zone stage (empty until [loadDistricts] read them): an offer never reads the disk. */
    fun loadedDistricts(): List<CityIndex.District> = districts.peek()?.third.orEmpty()

    /** Reads the outlines into memory, off the offer's path (the zone store's start). */
    fun loadDistricts(context: Context) { storedDistricts(context) }

    /** District outlines on the phone (RegionReport). */
    fun districtCount(context: Context): Int = storedDistricts(context)?.third?.size ?: 0

    private fun storedDistricts(context: Context): Triple<String, Long, List<CityIndex.District>>? =
        districts.get { districtsFile(context).takeIf { it.exists() }?.readText()?.let(CityIndex::decodeDistricts) }

    /** The district around a point from the downloaded boundaries: instant and offline; null when none covers it. */
    fun localDistrict(context: Context, lat: Double, lng: Double): CityIndex.District? =
        storedDistricts(context)?.third?.let { CityIndex.districtAround(it, lat, lng) }

    private fun storedNames(context: Context): Triple<String, Long, String>? =
        names.get { namesFile(context).takeIf { it.exists() }?.readText()?.let(ZoneCacheWarm::decodeCityNames) }

    /**
     * The street and place names inside [polygon] from the city's downloaded file: instant and offline, so a
     * zone is ready without the public map servers. Null when the file is missing, for another city, or the
     * zone reaches outside the city's box; the caller then asks the servers as before.
     */
    fun localNames(polygon: List<DoubleArray>): List<app.sabbaq.core.engine.zones.ZoneName>? {
        val context = appContext ?: return null
        val pack = MapPackStore.currentCity(context) ?: return null
        val stored = storedNames(context)?.takeIf { it.first == pack.id } ?: return null
        if (!ZoneCacheWarm.cityCovers(pack.bbox, polygon)) return null
        return runCatching { ZoneCacheWarm.parseCityNames(stored.third, polygon) }.getOrNull()
    }

    /** The stored names file's SHA-256 and the newest manifest SHA its fetch did not match (`names_sha256`, owner 2026-11-22). */
    private fun namesStateFile(context: Context) = File(context.applicationContext.filesDir, NAMES_STATE_FILE)

    private fun namesState(context: Context): Pair<String?, String?> = runCatching {
        val lines = namesStateFile(context).takeIf { it.exists() }?.readLines().orEmpty()
        lines.getOrNull(0)?.takeIf { it.isNotBlank() } to lines.getOrNull(1)?.takeIf { it.isNotBlank() }
    }.getOrDefault(null to null)

    private fun saveNamesState(context: Context, sha: String?, refused: String?) {
        runCatching { app.sabbaq.service.maps.FileWrites.writeAtomic(namesStateFile(context), "${sha.orEmpty()}\n${refused.orEmpty()}") }
    }

    /**
     * Downloads the city's names from Sabbaq's storage when the manifest names another file than the stored one (the
     * manifest is read daily, so a file widened on the server reaches the phone within a day), monthly for a manifest
     * without the names' SHA, and for a new city; false when not reached (retried in the background). A new file
     * refills the driver's zones from it at once ([ZoneWarmer.refillFromCityNames]): the zones take their names when
     * they are warmed, so a file alone changed nothing for zones drawn before it.
     */
    private fun ensureNames(context: Context): Boolean {
        val pack = MapPackStore.currentCity(context) ?: return true
        val stored = storedNames(context)
        val (storedSha, refusedSha) = namesState(context)
        val now = System.currentTimeMillis()
        if (!app.sabbaq.core.maps.MapPacks.namesNeedDownload(pack.id, pack.names_sha256, stored?.first, storedSha, refusedSha, stored?.second, now)) return true
        val body = MapPackStore.names(pack.id, pack.names_sha256) ?: return false
        val sha = sha256(body)
        // The manifest names a file the storage does not serve yet: keep what is stored (or take this one when nothing
        // is) and wait for the next manifest rather than fetching the same file every ten minutes.
        if (pack.names_sha256 != null && sha != pack.names_sha256 && stored?.first == pack.id) {
            saveNamesState(context, storedSha, pack.names_sha256)
            return true
        }
        val written = runCatching { app.sabbaq.service.maps.FileWrites.writeAtomic(namesFile(context), ZoneCacheWarm.encodeCityNames(pack.id, now, body)) }.getOrDefault(false)
        names.set(Triple(pack.id, now, body))
        // The new SHA is recorded only with its file on disk (audit M-09): a failed write (storage full) recorded it
        // anyway, and after a restart the old file passed for the new one, never downloaded again. Unwritten, the file
        // serves from memory now and is fetched again at the next check.
        if (written) saveNamesState(context, sha, if (pack.names_sha256 != null && sha != pack.names_sha256) pack.names_sha256 else null)
        ZoneWarmer.refillFromCityNames()
        TelemetryRepository.regionSoon()
        return true
    }

    private fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** The stored districts file's SHA-256 and the newest manifest SHA its fetch did not match (`districts_sha256`). */
    private fun districtsStateFile(context: Context) = File(context.applicationContext.filesDir, DISTRICTS_STATE_FILE)

    private fun districtsState(context: Context): Pair<String?, String?> = runCatching {
        val lines = districtsStateFile(context).takeIf { it.exists() }?.readLines().orEmpty()
        lines.getOrNull(0)?.takeIf { it.isNotBlank() } to lines.getOrNull(1)?.takeIf { it.isNotBlank() }
    }.getOrDefault(null to null)

    private fun saveDistrictsState(context: Context, sha: String?, refused: String?) {
        runCatching { app.sabbaq.service.maps.FileWrites.writeAtomic(districtsStateFile(context), "${sha.orEmpty()}\n${refused.orEmpty()}") }
    }

    /**
     * Downloads the city's district boundaries when the manifest names another file than the stored one (within the
     * day, as the names file), monthly for a manifest without its SHA, and for a new city; false when not reached
     * (retried in the background).
     */
    private suspend fun ensureDistricts(context: Context, city: String, box: GeoBox): Boolean {
        val stored = storedDistricts(context)
        // The driver's city pack by itself (audit 28 C-01: its id «riyadh» was compared with the city's Arabic name
        // «الرياض», never equal, so no phone ever took the prebuilt districts file and every one asked Overpass).
        // Stored under the pack's id, as the names file is; a city without a pack keeps its name.
        val pack = MapPackStore.currentCity(context)
        val cityKey = pack?.id ?: city
        val (storedSha, refusedSha) = districtsState(context)
        val wanted = pack?.districts_sha256
        val fresh = stored != null && stored.first == cityKey && stored.third.isNotEmpty() &&
            !app.sabbaq.core.maps.MapPacks.namesNeedDownload(cityKey, wanted, stored.first, storedSha, refusedSha, stored.second, System.currentTimeMillis())
        if (fresh) return true
        // Sabbaq's storage first: the city's prebuilt file arrives in seconds; the public map servers
        // (22-40 s, often nothing) stay the fallback for a city without one.
        val body = pack?.let { MapPackStore.districts(it.id, wanted) }
        val bodySha = body?.let(::sha256)
        if (wanted != null && bodySha != null && bodySha != wanted && stored?.first == cityKey && stored.third.isNotEmpty()) {
            // The manifest names a file the storage does not serve yet: keep the stored one until the next manifest.
            saveDistrictsState(context, storedSha, wanted)
            return true
        }
        val list = body?.let(CityIndex::decodeDistricts)?.third.orEmpty()
            .ifEmpty {
                val body = ZoneWarmer.overpassBody(CityIndex.districtsQuery(box), readTimeoutMs = 90_000) ?: return false
                if (CityIndex.overpassGaveUp(body)) return false
                CityIndex.parseDistricts(body)
            }
        if (list.isEmpty()) return false
        // Saved under the city's name and the download time, so a stored file is kept a month whatever its build date.
        val now = System.currentTimeMillis()
        val written = runCatching { app.sabbaq.service.maps.FileWrites.writeAtomic(districtsFile(context), CityIndex.encodeDistricts(cityKey, now, list)) }.getOrDefault(false)
        districts.set(Triple(cityKey, now, list))
        // As the names file: the SHA only with its file on disk (audit M-09).
        // Refused only when the file came and did not match (audit 28 M-05: storage out of reach for a moment, the
        // public map servers answering, marked the city's file refused until the next manifest).
        if (written) saveDistrictsState(context, bodySha, if (wanted != null && bodySha != null && bodySha != wanted) wanted else null)
        TelemetryRepository.regionSoon()
        return true
    }

    /** The stored city, read from disk once. */
    private fun load(context: Context): CityIndex.Saved? {
        if (loaded) return saved
        // Read once, and marked read only after: a second thread waits for the file instead of finding nothing (A2-18).
        synchronized(this) {
            if (!loaded) {
                saved = runCatching { file(context).takeIf { it.exists() }?.readText()?.let(CityIndex::decode) }.getOrNull()
                saved?.let { _city.value = City(it.city, it.box, it.places) }
                loaded = true
            }
        }
        return saved
    }

    /**
     * Loads the stored city and, at most every 10 minutes, downloads it again in the background
     * when it is a month old or the driver is in another city.
     */
    fun ensure(context: Context) {
        val app = context.applicationContext
        appContext = app
        // The elapsed clock, as MapPackStore.ensure (audit F-02: a wall clock set back held the check for as long).
        val now = android.os.SystemClock.elapsedRealtime()
        if (loaded && !ElapsedGate.due(lastCheck, now, 10 * 60_000L)) return
        lastCheck = now
        // The city's names, districts or index not reached: asked again in the background (owner, 2026-11-11).
        scope.launch {
            if (!refresh(app, force = false)) BackgroundRetry.retry("city_index") { refresh(app, force = false) }
        }
    }

    /** Returns true when a fresh index is in place. */
    suspend fun refresh(context: Context, force: Boolean): Boolean = withContext(Dispatchers.IO) {
        val stored = load(context)
        val here = ZoneStore.driverLocation() ?: return@withContext stored != null
        if (!force && !CityIndex.stale(stored, here[0], here[1], System.currentTimeMillis())) {
            if (stored == null || !lock.tryLock()) return@withContext stored != null
            return@withContext try { ensureDistricts(context, stored.city, stored.box) and ensureNames(context) } finally { lock.unlock() }
        }
        if (!lock.tryLock()) return@withContext false
        try {
            // Sabbaq's own files for the city pack first, whatever the public map servers do (audit 28 H-07: the names and
            // districts waited on Overpass, often 40 s and nothing, though their files were seconds away).
            val pack = MapPackStore.currentCity(context)
            val ownFiles = pack?.let { p ->
                ensureNames(context) and ensureDistricts(context, p.id, stored?.box ?: GeoBox(p.south, p.west, p.north, p.east))
            }
            val (name, box) = cityAround(here[0], here[1]) ?: return@withContext ownFiles == true
            val body = ZoneWarmer.overpassBody(CityIndex.overpassQuery(box), readTimeoutMs = 90_000) ?: return@withContext ownFiles == true
            val places = CityIndex.parse(body)
            if (places.isEmpty()) return@withContext false
            val now = System.currentTimeMillis()
            runCatching { app.sabbaq.service.maps.FileWrites.writeAtomic(file(context), CityIndex.encode(name, box, now, places)) }
            saved = CityIndex.Saved(name, box, now, places)
            _city.value = City(name, box, places)
            ZoneStore.addWarmed(CityIndex.cacheEntries(places, ZoneStore.cache().keys), "warm_city")
            ensureDistricts(context, name, box) and ensureNames(context)
        } finally {
            lock.unlock()
        }
    }

    /** Instant suggestions from the downloaded city. */
    fun suggestLocal(text: String, limit: Int = 8): List<CityPlace> =
        _city.value?.let { CityIndex.suggest(it.places, text, ZoneStore.driverLocation(), limit) }.orEmpty()

    /**
     * Photon (komoot's OpenStreetMap search, built for type-ahead; Nominatim forbids it) inside the
     * city's box: the typed text and the box are sent.
     */
    suspend fun suggestRemote(text: String, limit: Int = 6): List<CityPlace> = suggestRemoteAnswer(text, limit).places

    /** The places, and whether the search server answered at all (an empty answer is «nothing found», no answer is «unreachable»). */
    data class RemoteAnswer(val places: List<CityPlace>, val reached: Boolean)

    suspend fun suggestRemoteAnswer(text: String, limit: Int = 6): RemoteAnswer = withContext(Dispatchers.IO) {
        val q = text.trim()
        if (q.length < 2) return@withContext RemoteAnswer(emptyList(), true)
        val box = _city.value?.box
        val near = ZoneStore.driverLocation()
        val url = buildString {
            append("https://photon.komoot.io/api/?limit=").append(limit).append("&q=").append(URLEncoder.encode(q, "UTF-8"))
            box?.let { append("&bbox=${it.west},${it.south},${it.east},${it.north}") }
            near?.let { append("&lat=${round(it[0])}&lon=${round(it[1])}") }
        }
        val body = runCatching { ZoneWarmer.get(url, 6_000) }.getOrNull()
        val places = body?.let { runCatching { CityIndex.parsePhoton(it) }.getOrNull() }.orEmpty()
        RemoteAnswer(if (box == null) places else places.filter { p -> box.contains(p.points[0][0], p.points[0][1]) }, body != null)
    }

    /** A district's boundary as zone corners (`osm` "R123"), from Nominatim. */
    /** «استخدم حدود …»: the corners, or why there are none (none mapped, or the map servers did not answer). */
    sealed interface Outline {
        data class Found(val corners: List<DoubleArray>) : Outline
        data object NotMapped : Outline
        data object Unreachable : Outline
    }

    suspend fun outlineOf(context: Context, osm: String, name: String, lat: Double, lng: Double): Outline = withContext(Dispatchers.IO) {
        localDistrict(context, lat, lng)?.let { return@withContext Outline.Found(it.ring) }
        val direct = outline(osm, lat, lng, withDistrict = false)
        if (direct.size >= 3) return@withContext Outline.Found(direct)
        // By name near the point: quick, and enough wherever the search service maps the district.
        val searched = runCatching { ZoneWarmer.get(CityIndex.polygonSearchUrl(name, lat, lng), 10_000) }.getOrNull()
            ?.let { CityIndex.polygonAround(it, lat, lng) }.orEmpty()
        if (searched.size >= 3) return@withContext Outline.Found(searched)
        val body = ZoneWarmer.overpassFirst(CityIndex.containingDistrictQuery(lat, lng)) ?: return@withContext Outline.Unreachable
        CityIndex.containingDistrict(body)?.second?.takeIf { it.size >= 3 }?.let { Outline.Found(it) }
            ?: if (CityIndex.overpassGaveUp(body)) Outline.Unreachable else Outline.NotMapped
    }

    private suspend fun outline(osm: String, lat: Double, lng: Double, withDistrict: Boolean = true): List<DoubleArray> = withContext(Dispatchers.IO) {
        if (!OSM_ID.matches(osm)) return@withContext emptyList()
        // A district searched by name is often only a point (a node has no boundary): the boundary
        // is then the district relation that contains that point.
        val mapped = if (osm.startsWith("N")) emptyList() else runCatching {
            ZoneWarmer.get("https://nominatim.openstreetmap.org/lookup?osm_ids=$osm&format=json&polygon_geojson=1&polygon_threshold=0.0003", 10_000)
        }.getOrNull()?.let { body ->
            val first = runCatching { (json.parseToJsonElement(body) as JsonArray).firstOrNull() as? JsonObject }.getOrNull()
            CityIndex.outline(first?.get("geojson") as? JsonObject)
        }.orEmpty()
        mapped.takeIf { it.size >= 3 } ?: if (withDistrict) containingDistrict(lat, lng)?.second.orEmpty() else emptyList()
    }

    /** The district boundary around a point, from the map's administrative areas; null when none is mapped. */
    private suspend fun containingDistrict(lat: Double, lng: Double): Pair<String, List<DoubleArray>>? = withContext(Dispatchers.IO) {
        val body = ZoneWarmer.overpassFirst(CityIndex.containingDistrictQuery(lat, lng)) ?: return@withContext null
        CityIndex.containingDistrict(body)
    }

    /** «حيّي الحالي»: the district at the point, its name and boundary (empty when it has none mapped). */
    suspend fun districtAt(lat: Double, lng: Double): Pair<String, List<DoubleArray>>? = withContext(Dispatchers.IO) {
        val body = runCatching {
            ZoneWarmer.get("https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lng&format=jsonv2&zoom=14&polygon_geojson=1&polygon_threshold=0.0003&accept-language=ar,en", 10_000)
        }.getOrNull() ?: return@withContext null
        val o = runCatching { json.parseToJsonElement(body) as JsonObject }.getOrNull() ?: return@withContext null
        val address = o["address"] as? JsonObject
        val name = listOf("suburb", "neighbourhood", "quarter", "city_district").firstNotNullOfOrNull { k ->
            address?.get(k)?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        } ?: o["name"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
        val mapped = CityIndex.outline(o["geojson"] as? JsonObject)
        if (mapped.size >= 3) return@withContext name to mapped
        // The district is often mapped only as a point: take the administrative district around the driver.
        containingDistrict(lat, lng)?.let { (_, ring) -> name to ring } ?: (name to mapped)
    }

    private suspend fun cityAround(lat: Double, lng: Double): Pair<String, GeoBox>? {
        val body = runCatching {
            ZoneWarmer.get("https://nominatim.openstreetmap.org/reverse?lat=${round(lat)}&lon=${round(lng)}&format=jsonv2&zoom=10&accept-language=ar,en", 10_000)
        }.getOrNull() ?: return null
        return CityIndex.cityFromReverse(body)
    }

    /** About 5 km: enough to name the city, never the driver's street. */
    private fun round(v: Double) = Math.round(v * 20.0) / 20.0

    /**
     * «موقعي الحالي»: a fresh fix (up to 10 s), saved for the zones; the newest known one when
     * none comes. Null without the location permission or any fix.
     */
    @SuppressLint("MissingPermission")
    suspend fun freshLocation(context: Context): DoubleArray? {
        if (!DriverLocationTracker.hasPermission(context)) return null
        val m = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { runCatching { m.isProviderEnabled(it) }.getOrDefault(false) }
        // Every enabled provider at once, the first answer wins (audit 28 M-06: GPS alone was asked, so indoors the
        // driver waited the full 10 s though the network answers in a moment; with approximate location only GPS threw
        // and nothing was tried; below Android 11 no live fix was asked at all). One provider refusing leaves the others.
        var fix: Location? = if (providers.isEmpty()) null else withTimeoutOrNull(10_000L) {
            suspendCancellableCoroutine<Location?> { cont ->
                val left = java.util.concurrent.atomic.AtomicInteger(providers.size)
                val cleanups = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
                fun done(loc: Location?) {
                    if (loc == null && left.decrementAndGet() > 0) return
                    if (cont.isActive) { cont.resume(loc); cleanups.forEach { runCatching { it() } } }
                }
                cont.invokeOnCancellation { cleanups.forEach { runCatching { it() } } }
                for (provider in providers) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val signal = android.os.CancellationSignal()
                            cleanups += { signal.cancel() }
                            m.getCurrentLocation(provider, signal, context.mainExecutor) { loc -> done(loc) }
                        } else {
                            val listener = object : android.location.LocationListener {
                                override fun onLocationChanged(location: Location) = done(location)
                                @Deprecated("Deprecated in Java")
                                override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) = Unit
                                override fun onProviderEnabled(p: String) = Unit
                                override fun onProviderDisabled(p: String) = done(null)
                            }
                            cleanups += { m.removeUpdates(listener) }
                            m.requestLocationUpdates(provider, 0L, 0f, listener, android.os.Looper.getMainLooper())
                        }
                    }.onFailure { done(null) }
                }
            }
        }
        var fixAt = System.currentTimeMillis()
        if (fix == null) {
            // A remembered fix keeps its own age, and one older than the tracker accepts (30 minutes) is not taken.
            val now = android.os.SystemClock.elapsedRealtimeNanos()
            fix = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { runCatching { m.getLastKnownLocation(it) }.getOrNull() }
                .filter { (now - it.elapsedRealtimeNanos) / 1_000_000L <= 30 * 60_000L }
                .maxByOrNull { it.elapsedRealtimeNanos }
            fix?.let { fixAt = System.currentTimeMillis() - (now - it.elapsedRealtimeNanos) / 1_000_000L }
        }
        return fix?.takeIf { app.sabbaq.core.engine.zones.FixChoice.usable(it.latitude, it.longitude) }?.let {
            ZoneStore.saveDriverLocation(it.latitude, it.longitude, fixAt)
            doubleArrayOf(it.latitude, it.longitude)
        } ?: ZoneStore.driverLocation()
    }
}

/** Compiled once, not on every call (Gemini 279 #68). */
private val OSM_ID = Regex("^[NWR][0-9]{1,12}$")
