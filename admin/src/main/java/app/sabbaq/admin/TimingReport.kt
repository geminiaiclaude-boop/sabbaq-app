package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** One ride app's waits before a tap, measured on the taps of the builds that run (0110 admin_timing_report). */
data class TimingApp(
    val provider: String, val taps: Long, val drivers: Long,
    val priceWaits: Long, val priceArrivals: Long, val priceP50: Double?, val priceP95: Double?,
    val destinationWaits: Long, val destinationArrivals: Long, val destinationP50: Double?, val destinationP95: Double?,
    val zoneWaits: Long, val rereadWaits: Long, val readP50: Double?, val readP90: Double?,
    val smartDelayTaps: Long, val tapP50: Double?, val tapP90: Double?,
    val priceHoldMs: Long?, val destinationHoldMs: Long?, val priceHoldTuned: Long?, val destinationHoldTuned: Long?,
    /** The server sends these too (0110), and they were dropped (audit 21 MED-06.1). */
    val priceP90: Double? = null, val destinationP90: Double? = null, val readsP90: Double? = null, val inForce: String? = null,
    /** From the ride app's event to the tap (0178; audit 31-04): the taps that carry it, and its median and 90%. */
    val e2eTaps: Long = 0L, val e2eP50: Double? = null, val e2eP90: Double? = null,
)

data class AdminTimingReport(val days: Int, val apps: List<TimingApp>, val autotune: Boolean)

/**
 * «مدد الانتظار قبل النقر» (owner 2026-11-19: «الية إحصائيات للقياس وضبط … عن بعد بافضل اعداد»): per ride app how long
 * each wait before a tap is, when the fare and the destination really show, the value the daily tuning sets, and the
 * driver's own smart delay. Lines are built here, as AppStats builds its measures, so the card only draws them.
 */
object TimingReport {
    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.long(k: String) = num(k)?.toLong() ?: 0L

    fun parse(o: JsonObject): AdminTimingReport = AdminTimingReport(
        days = o.num("days")?.toInt() ?: 7,
        apps = (o["apps"] as? JsonArray).orEmpty().mapNotNull { e ->
            val a = e as? JsonObject ?: return@mapNotNull null
            TimingApp(
                provider = (a["provider"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                taps = a.long("taps"), drivers = a.long("drivers"),
                priceWaits = a.long("price_waits"), priceArrivals = a.long("price_arrivals"), priceP50 = a.num("price_p50"), priceP95 = a.num("price_p95"),
                destinationWaits = a.long("destination_waits"), destinationArrivals = a.long("destination_arrivals"),
                destinationP50 = a.num("destination_p50"), destinationP95 = a.num("destination_p95"),
                zoneWaits = a.long("zone_waits"), rereadWaits = a.long("reread_waits"), readP50 = a.num("read_p50"), readP90 = a.num("read_p90"),
                smartDelayTaps = a.long("smart_delay_taps"), tapP50 = a.num("tap_p50"), tapP90 = a.num("tap_p90"),
                priceHoldMs = a.num("price_hold_ms")?.toLong(), destinationHoldMs = a.num("destination_hold_ms")?.toLong(),
                priceHoldTuned = a.num("price_hold_tuned")?.toLong(), destinationHoldTuned = a.num("destination_hold_tuned")?.toLong(),
                priceP90 = a.num("price_p90"), destinationP90 = a.num("destination_p90"), readsP90 = a.num("reads_p90"),
                inForce = (a["in_force"] as? JsonPrimitive)?.contentOrNull ?: (a["in_force"] as? JsonObject)?.toString(),
                e2eTaps = a.long("e2e_taps"), e2eP50 = a.num("e2e_p50"), e2eP90 = a.num("e2e_p90"),
            )
        },
        autotune = (o["autotune"] as? JsonPrimitive)?.booleanOrNull ?: true,
    )

    private fun ms(v: Double?) = v?.let { "${Math.round(it)} " + t("م.ث", "ms") } ?: "—"
    private fun pct(part: Long, of: Long) = AdminMath.pct(part, of)?.let { "$it%" } ?: "—"

    /** The rows of one ride app: a label and its value. */
    fun rows(a: TimingApp): List<Pair<String, String>> = buildList {
        add(t("النقرات", "Taps") to t("${a.taps} من ${app.sabbaq.ui.ArabicCount.drivers(a.drivers.toInt())}", "${a.taps} by ${app.sabbaq.ui.ArabicCount.drivers(a.drivers.toInt())}"))
        add(t("من ظهور العرض إلى النقر", "Offer to tap") to t("الوسيط ${ms(a.tapP50)} · 90% أسرع من ${ms(a.tapP90)}", "median ${ms(a.tapP50)} · 90% under ${ms(a.tapP90)}"))
        // With the event's own delay before Sabbaq saw the screen; builds before 0178 send no such number.
        if (a.e2eTaps > 0) add(t("من حدث تطبيق الرحلات إلى النقر", "Ride app event to tap") to t("الوسيط ${ms(a.e2eP50)} · 90% أسرع من ${ms(a.e2eP90)} · ${a.e2eTaps} نقرة",
            "median ${ms(a.e2eP50)} · 90% under ${ms(a.e2eP90)} · ${a.e2eTaps} taps"))
        add(t("انتظار الأجرة", "Fare wait") to t("${a.priceWaits} نقرة انتظرت (${pct(a.priceWaits, a.taps)}) · المعمول ${a.priceHoldMs ?: "—"} م.ث",
            "${a.priceWaits} taps waited (${pct(a.priceWaits, a.taps)}) · in force ${a.priceHoldMs ?: "—"} ms"))
        if (a.priceArrivals > 0) add(t("متى ظهرت الأجرة", "When the fare showed") to t("الوسيط ${ms(a.priceP50)} · 90% قبل ${ms(a.priceP90)} · 95% قبل ${ms(a.priceP95)} · المقترح ${a.priceHoldTuned ?: "—"} م.ث",
            "median ${ms(a.priceP50)} · 90% by ${ms(a.priceP90)} · 95% by ${ms(a.priceP95)} · tuned ${a.priceHoldTuned ?: "—"} ms"))
        // How far the daily tuning is from acting (0110: 50 cases from 3 drivers), so «why has it not moved» is answered.
        add(t("جاهزية ضبط الأجرة", "Fare tuning readiness") to readiness(a.priceArrivals, a.drivers))
        add(t("انتظار الوجهة", "Destination wait") to t("${a.destinationWaits} نقرة انتظرت (${pct(a.destinationWaits, a.taps)}) · المعمول ${a.destinationHoldMs ?: "—"} م.ث",
            "${a.destinationWaits} taps waited (${pct(a.destinationWaits, a.taps)}) · in force ${a.destinationHoldMs ?: "—"} ms"))
        if (a.destinationArrivals > 0) add(t("متى ظهرت الوجهة", "When the destination showed") to t("الوسيط ${ms(a.destinationP50)} · 90% قبل ${ms(a.destinationP90)} · 95% قبل ${ms(a.destinationP95)} · المقترح ${a.destinationHoldTuned ?: "—"} م.ث",
            "median ${ms(a.destinationP50)} · 90% by ${ms(a.destinationP90)} · 95% by ${ms(a.destinationP95)} · tuned ${a.destinationHoldTuned ?: "—"} ms"))
        add(t("جاهزية ضبط الوجهة", "Destination tuning readiness") to readiness(a.destinationArrivals, a.drivers))
        add(t("انتظار مكان الوجهة وإعادة القراءة", "Place lookups and re-reads") to t("${a.zoneWaits} و${a.rereadWaits} نقرة", "${a.zoneWaits} and ${a.rereadWaits} taps"))
        add(t("زمن القراءة", "Read time") to t("الوسيط ${ms(a.readP50)} · 90% أسرع من ${ms(a.readP90)}", "median ${ms(a.readP50)} · 90% under ${ms(a.readP90)}"))
        a.readsP90?.let { add(t("قراءات الشاشة قبل القرار", "Screen reads before deciding") to t("90% في ${Math.round(it)} قراءة أو أقل", "90% within ${Math.round(it)} reads")) }
        add(t("التأخير الذكي (إعداد السائق)", "Smart delay (the driver's setting)") to t("${a.smartDelayTaps} نقرة (${pct(a.smartDelayTaps, a.taps)})",
            "${a.smartDelayTaps} taps (${pct(a.smartDelayTaps, a.taps)})"))
    }

    /** The tuning's own bar (0110): 50 arrivals from 3 drivers; what is still missing, or ready. */
    const val TUNE_CASES = 50L
    const val TUNE_DRIVERS = 3L
    fun readiness(arrivals: Long, drivers: Long): String =
        if (arrivals >= TUNE_CASES && drivers >= TUNE_DRIVERS) t("جاهز: يُضبط إن اختلف 20 م.ث و15% عن المعمول", "ready: tuned when 20 ms and 15% off the value in force")
        else t("$arrivals من $TUNE_CASES حالة · $drivers من $TUNE_DRIVERS سائقين", "$arrivals of $TUNE_CASES cases · $drivers of $TUNE_DRIVERS drivers")

    fun appName(provider: String) = AdminFleet.appName(provider, LocaleManager.isArabic())

    /** What the card says above the apps: how the tuning works, and when nothing is measured yet. */
    fun note(r: AdminTimingReport): String = when {
        r.apps.isEmpty() -> t("لا قياسات بعد: ترسلها النسخة الجديدة من سبّاق مع كل نقرة، والنسخ الأقدم لا ترسلها.",
            "No measurements yet: the new Sabbaq build sends them with every tap; older builds do not.")
        r.autotune -> t("الضبط التلقائي يعمل: كل يوم تُضبط مدة الانتظار على ما يغطي 95% من الحالات + 20 م.ث، متى بنيت على 50 حالة من 3 سائقين، ويعتمدها الحارس ويراقبها 48 ساعة.",
            "Tuning is on: every day a wait is set to what covers 95% of the cases + 20 ms, on 50 cases from 3 drivers, and the guard watches it 48 hours.")
        else -> t("الضبط التلقائي مطفأ: المدد كما في السياسة المعتمدة.", "Tuning is off: the waits are the active policy's.")
    }
}
