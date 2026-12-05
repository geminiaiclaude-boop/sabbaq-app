package app.sabbaq.service.maps

import app.sabbaq.fleet.BackgroundRetry
import android.content.Context
import android.content.SharedPreferences
import app.sabbaq.BuildConfig
import app.sabbaq.core.maps.MapManifest
import app.sabbaq.core.maps.MapPack
import app.sabbaq.core.maps.MapPacks
import app.sabbaq.service.zones.ZoneStore
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** One value remembered for its key: computed again only for another key or after [clear]. */
class KeyedMemo<K, V> {
    private class Entry<K, V>(val key: K, val value: V)
    @Volatile private var entry: Entry<K, V>? = null
    private val generation = java.util.concurrent.atomic.AtomicLong()

    fun get(key: K, compute: () -> V): V {
        entry?.let { if (it.key == key) return it.value }
        // A value computed across a [clear] (from the list it replaced) is returned but not remembered (audit F-08).
        val g = generation.get()
        return compute().also { if (generation.get() == g) entry = Entry(key, it) }
    }

    fun clear() { generation.incrementAndGet(); entry = null }
}

/**
 * The driver's offline city map: Sabbaq's own Storage lists every Saudi city's PMTiles archive in
 * `maps/sa/manifest.json`; the archive of the city the driver is in is downloaded once (Wi-Fi or
 * mobile data), checked against the manifest's size and SHA-256, and replaced by a newer build
 * at most once a month. The map then works fully offline. Nothing about the driver is sent: the
 * city is chosen on the phone.
 */
object MapPackStore {
    sealed interface Status {
        data object Idle : Status
        data class Downloading(val pack: MapPack, val done: Long) : Status
        data class Ready(val pack: MapPack, val file: File) : Status
        data class Failed(val reason: String) : Status
    }

    private const val PREFS = "sabbaq_maps"
    private const val KEY_ID = "pack_id"
    private const val KEY_FILE = "pack_file"
    private const val KEY_SHA = "pack_sha"
    /** The city the driver chose while no position was known, per country (Gemini 279 #40). */
    private const val KEY_MANUAL = "manual_city"
    private const val KEY_AT = "pack_at"
    private const val KEY_MANIFEST_AT = "manifest_at"
    private const val KEEP = 2

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status
    @Volatile private var lastCheck = 0L
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    }

    /**
     * The account's country folder in the bucket (audit 29 H-06: every phone read Saudi Arabia's, so a Jordanian driver
     * never had a city): the server's word (zone policy), else Saudi Arabia, the folder every phone read before.
     */
    fun country(): String = if (runCatching { app.sabbaq.fleet.ZonePolicyRepository.country() }.getOrNull()?.uppercase() == "JO") "jo" else "sa"

    private fun base() = BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1/object/public/maps/${country()}/"

    /** Each country's list in its own file; Saudi Arabia's keeps the name it always had. */
    private fun manifestFile(context: Context) = country().let { c -> File(dir(context), if (c == "sa") "manifest.json" else "manifest-$c.json") }
    private fun manifestAtKey() = country().let { c -> if (c == "sa") KEY_MANIFEST_AT else "${KEY_MANIFEST_AT}_$c" }
    private fun dir(context: Context) = File(context.applicationContext.filesDir, "maps").apply { mkdirs() }
    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The stored archive of the driver's city, when one is in place. */
    fun stored(context: Context): Pair<MapPack, File>? {
        val p = prefs(context)
        val file = File(dir(context), p.getString(KEY_FILE, null) ?: return null)
        if (!file.isFile) return null
        val manifest = cachedManifest(context) ?: return null
        val pack = manifest.packs.firstOrNull { it.id == p.getString(KEY_ID, null) && it.file == file.name }
            ?: manifest.packs.firstOrNull { it.id == p.getString(KEY_ID, null) }?.copy(file = file.name)
            ?: return null
        return pack to file
    }

    /** True when the offline map of the city the driver is in now is on the phone (RegionReport). */
    fun hasCityMap(context: Context): Boolean {
        val here = currentCity(context) ?: return false
        return stored(context)?.first?.id == here.id
    }

    /** Checks at most every 10 minutes, in the background, whether the driver's city must be downloaded. */
    fun ensure(context: Context, force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        // [force]: the driver's own «try again» (audit 28 H-09: the 10-minute gate made the button do nothing).
        if (!force && !app.sabbaq.service.ElapsedGate.due(lastCheck, now, 10 * 60_000L)) return
        lastCheck = now
        val app = context.applicationContext
        // The cities list or the city's map not reached: asked again in the background (owner, 2026-11-11).
        scope.launch {
            if (refresh(app) is Status.Failed) BackgroundRetry.retry("map_pack") { refresh(app) !is Status.Failed }
        }
    }

    suspend fun refresh(context: Context): Status = withContext(Dispatchers.IO) {
        if (!lock.tryLock()) return@withContext _status.value
        try {
            // A new attempt is not the last one's failure (audit 28 F-03: «could not be downloaded» stayed on screen while
            // the list was being asked again).
            if (_status.value is Status.Failed) idleOrReady(context)
            val manifest = manifest(context) ?: return@withContext stored(context)?.let { Status.Ready(it.first, it.second) }
                .also { if (it != null) _status.value = it } ?: Status.Failed("manifest").also { _status.value = it }
            val wanted = MapPacks.chosen(manifest, ZoneStore.driverLocation(), manualCity(context)) ?: return@withContext idleOrReady(context)
            val p = prefs(context)
            val sameCity = p.getString(KEY_ID, null) == wanted.id
            val have = File(dir(context), p.getString(KEY_FILE, "") ?: "")
            if (sameCity && have.isFile && !MapPacks.needsDownload(wanted, p.getString(KEY_SHA, null), p.getLong(KEY_AT, 0L).takeIf { it > 0 }, System.currentTimeMillis())) {
                return@withContext Status.Ready(wanted, have).also { _status.value = it }
            }
            val cached = File(dir(context), wanted.file)
            val file = if (cached.isFile && cached.length() == wanted.bytes && sha256(cached) == wanted.sha256) cached
                else download(context, wanted) ?: return@withContext (_status.value as? Status.Failed ?: Status.Failed("download")).also { _status.value = it }
            p.edit().putString(KEY_ID, wanted.id).putString(KEY_FILE, file.name).putString(KEY_SHA, wanted.sha256)
                .putLong(KEY_AT, System.currentTimeMillis()).apply()
            prune(context, file)
            TelemetryRepository.regionSoon()
            Status.Ready(wanted, file).also { _status.value = it }
        } finally {
            lock.unlock()
        }
    }

    private fun idleOrReady(context: Context): Status =
        (stored(context)?.let { Status.Ready(it.first, it.second) } ?: Status.Idle).also { _status.value = it }

    /** The server's list, read again once a day; the stored copy when the server cannot be reached. */
    private fun manifest(context: Context): MapManifest? {
        val p = prefs(context)
        val file = manifestFile(context)
        // A clock set back is no fresher list (audit F-02): an age below zero is due.
        if (file.isFile && System.currentTimeMillis() - p.getLong(manifestAtKey(), 0L) in 0 until MapPacks.MANIFEST_TTL_MS) {
            // An unreadable file is a missing one (M-07: the exception ended the caller's retry loop unseen).
            runCatching { MapPacks.parse(file.readText()) }.getOrNull()?.let { return it }
        }
        val fresh = runCatching {
            http.newCall(Request.Builder().url(base() + "manifest.json").build()).execute().use { r -> FileWrites.boundedText(r, 512L * 1024) }
        }.getOrNull()
        val parsed = fresh?.let(MapPacks::parse)
        if (parsed != null) {
            // The stored list is replaced whole or kept (audit A2-10: a failed rename went unseen), and read afresh.
            // The day's wait starts only with the list on disk (audit M-09); unwritten, the next ask fetches it again.
            if (runCatching { FileWrites.writeAtomic(file, fresh) }.getOrDefault(false)) p.edit().putLong(manifestAtKey(), System.currentTimeMillis()).apply()
            manifestMemo = null
            cityMemo.clear()
            return parsed
        }
        return cachedManifest(context)
    }

    @Volatile private var manifestMemo: Pair<Long, MapManifest?>? = null

    private fun cachedManifest(context: Context): MapManifest? {
        val file = manifestFile(context).takeIf { it.isFile } ?: return null
        // Its time, size and country: a list rewritten within the same second, or the other country's, is not taken for
        // the stored one.
        val stamp = (file.lastModified() * 31 + file.length()) * 31 + file.name.hashCode()
        manifestMemo?.let { (at, m) -> if (at == stamp) return m }
        return runCatching { MapPacks.parse(file.readText()) }.getOrNull().also { manifestMemo = stamp to it }
    }

    /** A city pack's name in the app's language from the stored list (the driver page shows the city a phone reports). */
    fun cityName(context: Context, id: String?): String? {
        val pack = cachedManifest(context)?.packs?.firstOrNull { it.id == id } ?: return null
        return if (app.sabbaq.LocaleManager.isArabic()) pack.name_ar else pack.name_en
    }

    /** The city map pack the driver is in (its id names the city of the default zones), from the stored list. */
    fun currentCity(context: Context): MapPack? {
        val here = ZoneStore.driverLocation()
            ?: return manualCity(context)?.let { id -> cachedManifest(context)?.packs?.firstOrNull { it.id == id } }
        // Asked on every settings merge, on the main thread: no file is touched again until the position or the list changes.
        // Keyed to about 100 m: every fix no longer walks the list again (audit A2-23).
        // A change of country is another list (H-06).
        country().let { c -> if (c != memoCountry) { cityMemo.clear(); memoCountry = c } }
        return cityMemo.get(Math.round(here[0] * 1000.0) / 1000.0 to Math.round(here[1] * 1000.0) / 1000.0) {
            cachedManifest(context)?.let { MapPacks.packFor(it, here[0], here[1]) }
        }
    }

    /** The city the driver picked for this country, or null. */
    fun manualCity(context: Context): String? = prefs(context).getString("${KEY_MANUAL}_${country()}", null)

    /**
     * The driver's own city while their position is unknown: its map, street names, districts and ready places follow
     * at once; a known position still decides ([MapPacks.chosen]). Null clears the choice.
     */
    fun setManualCity(context: Context, id: String?) {
        prefs(context).edit().apply { if (id == null) remove("${KEY_MANUAL}_${country()}") else putString("${KEY_MANUAL}_${country()}", id) }.apply()
        ensure(context, force = true)
        app.sabbaq.telemetry.TelemetryRepository.regionSoon()
    }

    /** The cities of the driver's country, from the stored list or the server. */
    suspend fun cities(context: Context): List<MapPack> = storedOrFetchedManifest(context)?.packs.orEmpty()

    private val cityMemo = KeyedMemo<Pair<Double, Double>, MapPack?>()
    @Volatile private var memoCountry: String? = null

    /**
     * The city's district boundaries built with the monthly maps (scripts/maps/build_districts.py),
     * in CityIndex.encodeDistricts' format; null when not published yet or unreachable.
     */
    fun districts(packId: String, version: String? = null): String? {
        if (!PACK_ID.matches(packId)) return null
        // `?v=` the manifest's SHA: a cached copy of the older file is never served for the new one.
        val url = base() + "districts/$packId.json" + (version?.takeIf { PACK_SHA.matches(it) }?.let { "?v=$it" } ?: "")
        return runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r -> FileWrites.boundedText(r, 4L * 1024 * 1024) }
        }.getOrNull()
    }

    /**
     * The city's street and place names (scripts/maps/build_street_names.py), or null when it has none yet. [version] is
     * the manifest's SHA of the file: asked as `?v=` so a cached copy of the older file is never served for the new one.
     */
    fun names(packId: String, version: String? = null): String? {
        if (!PACK_ID.matches(packId)) return null
        val query = version?.takeIf { PACK_SHA.matches(it) }?.let { "?v=$it" }.orEmpty()
        return runCatching {
            // Bounded while it streams (audit A2-10: the whole body was read before its size was looked at).
            http.newCall(Request.Builder().url(base() + "names/$packId.json$query").build()).execute().use { r -> FileWrites.boundedText(r, 24L * 1024 * 1024) }
        }.getOrNull()?.takeIf { it.trimStart().startsWith("{") }
    }

    /**
     * The list of cities as this phone has it, read from the server when not stored yet (audit 23 A-13: a neutral
     * reader; the administration's city choice is built on it in its own app).
     */
    /**
     * Another country's list, read from the server and not stored (audit 29 H-06: the administration chooses a zone's city
     * among the zone's country's cities, not its own phone's). Null when it cannot be read or holds no city.
     */
    suspend fun manifestOf(country: String): MapManifest? = withContext(Dispatchers.IO) {
        if (country !in setOf("sa", "jo")) return@withContext null
        val url = BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1/object/public/maps/$country/manifest.json"
        runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) FileWrites.boundedText(r, 512L * 1024) else null }
        }.getOrNull()?.let(MapPacks::parse)
    }

    suspend fun storedOrFetchedManifest(context: Context): MapManifest? = withContext(Dispatchers.IO) {
        cachedManifest(context) ?: manifest(context)
    }

    /** Resumes a partial download, then accepts the file only with the manifest's size and SHA-256. */
    private fun download(context: Context, pack: MapPack): File? {
        val d = dir(context)
        val part = File(d, pack.file + ".part")
        if (part.length() > pack.bytes) part.delete()
        // What is still to come, and a margin (F-03: twice the whole file was asked even with most of it downloaded).
        if (d.usableSpace < (pack.bytes - part.length()).coerceAtLeast(0L) + 16L * 1024 * 1024) { _status.value = Status.Failed("space"); return null }
        var resumedBadly = false
        repeat(3) {
            val from = part.length()
            _status.value = Status.Downloading(pack, from)
            val ok = runCatching {
                val req = Request.Builder().url(base() + pack.file).apply { if (from > 0) header("Range", "bytes=$from-") }.build()
                http.newCall(req).execute().use { r ->
                    // A resumed part is the server's file from where it stopped, of the manifest's length (audit A2-10).
                    // A 206 without Content-Range proves no range (audit M-09): the part starts again.
                    val append = from > 0 && r.code == 206 &&
                        r.header("Content-Range")?.let { it.startsWith("bytes $from-") && it.endsWith("/${pack.bytes}") } == true
                    if (from > 0 && r.code == 206 && !append) { part.delete(); return@use false }
                    if (!r.isSuccessful) return@use false
                    val body = r.body ?: return@use false
                    var tooLong = false
                    FileOutputStream(part, append).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            var done = if (append) from else 0L
                            var lastReport = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (done > pack.bytes) { tooLong = true; break }
                                if (done - lastReport > 512 * 1024) { lastReport = done; _status.value = Status.Downloading(pack, done) }
                            }
                        }
                    }
                    !tooLong
                }
            }.getOrDefault(false)
            if (ok && part.length() == pack.bytes) {
                if (sha256(part) != pack.sha256) {
                    part.delete()
                    // A resumed file may join two builds: once more from the start, then it is refused.
                    if (from > 0 && !resumedBadly) { resumedBadly = true; return@repeat }
                    _status.value = Status.Failed("checksum"); return null
                }
                val file = File(d, pack.file)
                // rename(2) replaces the old map in one step; it is deleted first only where the rename cannot replace
                // it (audit M-09: deleted first, a failed rename or a kill between left the driver with no map).
                if (part.renameTo(file)) return file
                file.delete()
                return if (part.renameTo(file)) file else null
            }
            if (part.length() >= pack.bytes) part.delete()
        }
        _status.value = Status.Failed("download")
        return null
    }

    /** Keeps the current archive and the one before it (a driver going back and forth), nothing else. */
    private fun prune(context: Context, current: File) {
        val archives = dir(context).listFiles { f -> f.name.endsWith(".pmtiles") }.orEmpty().sortedByDescending { it.lastModified() }
        archives.filter { it != current }.drop(KEEP - 1).forEach { it.delete() }
        dir(context).listFiles { f -> f.name.endsWith(".part") && !f.name.startsWith(current.name) }.orEmpty()
            .filter { System.currentTimeMillis() - it.lastModified() > 7L * 24 * 60 * 60 * 1000 }.forEach { it.delete() }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Compiled once, not on every call (Gemini 279 #68). */
private val PACK_ID = Regex("^[a-z0-9_-]{1,40}$")
private val PACK_SHA = Regex("^[0-9a-f]{64}$")
