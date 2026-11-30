package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * One city's (or the fleet's) place lookups (0119): the new destinations its phones placed by an exact name, a near-spelling
 * guess, a code, or not at all, and how long each lookup took on the phone in four bands.
 */
data class PlaceLookupRow(
    val city: String, val drivers: Int,
    val exact: Int, val fuzzy: Int, val code: Int, val none: Int,
    val under1: Int, val under5: Int, val under20: Int, val over20: Int,
    /** Placed by a district's outline (audit 29 M-03: counted apart since audit 27 N-07; older builds sent none). */
    val district: Int = 0,
) {
    val addresses get() = exact + fuzzy + code + district + none
    val lookups get() = under1 + under5 + under20 + over20
    /** Placed firmly the first time: an exact name, a code or a district's outline, what can reject an offer in a zone. */
    val firm get() = exact + code + district
    val firmPct get() = if (addresses == 0) 0 else firm * 100 / addresses
    val fuzzyPct get() = if (addresses == 0) 0 else fuzzy * 100 / addresses
    val nonePct get() = if (addresses == 0) 0 else none * 100 / addresses
    /** The share of lookups that took under 5 ms on the phone. */
    val fastPct get() = if (lookups == 0) 0 else (under1 + under5) * 100 / lookups
}

data class PlaceLookupReportData(val days: Int, val drivers: Int, val total: PlaceLookupRow, val cities: List<PlaceLookupRow>)

/** «مكان الوجهة على الجوال» (owner, 2026-11-22): how many new destinations are placed the first time, and how fast. */
object PlaceLookupReport {
    private fun row(o: JsonObject, city: String) = PlaceLookupRow(
        city = city, drivers = o.int("drivers") ?: 0,
        exact = o.int("ex") ?: 0, fuzzy = o.int("fz") ?: 0, code = o.int("cd") ?: 0, none = o.int("no") ?: 0,
        under1 = o.int("t1") ?: 0, under5 = o.int("t5") ?: 0, under20 = o.int("t20") ?: 0, over20 = o.int("tx") ?: 0,
        district = o.int("ds") ?: 0,
    )

    fun parse(o: JsonObject): PlaceLookupReportData {
        if (o.bool("ok") != true) throw IllegalStateException(o.str("error") ?: "failed")
        return PlaceLookupReportData(
            days = o.int("days") ?: 7,
            drivers = o.int("drivers") ?: 0,
            total = (o["total"] as? JsonObject)?.let { row(it, "") } ?: row(JsonObject(emptyMap()), ""),
            cities = (o["cities"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let { row(it, it.str("city") ?: "unknown") } },
        )
    }

    /** The city as the driver page names it: the map pack's id, or «unknown» when no region report came. */
    /** The city's name in the panel's language from the map list, else its id (M-03: ids such as «riyadh» were shown). */
    fun cityLabel(city: String, names: (String) -> String? = { null }): String =
        if (city == "unknown") (if (LocaleManager.isArabic()) "مدينة غير معروفة" else "Unknown city") else names(city) ?: city
}
