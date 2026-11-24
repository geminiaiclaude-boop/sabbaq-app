package app.sabbaq.admin

import app.sabbaq.core.engine.zones.SharedZones
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The administration side of 0017: shared exclude zones per country, the zone limits. */
object AdminZones {
    private val json = Json { ignoreUnknownKeys = true }
    private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-5][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")

    /** The countries the server accepts (`admin_set_global_zones`). */
    val COUNTRIES = listOf("SA", "JO")

    data class Country(val enabled: Boolean = false, val zonesJson: String = "[]")
    data class Policy(val version: Int, val defaultMax: Int, val proximityKm: Double, val countries: Map<String, Country>,
                      /** The administration's own ready-zone tabs (0121). */
                      val categoriesJson: String = "[]")
    data class DriverLimit(val own: Int?, val default: Int, val country: String?)

    /** Zones per country the server accepts (private.zones_ok, migration 0022). */
    const val MAX_ZONES = 500

    suspend fun policy(): Result<Policy> = SupabaseClient.adminRpc("admin_zone_policy").mapCatching { parse(it) }

    /**
     * Saves one country's list over [base], the country as it was loaded: the server refuses «stale_version» when another
     * administrator changed it meanwhile, instead of one save silently overwriting the other (0115, review admin #32).
     */
    suspend fun saveCountry(country: String, enabled: Boolean, zonesJson: String, base: Country): Result<Policy> {
        if (country !in COUNTRIES || !(zonesJson == "[]" || ZoneGeo.hasDrawn(zonesJson))) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        val zones = runCatching { withIds(json.parseToJsonElement(zonesJson) as JsonArray) }.getOrNull() ?: return Result.failure(FeatureException(FeatureFailure.REJECTED))
        val baseZones = runCatching { json.parseToJsonElement(base.zonesJson) as JsonArray }.getOrNull() ?: JsonArray(emptyList())
        return SupabaseClient.adminRpc("admin_set_global_zones", buildJsonObject {
            put("p_country", country); put("p_enabled", enabled); put("p_zones", zones)
            put("p_expected", buildJsonObject { put("enabled", base.enabled); put("zones", baseZones) })
        }).mapCatching { parse(it) }
    }

    /**
     * Every zone with a lasting id (SharedZones.idOf): one it has is kept, a zone without one gets a new one. Drivers'
     * switches follow the id, so a corrected name no longer turns a place off (audit A2-19).
     */
    internal fun withIds(zones: JsonArray): JsonArray = JsonArray(zones.map { e ->
        val o = e as? kotlinx.serialization.json.JsonObject ?: return@map e
        if (app.sabbaq.core.engine.zones.SharedZones.idOf(o).isNotEmpty()) o
        else kotlinx.serialization.json.JsonObject(o + ("id" to kotlinx.serialization.json.JsonPrimitive(
            java.util.UUID.randomUUID().toString().replace("-", "").take(16))))
    })

    /** The limits over [base], the policy as loaded; «stale_version» when another administrator changed them meanwhile. */
    suspend fun saveLimits(defaultMax: Int, proximityKm: Double, base: Policy): Result<Policy> {
        if (defaultMax !in 0..100 || proximityKm !in 0.0..1000.0) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_set_zone_limits", buildJsonObject {
            put("p_default_max", defaultMax); put("p_proximity_km", proximityKm)
            put("p_expected", buildJsonObject { put("default_max_zones", base.defaultMax); put("proximity_km", base.proximityKm) })
        }).mapCatching { parse(it) }
    }

    /**
     * The administration's own ready-zone tabs over [base], the policy as loaded (0121): «stale_version» when another
     * administrator changed them meanwhile, «category_in_use» when a removed tab still holds places.
     */
    suspend fun saveCategories(list: List<SharedZones.Category>, base: Policy): Result<Policy> {
        val valid = list.size <= SharedZones.MAX_CUSTOM_CATEGORIES && list.map { it.id }.toSet().size == list.size &&
            list.all { SharedZones.validCategoryId(it.id) && it.ar.trim().length in 1..SharedZones.MAX_CATEGORY_NAME && it.en.trim().length in 1..SharedZones.MAX_CATEGORY_NAME }
        if (!valid) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        val expected = runCatching { json.parseToJsonElement(base.categoriesJson) as JsonArray }.getOrNull() ?: JsonArray(emptyList())
        return SupabaseClient.adminRpc("admin_set_zone_categories", buildJsonObject {
            put("p_categories", json.parseToJsonElement(SharedZones.writeCategories(list))); put("p_expected", expected)
        }).mapCatching { parse(it) }
    }

    suspend fun driverLimit(driverId: String): Result<DriverLimit> {
        if (!UUID.matches(driverId)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_driver_zone_limit", buildJsonObject { put("p_driver", driverId) }).mapCatching { parseLimit(it) }
    }

    /** [limit] null returns the driver to the default. */
    suspend fun setDriverLimit(driverId: String, limit: Int?): Result<DriverLimit> {
        if (!UUID.matches(driverId) || (limit != null && limit !in 0..100)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_set_driver_zone_limit", buildJsonObject {
            put("p_driver", driverId); put("p_limit", if (limit == null) JsonNull else JsonPrimitive(limit))
        }).mapCatching { parseLimit(it) }
    }

    private fun parse(body: String): Policy {
        val o = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
        val countries = (o["countries"] as? JsonObject).orEmpty().mapValues { (_, v) ->
            val c = v as? JsonObject
            Country(c?.get("enabled")?.jsonPrimitive?.booleanOrNull ?: false, (c?.get("zones") as? JsonArray)?.toString() ?: "[]")
        }
        return Policy(
            version = o["version"]?.jsonPrimitive?.intOrNull ?: 0,
            defaultMax = o["default_max_zones"]?.jsonPrimitive?.intOrNull ?: 0,
            proximityKm = o["proximity_km"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            countries = countries,
            categoriesJson = (o["categories"] as? JsonArray)?.toString() ?: "[]",
        )
    }

    private fun parseLimit(body: String): DriverLimit {
        val o = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
        return DriverLimit((o["own"] as? JsonPrimitive)?.intOrNull, o["default"]?.jsonPrimitive?.intOrNull ?: 0,
            (o["country"] as? JsonPrimitive)?.contentOrNull)
    }
}
