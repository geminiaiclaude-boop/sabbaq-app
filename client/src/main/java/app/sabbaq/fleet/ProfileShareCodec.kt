package app.sabbaq.fleet

import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.LogicMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * A driver's conditions as a code to share in the drivers' groups (audit 33-13): «SBQ1-<crc32>-<deflate, base64url>».
 * Only the fields listed in [FIELDS] go in, so the home point, the tap points, the account and the earnings never do;
 * the zones only when the driver ticks them (their corners are places the driver chose). Reading a code is bounded
 * (64 KB unpacked) and checked (its CRC) before anything of it is used.
 */
object ProfileShareCodec {
    const val PREFIX = "SBQ1-"
    const val MAX_JSON_BYTES = 64 * 1024

    private val FIELDS = listOf("priceEnabled", "minPrice", "maxPrice", "timeEnabled", "minTime", "maxTime", "logicOr",
        "destExcludeEnabled", "destExcludeKeywords", "destCheckEnabled", "destKeywords", "snipingNoDest",
        "bypassTimeEnabled", "bypassTimePrice", "bypassTimeMaxMinutes", "maxPickupKm", "destMaxKmEnabled", "destMaxKm", "destMaxKmFareOverride",
        "profitOn", "minFarePerKm", "minFarePerMinute", "minHourlyRate", "profitCommissionPercent", "highYieldRescueHourly", "shiftsJson")

    fun encode(c: EngineConfig, withZones: Boolean): String {
        val obj = buildJsonObject {
            put("priceEnabled", c.priceEnabled); put("minPrice", c.minPrice); put("maxPrice", c.maxPrice)
            put("timeEnabled", c.timeEnabled); put("minTime", c.minTime); put("maxTime", c.maxTime); put("logicOr", c.logicMode == LogicMode.OR)
            put("destExcludeEnabled", c.destExcludeEnabled); put("destExcludeKeywords", c.destExcludeKeywords)
            put("destCheckEnabled", c.destCheckEnabled); put("destKeywords", c.destKeywords); put("snipingNoDest", c.snipingNoDest)
            put("bypassTimeEnabled", c.bypassTimeEnabled); put("bypassTimePrice", c.bypassTimePrice); put("bypassTimeMaxMinutes", c.bypassTimeMaxMinutes)
            put("maxPickupKm", c.maxPickupKm)
            put("destMaxKmEnabled", c.destMaxKmEnabled); put("destMaxKm", c.destMaxKm); put("destMaxKmFareOverride", c.destMaxKmFareOverride)
            put("profitOn", c.profitOn); put("minFarePerKm", c.minFarePerKm); put("minFarePerMinute", c.minFarePerMinute)
            put("minHourlyRate", c.minHourlyRate); put("profitCommissionPercent", c.profitCommissionPercent)
            put("highYieldRescueHourly", c.highYieldRescueHourly)
            put("shiftsJson", c.shiftsJson)
            if (withZones) { put("destZonesJson", c.destZonesJson); put("destExcludeZonesJson", c.destExcludeZonesJson) }
            // The fares' currency, so a code from the other country is said before its numbers are taken (Gemini 279 #273).
            put("currency", currencyOf(c).name)
        }
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION, true)).use { it.write(bytes) }
        val crc = java.util.zip.CRC32().apply { update(bytes) }.value
        return PREFIX + "%08x".format(crc) + "-" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    /** The code's fields, or null when it is not a whole, untouched code. */
    fun decode(code: String): JsonObject? = runCatching {
        val c = code.trim()
        if (!c.startsWith(PREFIX)) return null
        val crcHex = c.substring(PREFIX.length).substringBefore('-')
        val body = c.substring(PREFIX.length).substringAfter('-', "")
        if (crcHex.length != 8 || body.isEmpty() || body.length > MAX_JSON_BYTES) return null
        val packed = java.util.Base64.getUrlDecoder().decode(body)
        val inflater = java.util.zip.InflaterInputStream(packed.inputStream(), java.util.zip.Inflater(true))
        val buf = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        while (true) {
            val n = inflater.read(chunk)
            if (n < 0) break
            buf.write(chunk, 0, n)
            if (buf.size() > MAX_JSON_BYTES) return null
        }
        val bytes = buf.toByteArray()
        if (java.util.zip.CRC32().apply { update(bytes) }.value != crcHex.toLong(16)) return null
        kotlinx.serialization.json.Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
    }.getOrNull()

    /** [base] with the code's fields in place; anything not on the list is ignored, a bad value keeps the driver's own. */
    /** The parts of a code a driver takes, each on its own (Gemini 279 #273). */
    enum class Part { CONDITIONS, ZONES, SHIFTS }

    /** The currency of the fares in [c]: the ride app's, as the accepted fares are counted. */
    fun currencyOf(c: EngineConfig): app.sabbaq.notifications.FareText.Currency =
        app.sabbaq.notifications.FareText.currencyOf(if (c.targetApp == app.sabbaq.core.engine.TargetApp.PETRA) "petra" else "jeeny")

    /** The code's currency when it names one. */
    fun currencyIn(o: JsonObject): app.sabbaq.notifications.FareText.Currency? =
        (o["currency"] as? JsonPrimitive)?.content?.let { c -> app.sabbaq.notifications.FareText.Currency.values().firstOrNull { it.name == c } }

    fun applyTo(base: EngineConfig, o: JsonObject, withZones: Boolean): EngineConfig =
        applyTo(base, o, setOf(Part.CONDITIONS, Part.SHIFTS) + (if (withZones) setOf(Part.ZONES) else emptySet()))

    fun applyTo(base: EngineConfig, o: JsonObject, parts: Set<Part>): EngineConfig {
        fun b(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull
        fun d(k: String) = (o[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in 0.0..100_000.0 }
        fun i(k: String) = (o[k] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..1000 }
        fun s(k: String, max: Int) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length <= max }
        var c = base
        if (Part.CONDITIONS in parts) c = base.copy(
            priceEnabled = b("priceEnabled") ?: base.priceEnabled, minPrice = d("minPrice") ?: base.minPrice, maxPrice = d("maxPrice") ?: base.maxPrice,
            timeEnabled = b("timeEnabled") ?: base.timeEnabled, minTime = i("minTime") ?: base.minTime, maxTime = i("maxTime") ?: base.maxTime,
            logicMode = b("logicOr")?.let { if (it) LogicMode.OR else LogicMode.AND } ?: base.logicMode,
            destExcludeEnabled = b("destExcludeEnabled") ?: base.destExcludeEnabled, destExcludeKeywords = s("destExcludeKeywords", 2000) ?: base.destExcludeKeywords,
            destCheckEnabled = b("destCheckEnabled") ?: base.destCheckEnabled, destKeywords = s("destKeywords", 2000) ?: base.destKeywords,
            snipingNoDest = b("snipingNoDest") ?: base.snipingNoDest,
            bypassTimeEnabled = b("bypassTimeEnabled") ?: base.bypassTimeEnabled, bypassTimePrice = d("bypassTimePrice") ?: base.bypassTimePrice,
            bypassTimeMaxMinutes = i("bypassTimeMaxMinutes") ?: base.bypassTimeMaxMinutes, maxPickupKm = d("maxPickupKm") ?: base.maxPickupKm,
            destMaxKmEnabled = b("destMaxKmEnabled") ?: base.destMaxKmEnabled,
            destMaxKm = d("destMaxKm")?.takeIf { it in 0.0..100.0 } ?: base.destMaxKm,
            destMaxKmFareOverride = d("destMaxKmFareOverride")?.takeIf { it in 0.0..100_000.0 } ?: base.destMaxKmFareOverride,
            profitOn = b("profitOn") ?: base.profitOn, minFarePerKm = d("minFarePerKm") ?: base.minFarePerKm,
            minFarePerMinute = d("minFarePerMinute") ?: base.minFarePerMinute, minHourlyRate = d("minHourlyRate") ?: base.minHourlyRate,
            profitCommissionPercent = d("profitCommissionPercent")?.takeIf { it <= 50.0 } ?: base.profitCommissionPercent,
            highYieldRescueHourly = d("highYieldRescueHourly")?.takeIf { it in 0.0..100_000.0 } ?: base.highYieldRescueHourly,
        )
        if (Part.SHIFTS in parts) s("shiftsJson", 8000)?.takeIf { it.isEmpty() || app.sabbaq.core.engine.ShiftSchedule.parse(it).isNotEmpty() }
            ?.let { c = c.copy(shiftsJson = it) }
        if (Part.ZONES in parts) {
            s("destZonesJson", 60_000)?.takeIf { it.isEmpty() || app.sabbaq.core.engine.zones.ZoneIntegrity.of(it) == app.sabbaq.core.engine.zones.ZoneIntegrity.VALID }
                ?.let { c = c.copy(destZonesJson = it) }
            s("destExcludeZonesJson", 60_000)?.takeIf { it.isEmpty() || app.sabbaq.core.engine.zones.ZoneIntegrity.of(it) == app.sabbaq.core.engine.zones.ZoneIntegrity.VALID }
                ?.let { c = c.copy(destExcludeZonesJson = it) }
        }
        return c
    }

    internal val fields: List<String> get() = FIELDS
}
