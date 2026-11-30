package app.sabbaq.fleet

import kotlinx.coroutines.sync.withLock
import android.content.Context
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.zones.SharedZones
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.notifications.NotificationTemplates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * What the administration sets for the driver's zones (migration 0017): the shared exclude zones of
 * the driver's country, applied as a default exclude list the driver may switch off for themselves,
 * how far such a zone may be and still apply, and how many own zones may be on at once. Cached on
 * the device so it keeps applying offline.
 */
object ZonePolicyRepository {
    data class Policy(
        val version: Int = 0,
        val country: String? = null,
        val zonesJson: String = "[]",
        /** 0 = no limit. */
        val maxActiveZones: Int = 0,
        val proximityKm: Double = 0.0,
        /** The administration's own ready-zone tabs (0121), as SharedZones.customCategories reads them. */
        val categoriesJson: String = "[]",
    )

    private const val PREFS = "sabbaq_fleet"
    private const val KEY_POLICY = "zone_policy_v1"
    private const val KEY_ANNOUNCED = "zone_policy_announced"
    private const val KEY_ANNOUNCED_LIST = "zone_policy_announced_list"

    @Volatile private var appContext: Context? = null
    private val state = MutableStateFlow(Policy())
    val policy: StateFlow<Policy> = state.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_POLICY, null)
            ?.let { runCatching { Json.parseToJsonElement(it) as JsonObject }.getOrNull() }
            ?.let { state.value = parse(it) }
    }

    /** The driver's city (its map pack id), or null while the location or the city list is unknown. */
    fun city(): String? = appContext?.let { MapPackStore.currentCity(it)?.id }

    /**
     * The driver's settings with the shared zones applied: of their city's and the country-wide ones (all of the
     * country while the city is unknown), only those the driver switched on one by one; none by default.
     */
    fun applyTo(config: EngineConfig, city: String? = city()): EngineConfig {
        val p = state.value
        val zones = SharedZones.onlyOn(SharedZones.forCity(p.zonesJson, city), config.globalDestExcludeOnJson)
        if (zones == config.globalDestExcludeZonesJson && p.proximityKm == config.globalZoneProximityKm) return config
        return config.copy(globalDestExcludeZonesJson = zones, globalZoneProximityKm = p.proximityKm)
    }

    /** The administration's ready zones listed on the phone for [city] (all of the country while it is unknown). */
    /** The account's country as the server knows it (`SA`, `JO`), or null before its first answer. */
    fun country(): String? = state.value.country

    fun readyInCity(city: String?): Int = ZoneGeo.count(SharedZones.forCity(state.value.zonesJson, city))

    /** True when the server answered (the fleet refresh retries in the background otherwise). */
    suspend fun refresh(): Boolean = refreshing.withLock {
        val asked = generation.get()
        val o = SupabaseClient.zonePolicy().getOrNull() ?: return@withLock false
        // Signed out while the server answered (audit 28 M-08): the last account's policy is not applied nor announced.
        if (asked != generation.get()) return@withLock false
        val p = parse(o)
        state.value = p
        TelemetryRepository.regionSoon()
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return@withLock true
        // «تمت إضافة مناطق استثناء جديدة»: once per published version that holds zones; one write for both keys.
        val announced = prefs.getInt(KEY_ANNOUNCED, 0)
        // The version counts both countries' saves (audit 29 F-02): a Jordanian list saved told every Saudi driver of
        // «new zones». Announced only when this driver's own list changed since the last announcement.
        val listKey = p.zonesJson.hashCode().toString()
        val listChanged = prefs.getString(KEY_ANNOUNCED_LIST, null) != listKey
        val edit = prefs.edit().putString(KEY_POLICY, o.toString())
        if (p.version > announced) edit.putInt(KEY_ANNOUNCED, p.version).putString(KEY_ANNOUNCED_LIST, listKey)
        edit.apply()
        if (p.version > announced && listChanged && p.zonesJson != "[]") {
            NotificationCenter.post(NotificationTemplates.newSharedZones(p.version, System.currentTimeMillis()))
        }
        true
    }

    /** Moved on by [forget], so an answer asked for before it belongs to no one. */
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)

    /** The fleet refresh, the retry and the policy push ask together: one answer applied at a time (audit 03 M-06). */
    private val refreshing = kotlinx.coroutines.sync.Mutex()

    /**
     * Signed out: the policy of the account's country goes with it (audit 03 M-06: a Jordanian account signing in
     * offline after a Saudi one applied the Saudi zones until the next answer).
     */
    fun forget() {
        generation.incrementAndGet()
        state.value = Policy()
        // The announced version too (M-08): it is the last country's numbering, so the next account's new zones were
        // announced only once its own version passed the other country's.
        runCatching { appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove(KEY_POLICY)?.remove(KEY_ANNOUNCED)?.remove(KEY_ANNOUNCED_LIST)?.apply() }
    }

    private fun parse(o: JsonObject): Policy = Policy(
        version = o["version"]?.jsonPrimitive?.intOrNull ?: 0,
        country = o["country"]?.jsonPrimitive?.contentOrNull,
        zonesJson = (o["zones"] as? JsonArray)?.toString() ?: "[]",
        // Within what they mean (audit 03 M-06): a negative or endless value from a broken answer is none.
        maxActiveZones = (o["max_active_zones"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0),
        proximityKm = (o["proximity_km"]?.jsonPrimitive?.doubleOrNull ?: 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
        categoriesJson = (o["categories"] as? JsonArray)?.toString() ?: "[]",
    )
}
