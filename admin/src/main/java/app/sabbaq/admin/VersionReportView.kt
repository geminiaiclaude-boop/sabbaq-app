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

    fun pct(part: Long, whole: Long): Int? = AdminMath.pct(part, whole)

    /** Offers this build read: from 0093 its real offers, before it the decisions it reached. */
    private fun offers(v: AdminFleet.VersionRow) = v.offers ?: (v.accepted + v.rejected)

    /**
     * The accept rate as every admin page measures it (Gemini 279 #140): confirmed of the taps with an outcome (confirmed
     * and not confirmed). Taps still waiting or lost before an answer counted against the build here and nowhere else.
     * With no outcome reported, the older reading: confirmed of taps, or of matched offers before 0093.
     */
    fun acceptRate(v: AdminFleet.VersionRow): Int? =
        // A row from before 0093 has no taps and no unconfirmed count (0 there is «not counted»): of the matched offers.
        if (v.taps != null && v.confirmed + v.unconfirmed > 0) pct(v.confirmed, v.confirmed + v.unconfirmed) else pct(v.confirmed, v.taps ?: v.accepted)

    fun readRate(v: AdminFleet.VersionRow): Int? = pct(offers(v), offers(v) + v.readMisses)

    /**
     * Android ending Sabbaq per device a day, over the days the build was really out (MED-06.3: a build six hours old was
     * divided by seven days and read 28 times calmer); at least one day, at most the report's [days].
     */
    fun killsPerDeviceDay(v: AdminFleet.VersionRow, days: Int = 7, now: java.time.Instant = java.time.Instant.now()): Double? {
        if (v.devices <= 0) return null
        val out = v.firstSeen?.let { java.time.Duration.between(it, now).toMinutes() / 1440.0 }?.coerceIn(1.0, days.toDouble()) ?: days.toDouble()
        return v.systemKills.toDouble() / v.devices / out
    }

    /** One line on the build: the worst of its reading, accepting and stability. */
    fun verdict(v: AdminFleet.VersionRow): Pair<String, Tone> {
        if (v.running == false) return t("أوقفها التحديث الإجباري: لا تقبل شيئًا حتى يحدّث سائقوها.",
            "Stopped by the forced update: it accepts nothing until its drivers update.") to Tone.NONE
        val read = readRate(v)
        val accept = acceptRate(v)?.takeIf { maxOf(v.confirmed + v.unconfirmed, v.taps ?: v.accepted) >= AdminMath.MIN_TAPS }
        val kills = killsPerDeviceDay(v)
        return when {
            v.crashes > 0 -> t("فيها ${v.crashes} انهيار: عطل يحتاج إصلاحًا.", "${v.crashes} crashes: a fault to fix.") to Tone.BAD
            read != null && read < AdminMath.READ_BAD -> t("القراءة ضعيفة ($read%).", "Reading is weak ($read%).") to Tone.BAD
            accept != null && accept < AdminMath.CONFIRM_BAD -> t("القبول ضعيف ($accept% من النقرات).", "Accepting is weak ($accept% of taps).") to Tone.BAD
            kills != null && kills >= 3 -> t("أندرويد يوقفها كثيرًا.", "Android stops it often.") to Tone.WATCH
            read == null && accept == null -> t("لا طلبات بعد في هذه النسخة.", "No offers on this build yet.") to Tone.NONE
            (read != null && read < AdminMath.READ_GOOD) || (accept != null && accept < AdminMath.CONFIRM_GOOD) || (kills != null && kills >= 1) ->
                t("جيدة، مع متابعة.", "Good, keep an eye on it.") to Tone.WATCH
            else -> t("تعمل جيدًا.", "Working well.") to Tone.GOOD
        }
    }

    /** The build's numbers, each named. */
    fun facts(v: AdminFleet.VersionRow): List<Pair<String, String>> {
        val taps = v.taps ?: v.accepted
        return listOfNotNull(
            t("الأجهزة والسائقون", "Devices and drivers") to t("${app.sabbaq.ui.ArabicCount.devices(v.devices)} · ${app.sabbaq.ui.ArabicCount.drivers(v.drivers.toInt())}", "${v.devices} devices · ${v.drivers} drivers"),
            t("قراءة الطلبات", "Offers read") to (readRate(v)?.let { "$it%" } ?: "—") + t(" · فاتت ${v.readMisses}", " · ${v.readMisses} missed"),
            t("القبول المؤكد", "Confirmed accepts") to (acceptRate(v)?.let { "$it%" } ?: "—") +
                (if (v.taps != null && v.confirmed + v.unconfirmed > 0) t(" · ${v.confirmed} من ${v.confirmed + v.unconfirmed} نقرة لها نتيجة", " · ${v.confirmed} of ${v.confirmed + v.unconfirmed} taps with an outcome")
                 else if (v.taps != null) t(" · ${v.confirmed} من $taps نقرة", " · ${v.confirmed} of $taps taps") else t(" · ${v.confirmed} من $taps طلب مطابق", " · ${v.confirmed} of $taps matched")),
            // The taps that ended unconfirmed and the screens that were not offers (DEAD-03: read and never shown).
            t("نقرات لم تتأكد", "Taps not confirmed") to v.unconfirmed.toString(),
            t("شاشات ليست عروضًا", "Screens that were not offers") to v.otherScreens.toString(),
            t("رفضتها شروط السائقين", "Refused by drivers' conditions") to v.rejected.toString(),
            v.tapP50Ms?.let { t("وسيط النقر", "Median tap") to t("$it مللي ثانية", "$it ms") },
            t("الانهيارات", "Crashes") to v.crashes.toString(),
            t("إيقاف أندرويد لسبّاق", "Android stopping Sabbaq") to v.systemKills.toString() +
                (killsPerDeviceDay(v)?.let { t(" · %.1f لكل جهاز يوميًا", " · %.1f per device a day").format(java.util.Locale.ROOT, it) } ?: ""),
        )
    }

    /** How long ago the build last reported. */
    fun lastSeen(at: Instant?, now: Instant = Instant.now()): String? = at?.let { t("آخر بلاغ ", "last report ") + AdminMath.ago(it, now) }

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

    // A maker with no device has nothing to advise (MED-06.4: 0 >= 0 advised it).
    fun makerAdvice(m: AdminFleet.MakerRow): String? = if (m.devices > 0 && (m.atRisk > 0 || m.systemKills >= m.devices * 3))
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
