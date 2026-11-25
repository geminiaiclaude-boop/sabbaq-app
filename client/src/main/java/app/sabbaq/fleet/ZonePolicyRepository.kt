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
    fun readyInCity(city: String?): Int = ZoneGeo.count(SharedZones.forCity(state.value.zonesJson, city))

    /** True when the server answered (the fleet refresh retries in the background otherwise). */
    suspend fun refresh(): Boolean = refreshing.withLock {
        val o = SupabaseClient.zonePolicy().getOrNull() ?: return@withLock false
        val p = parse(o)
        state.value = p
        TelemetryRepository.regionSoon()
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return@withLock true
        prefs.edit().putString(KEY_POLICY, o.toString()).apply()
        // «تمت إضافة مناطق استثناء جديدة»: once per published version that holds zones.
        if (p.version > prefs.getInt(KEY_ANNOUNCED, 0) && p.zonesJson != "[]") {
            NotificationCenter.post(NotificationTemplates.newSharedZones(p.version, System.currentTimeMillis()))
        }
        if (p.version > prefs.getInt(KEY_ANNOUNCED, 0)) prefs.edit().putInt(KEY_ANNOUNCED, p.version).apply()
        true
    }

    /** The fleet refresh, the retry and the policy push ask together: one answer applied at a time (audit 03 M-06). */
    private val refreshing = kotlinx.coroutines.sync.Mutex()

    /**
     * Signed out: the policy of the account's country goes with it (audit 03 M-06: a Jordanian account signing in
     * offline after a Saudi one applied the Saudi zones until the next answer).
     */
    fun forget() {
        state.value = Policy()
        runCatching { appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove(KEY_POLICY)?.apply() }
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
