package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Instant

/**
 * Where a driver works and how their zones and places stand (0059, owner 2026-11-09), for support when zones and places go
 * wrong: the country from the phone number, the city and zone state the phone reports (RegionReport), and the ride apps
 * it has (RideAppsReport). Each line says what it means; [hints] says what to check first.
 */
data class DriverRegion(
    val country: String? = null,
    val countryFromPhone: Boolean = false,
    val region: Map<String, String> = emptyMap(),
    val regionAt: Instant? = null,
    val rideApps: Map<String, String> = emptyMap(),
    val rideAppsAt: Instant? = null,
) {
    val city: String? get() = region["city"]?.takeIf { it != "unknown" }

    companion object {
        /** The country with where it came from: the phone number, else the mobile network the phone reports, else the default. */
        fun countryLine(r: DriverRegion): String {
            val ar = LocaleManager.isArabic()
            val network = r.region["cc"]?.uppercase()
            return when {
                r.countryFromPhone -> countryLabel(r.country) + (if (ar) " (من رقم الجوال)" else " (from the phone number)")
                network != null -> countryLabel(network) + (if (ar) " (من شبكة الجوال)" else " (from the mobile network)")
                else -> countryLabel(r.country) + (if (ar) " (افتراضية: لا رقم جوال)" else " (default: no phone number)")
            }
        }

        fun pairs(detail: String?): Map<String, String> = detail.orEmpty().split(',').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
        }.toMap()

        fun countryLabel(code: String?): String {
            val ar = LocaleManager.isArabic()
            return when (code) {
                "SA" -> if (ar) "السعودية" else "Saudi Arabia"
                "JO" -> if (ar) "الأردن" else "Jordan"
                null -> if (ar) "غير مدعومة (رقم من دولة أخرى)" else "Not supported (a number from another country)"
                else -> code
            }
        }

        /** "2:1" → «2 · مفعّلة». */
        private fun zones(v: String?): String {
            val ar = LocaleManager.isArabic()
            val (n, on) = (v ?: return if (ar) "غير معروف" else "Unknown").split(':').let { it.getOrNull(0) to it.getOrNull(1) }
            val state = if (on == "1") (if (ar) "مفعّلة" else "on") else (if (ar) "متوقفة" else "off")
            return "${n ?: "0"} · $state"
        }

        /** The zone lines as label to value, in the order the driver page shows them. */
        fun lines(r: DriverRegion, cityName: String?): List<Pair<String, String>> {
            val ar = LocaleManager.isArabic()
            if (r.region.isEmpty()) return emptyList()
            val fix = r.region["fix"]?.toLongOrNull()
            return listOf(
                (if (ar) "المدينة" else "City") to (cityName ?: r.city ?: (if (ar) "لم تُعرف بعد" else "Not known yet")),
                (if (ar) "عمر موقع السائق" else "Position age") to when {
                    fix == null -> if (ar) "لا موقع محفوظ" else "No saved position"
                    fix < 60 -> if (ar) "$fix دقيقة" else "$fix min"
                    else -> if (ar) "${fix / 60} ساعة" else "${fix / 60} h"
                },
                (if (ar) "مناطق أذهب إليها" else "Zones I go to") to zones(r.region["in"]),
                (if (ar) "مناطق أتجنبها" else "Zones I avoid") to zones(r.region["ex"]),
                (if (ar) "مناطق الإدارة في مدينته" else "Administration zones in the city") to zones(r.region["sh"]),
                (if (ar) "أسماء الأماكن المحفوظة" else "Saved place names") to (r.region["pl"]?.takeIf { it != "none" } ?: (if (ar) "لم تُحمَّل" else "Not loaded")),
            ) + files(r)
        }

        /** What the phone holds of its city (nm, ds, mp, rz); none from an app older than the report that sends them. */
        private fun files(r: DriverRegion): List<Pair<String, String>> {
            val ar = LocaleManager.isArabic()
            val notYet = if (ar) "لم تصل إلى الجوال" else "Not on the phone"
            fun count(key: String, unit: String): String? = r.region[key]?.toIntOrNull()?.let { if (it > 0) "$it $unit" else notYet }
            return listOfNotNull(
                r.region["mp"]?.let { (if (ar) "خريطة المدينة دون اتصال" else "Offline city map") to (if (it == "1") (if (ar) "على الجوال" else "On the phone") else notYet) },
                count("nm", if (ar) "مكان" else "places")?.let { (if (ar) "ملف أسماء الشوارع والأماكن" else "Street and place names file") to it },
                count("ds", if (ar) "حي" else "districts")?.let { (if (ar) "حدود الأحياء" else "District outlines") to it },
                r.region["rz"]?.toIntOrNull()?.let {
                    (if (ar) "المناطق الجاهزة لمدينته على الجوال" else "Ready zones for the city on the phone") to
                        (if (it > 0) it.toString() else if (ar) "0 (تُجلب حين يفتح صفحتها، أو لا مناطق لمدينته)" else "0 (fetched when the driver opens their page, or none for the city)")
                },
            )
        }

        /** What support should look at first, from the phone's report; empty when nothing looks wrong. */
        fun hints(r: DriverRegion): List<String> {
            val ar = LocaleManager.isArabic()
            if (r.region.isEmpty()) return listOf(if (ar) "لم يصل تقرير المنطقة بعد: يصل عند تشغيل الخدمة وبعد كل تغيير في المناطق أو ملفات المدينة، وكل 6 ساعات." else "No region report yet: it comes when the service starts, after each change to the zones or the city's files, and every 6 hours.")
            val out = ArrayList<String>()
            val fix = r.region["fix"]?.toLongOrNull()
            val anyOn = listOf("in", "ex", "sh").any { r.region[it]?.endsWith(":1") == true }
            if (r.city == null) out += if (ar) "مدينة السائق غير معروفة: كل مناطق الإدارة في الدولة تُطبَّق عليه حتى يُعرف موقعه." else "The driver's city is unknown: every administration zone of the country applies until the position is known."
            if (anyOn && fix == null) out += if (ar) "لا موقع محفوظ: مناطق الاستثناء لا تعمل بلا موقع. اطلب منه السماح بالموقع." else "No saved position: exclude zones need it. Ask the driver to allow location."
            else if (anyOn && fix != null && fix > 6 * 60) out += if (ar) "الموقع أقدم من 6 ساعات: قد تُحسب العناوين قرب مكان قديم. اطلب منه فتح الخريطة أو تشغيل الموقع." else "The position is over 6 hours old: addresses may be placed near an old spot. Ask the driver to turn location on."
            if (anyOn && (r.region["pl"] == "none" || r.region["pl"] == "0")) out += if (ar) "ذاكرة الأماكن فارغة: العناوين لا تُحدَّد على الخريطة فيمرّ الطلب. تحقق من الاتصال وخريطة المدينة." else "The place memory is empty: addresses are not placed, so offers pass. Check the connection and the city map."
            if (r.city != null && r.region["nm"] == "0") out += if (ar) "ملف أسماء شوارع المدينة لم يصل: المناطق تُجهَّز من خوادم الخرائط العامة، وهي أبطأ وقد لا تجيب. تحقق من اتصاله." else "The city's names file has not arrived: zones are prepared from the public map servers, slower and sometimes silent. Check the connection."
            if (r.city != null && r.region["ds"] == "0") out += if (ar) "حدود أحياء المدينة لم تصل: اختيار حي في محرر المنطقة يرسم مربعًا بدل حدوده." else "The city's district outlines have not arrived: choosing a district in the zone editor draws a box instead of its outline."
            if (r.city != null && r.region["mp"] == "0") out += if (ar) "خريطة المدينة دون اتصال لم تُحمَّل بعد: الخريطة تُعرض من الإنترنت." else "The offline city map is not loaded yet: the map shows from the internet."
            if (r.region["ex"]?.let { it.startsWith("0:") && it.endsWith(":1") } == true) out += if (ar) "فعّل «مناطق أتجنبها» بلا أي منطقة مرسومة." else "«Zones I avoid» is on with no zone drawn."
            if (r.region["in"]?.let { it.startsWith("0:") && it.endsWith(":1") } == true) out += if (ar) "فعّل «مناطق أذهب إليها» بلا أي منطقة مرسومة." else "«Zones I go to» is on with no zone drawn."
            return out
        }

        /** «جيني 24.1.0 · بولت: غير مثبت · بترا: في ملف آخر لا يقرؤه سبّاق». */
        fun rideAppsLine(apps: Map<String, String>): String? {
            if (apps.isEmpty()) return null
            val ar = LocaleManager.isArabic()
            return RideAppStats.PROVIDERS.joinToString(" · ") { (provider, key) ->
                val v = apps[key].orEmpty()
                val name = RideAppStats.name(provider)
                when {
                    v.startsWith("1") -> name + (v.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { " $it" } ?: "")
                    v == "2" -> name + (if (ar) ": مثبت حيث لا يقرؤه سبّاق" else ": installed where Sabbaq cannot read it")
                    else -> name + (if (ar) ": غير مثبت" else ": not installed")
                }
            }
        }
    }
}
