package app.sabbaq.admin

import app.sabbaq.LocaleManager
import app.sabbaq.core.ProcessExit
import java.time.Duration
import java.time.Instant

/**
 * «الإصدارات والأجهزة (7 أيام)» in words (owner, 2026-11-17: «حسن عرض بطاقة الإصدارات والاجهزة»): each build with a
 * verdict and its numbers named one by one (the accept rate is confirmed of taps), the phone makers Android stops
 * Sabbaq on with what to do, and why Android ended Sabbaq in words, not codes. Thresholds as in «الإحصائيات».
 */
object VersionReportView {
    enum class Tone { GOOD, WATCH, BAD, NONE }

    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

    fun pct(part: Long, whole: Long): Int? = if (whole <= 0) null else ((part * 100.0) / whole).toInt()

    /** Offers this build read: from 0093 its real offers, before it the decisions it reached. */
    private fun offers(v: AdminFleet.VersionRow) = v.offers ?: (v.accepted + v.rejected)

    /** The accept rate: confirmed of taps; before 0093 confirmed of matched offers, the nearest the server gave. */
    fun acceptRate(v: AdminFleet.VersionRow): Int? = pct(v.confirmed, v.taps ?: v.accepted)

    fun readRate(v: AdminFleet.VersionRow): Int? = pct(offers(v), offers(v) + v.readMisses)

    /** Android ending Sabbaq per device a day over the report's [days]. */
    fun killsPerDeviceDay(v: AdminFleet.VersionRow, days: Int = 7): Double? =
        if (v.devices <= 0) null else v.systemKills.toDouble() / v.devices / days

    /** One line on the build: the worst of its reading, accepting and stability. */
    fun verdict(v: AdminFleet.VersionRow): Pair<String, Tone> {
        if (v.running == false) return t("أوقفها التحديث الإجباري: لا تقبل شيئًا حتى يحدّث سائقوها.",
            "Stopped by the forced update: it accepts nothing until its drivers update.") to Tone.NONE
        val read = readRate(v)
        val accept = acceptRate(v)?.takeIf { (v.taps ?: v.accepted) >= 5 }
        val kills = killsPerDeviceDay(v)
        return when {
            v.crashes > 0 -> t("فيها ${v.crashes} انهيار: عطل يحتاج إصلاحًا.", "${v.crashes} crashes: a fault to fix.") to Tone.BAD
            read != null && read < 85 -> t("القراءة ضعيفة ($read%).", "Reading is weak ($read%).") to Tone.BAD
            accept != null && accept < 60 -> t("القبول ضعيف ($accept% من النقرات).", "Accepting is weak ($accept% of taps).") to Tone.BAD
            kills != null && kills >= 3 -> t("أندرويد يوقفها كثيرًا.", "Android stops it often.") to Tone.WATCH
            read == null && accept == null -> t("لا طلبات بعد في هذه النسخة.", "No offers on this build yet.") to Tone.NONE
            (read != null && read < 95) || (accept != null && accept < 80) || (kills != null && kills >= 1) ->
                t("جيدة، مع متابعة.", "Good, keep an eye on it.") to Tone.WATCH
            else -> t("تعمل جيدًا.", "Working well.") to Tone.GOOD
        }
    }

    /** The build's numbers, each named. */
    fun facts(v: AdminFleet.VersionRow): List<Pair<String, String>> {
        val taps = v.taps ?: v.accepted
        return listOfNotNull(
            t("الأجهزة والسائقون", "Devices and drivers") to t("${v.devices} جهاز · ${v.drivers} سائق", "${v.devices} devices · ${v.drivers} drivers"),
            t("قراءة الطلبات", "Offers read") to (readRate(v)?.let { "$it%" } ?: "—") + t(" · فاتت ${v.readMisses}", " · ${v.readMisses} missed"),
            t("القبول المؤكد", "Confirmed accepts") to (acceptRate(v)?.let { "$it%" } ?: "—") +
                (if (v.taps != null) t(" · ${v.confirmed} من $taps نقرة", " · ${v.confirmed} of $taps taps") else t(" · ${v.confirmed} من $taps طلب مطابق", " · ${v.confirmed} of $taps matched")),
            t("رفضتها شروط السائقين", "Refused by drivers' conditions") to v.rejected.toString(),
            v.tapP50Ms?.let { t("وسيط النقر", "Median tap") to t("$it مللي ثانية", "$it ms") },
            t("الانهيارات", "Crashes") to v.crashes.toString(),
            t("إيقاف أندرويد لسبّاق", "Android stopping Sabbaq") to v.systemKills.toString() +
                (killsPerDeviceDay(v)?.let { t(" · %.1f لكل جهاز يوميًا", " · %.1f per device a day").format(java.util.Locale.ROOT, it) } ?: ""),
        )
    }

    /** How long ago the build last reported. */
    fun lastSeen(at: Instant?, now: Instant = Instant.now()): String? {
        val m = at?.let { Duration.between(it, now).toMinutes() } ?: return null
        return when {
            m < 60 -> t("آخر بلاغ منذ ${maxOf(m, 0)} د", "last report ${maxOf(m, 0)} min ago")
            m < 48 * 60 -> t("آخر بلاغ منذ ${m / 60} س", "last report ${m / 60} h ago")
            else -> t("آخر بلاغ منذ ${m / 1440} يوم", "last report ${m / 1440} days ago")
        }
    }

    /** A phone maker's name as people write it. */
    fun makerName(code: String): String = when (code.lowercase()) {
        "samsung" -> t("سامسونج", "Samsung")
        "xiaomi", "redmi", "poco" -> t("شاومي", "Xiaomi")
        "oppo" -> t("أوبو", "OPPO")
        "realme" -> t("ريلمي", "realme")
        "oneplus" -> t("ون بلس", "OnePlus")
        "vivo" -> t("فيفو", "vivo")
        "huawei" -> t("هواوي", "Huawei")
        "honor" -> t("هونر", "Honor")
        "tecno", "infinix", "itel" -> t("ترانسيون (${code.lowercase()})", "Transsion (${code.lowercase()})")
        "motorola" -> t("موتورولا", "Motorola")
        "google" -> t("جوجل", "Google")
        "nokia", "hmd global" -> t("نوكيا", "Nokia")
        "?", "" -> t("غير معروفة", "Unknown")
        else -> code.replaceFirstChar { it.uppercase() }
    }

    /** One maker's line: devices, how many are at risk, how often Android ended Sabbaq, and what to do. */
    fun makerLine(m: AdminFleet.MakerRow): String =
        t("${m.devices} جهاز · ${m.atRisk} معرّض للإيقاف (قيود البطارية) · أوقف أندرويد سبّاق ${m.systemKills} مرة",
            "${m.devices} devices · ${m.atRisk} at risk (battery limits) · Android stopped Sabbaq ${m.systemKills} times")

    fun makerAdvice(m: AdminFleet.MakerRow): String? = if (m.atRisk > 0 || m.systemKills >= m.devices * 3)
        t("أرسل لسائقي ${makerName(m.maker)} خطوات «جاهزية الجهاز».", "Send ${makerName(m.maker)} drivers the «device readiness» steps.") else null

    /** Why Android ended Sabbaq, in words; an unknown code stays as it is. */
    fun exitLabel(reason: String): String = when (reason) {
        "low_memory" -> t("ذاكرة الجوال امتلأت", "The phone ran out of memory")
        "signaled" -> t("أنهاه النظام بإشارة (توفير البطارية غالبًا)", "Ended by a system signal (battery saving, mostly)")
        "freezer" -> t("جمّده النظام في الخلفية", "Frozen by the system in the background")
        "excessive_resource" -> t("استهلاك موارد زائد", "Too many resources used")
        "permission_change" -> t("تغيّر إذن من أذونات سبّاق", "One of Sabbaq's permissions changed")
        "dependency_died" -> t("توقفت خدمة يعتمد عليها", "A service it depends on stopped")
        "other" -> t("سبب آخر من النظام", "Another system reason")
        "unknown" -> t("سبب غير معروف", "Unknown reason")
        else -> reason
    }

    /** Android's reasons summed over the builds, largest first. */
    fun killReasons(exits: List<AdminFleet.ExitRow>): List<Pair<String, Long>> =
        exits.filter { ProcessExit.isSystemKill(it.reason) }.groupBy { it.reason }
            .map { (reason, rows) -> reason to rows.sumOf { it.count } }.sortedByDescending { it.second }
}
