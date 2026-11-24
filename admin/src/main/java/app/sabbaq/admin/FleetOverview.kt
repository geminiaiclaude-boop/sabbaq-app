package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant

/** Every device of the last 24 hours by its latest heartbeat (0093). */
data class OverviewStates(val devices: Long, val monitoring: Long, val online: Long, val offline: Long, val a11yOff: Long)

/** The offers' way over 24 hours, the builds that run only (0093). */
data class OverviewPipeline(
    val offers: Long, val readMisses: Long, val matched: Long, val rejected: Long, val blocked: Long,
    val taps: Long, val confirmed: Long, val unconfirmed: Long, val drivers: Long,
)

/**
 * «نظرة الأسطول (24 ساعة)» in words (owner, 2026-11-17: «حسن عرضها بكل مفهوم وانتاجي»): one verdict first, then where the
 * devices stand, the offers' way from seen to confirmed, why offers stop, and each device's state in words. The
 * thresholds are «الإحصائيات»' own (nine in ten offers read, eight in ten taps confirmed).
 */
object FleetOverview {
    enum class Tone { GOOD, WATCH, BAD, NONE }

    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en
    private fun JsonObject?.l(key: String): Long = this?.int(key)?.toLong() ?: 0L

    fun states(o: JsonObject?): OverviewStates? = o?.let {
        OverviewStates(it.l("devices"), it.l("monitoring"), it.l("online"), it.l("offline"), it.l("a11y_off"))
    }

    fun pipeline(o: JsonObject?): OverviewPipeline? = o?.let {
        OverviewPipeline(it.l("offers"), it.l("read_misses"), it.l("matched"), it.l("rejected"), it.l("blocked"),
            it.l("taps"), it.l("confirmed"), it.l("unconfirmed"), it.l("drivers"))
    }

    fun pct(part: Long, whole: Long): Int? = if (whole <= 0) null else ((part * 100.0) / whole).toInt()

    /** The one line at the top: the worst thing in the fleet now, and what it means. */
    fun headline(o: AdminOverview): Pair<String, Tone> {
        val s = o.states
        val p = o.pipeline
        if (s == null || p == null) return t("نسخة الخادم لا تحسب الحالة بعد؛ هذه الأرقام الخام.", "The server does not compute the state yet; these are the raw numbers.") to Tone.NONE
        if (s.devices == 0L) return t("لم يُبلغ أي جوال خلال 24 ساعة.", "No phone reported in 24 hours.") to Tone.BAD
        val read = pct(p.offers, p.offers + p.readMisses)
        val confirm = pct(p.confirmed, p.taps)
        return when {
            read != null && read < 85 -> t("القراءة ضعيفة: قرأ سبّاق $read% فقط من الطلبات. افتح «التعلم وعيّنات الشاشات».",
                "Reading is weak: Sabbaq read only $read% of offers. Open «Learning and screen samples».") to Tone.BAD
            confirm != null && p.taps >= 5 && confirm < 60 -> t("القبول ضعيف: تأكد $confirm% فقط من النقرات. راجع نسخ تطبيقات الرحلات في «الإحصائيات».",
                "Accepting is weak: only $confirm% of taps were confirmed. Check the ride-app versions in «Statistics».") to Tone.BAD
            s.monitoring == 0L -> t("لا أحد يراقب الآن من ${s.devices} جهاز أبلغ اليوم.", "Nobody is monitoring now out of ${s.devices} devices that reported today.") to Tone.WATCH
            s.a11yOff * 5 >= s.devices -> t("${s.a11yOff} من ${s.devices} جهاز خدمة الوصول فيه مطفأة: لا يقبل شيئًا حتى تُفعَّل.",
                "${s.a11yOff} of ${s.devices} devices have the accessibility service off: they accept nothing until it is on.") to Tone.WATCH
            read != null && read < 95 -> t("جيد، مع متابعة القراءة ($read%).", "Good; keep an eye on reading ($read%).") to Tone.WATCH
            else -> t("الأسطول يعمل: ${s.monitoring} يراقب الآن" + (read?.let { "، قُرئ $it% من الطلبات" } ?: "") + (confirm?.let { " وتأكد $it% من النقرات" } ?: "") + ".",
                "The fleet works: ${s.monitoring} monitoring now" + (read?.let { ", $it% of offers read" } ?: "") + (confirm?.let { ", $it% of taps confirmed" } ?: "") + ".") to Tone.GOOD
        }
    }

    /** One step of the offers' way: its name, its number, and what the number means. */
    data class Step(val name: String, val value: String, val meaning: String)

    fun steps(p: OverviewPipeline): List<Step> = listOf(
        Step(t("طلبات رآها سبّاق", "Offers Sabbaq saw"), p.offers.toString(),
            t("عند ${p.drivers} سائق؛ فاتت قراءة ${p.readMisses} (القراءة ${pct(p.offers, p.offers + p.readMisses)?.let { "$it%" } ?: "—"}).",
                "For ${p.drivers} drivers; ${p.readMisses} could not be read (reading ${pct(p.offers, p.offers + p.readMisses)?.let { "$it%" } ?: "—"}).")),
        Step(t("طابقت شروط السائقين", "Matched the drivers' conditions"), p.matched.toString(),
            t("ورفضت شروطهم ${p.rejected}: هذا اختيارهم لا عطل.", "Their conditions refused ${p.rejected}: their choice, not a fault.")),
        Step(t("نقرات قبول", "Accept taps"), p.taps.toString(),
            t("ومنع سبّاق ${p.blocked} قبل النقر (المتابعة متوقفة، الترخيص، التحديث…).", "Sabbaq held back ${p.blocked} before tapping (monitoring off, licence, update…).")),
        Step(t("قبول مؤكد", "Confirmed accepts"), p.confirmed.toString(),
            t("${pct(p.confirmed, p.taps)?.let { "$it%" } ?: "—"} من النقرات صارت رحلة؛ ${p.unconfirmed} لم تتأكد (سبقه سائق آخر أو لم تقع النقرة).",
                "${pct(p.confirmed, p.taps)?.let { "$it%" } ?: "—"} of taps became a trip; ${p.unconfirmed} unconfirmed (another driver was faster or the tap missed).")),
    )

    /** The title of each group of reasons. */
    fun reasonGroup(stage: String): String = when (stage) {
        "REJECTED" -> t("رفضتها شروط السائقين", "Refused by the drivers' conditions")
        "OFFER_NOT_PARSED" -> t("لم يقرأها سبّاق", "Sabbaq could not read them")
        "GATE_BLOCKED" -> t("منعها سبّاق قبل النقر", "Held back before the tap")
        else -> AdminDiagnostics.stageLabel(stage)
    }

    /** A device's state in words from its latest event and heartbeat (the same 12 minutes as private.live_state). */
    fun deviceState(d: AdminDevice, now: Instant = Instant.now()): String {
        val hb = d.lastHeartbeat.orEmpty()
        val fresh = d.lastSeen?.let { Duration.between(it, now).toMinutes() < 12 } == true
        // The server's own rule when it sends it (0115, review admin #30): the same state as the counts above.
        val state = when (d.liveState) {
            "monitoring" -> t("يراقب الآن", "monitoring now")
            "online" -> t("متصل، المتابعة متوقفة", "connected, monitoring off")
            "offline" -> t("غير متصل", "offline")
            "never" -> t("بلا نبضة", "no heartbeat")
            else -> null
        } ?: when {
            d.lastHeartbeat == null -> t("بلا نبضة", "no heartbeat")
            !fresh -> t("غير متصل", "offline")
            Regex("(^|,)act=1(,|$)").containsMatchIn(hb) -> t("يراقب الآن", "monitoring now")
            else -> t("متصل، المتابعة متوقفة", "connected, monitoring off")
        }
        val a11y = if (Regex("(^|,)a11y=0(,|$)").containsMatchIn(hb)) t(" · خدمة الوصول مطفأة", " · accessibility off") else ""
        return state + a11y
    }

    /** How long ago, in words. */
    fun ago(at: Instant?, now: Instant = Instant.now()): String {
        val m = at?.let { Duration.between(it, now).toMinutes() } ?: return "—"
        return when {
            m < 1 -> t("الآن", "now")
            m < 60 -> t("منذ $m د", "$m min ago")
            m < 48 * 60 -> t("منذ ${m / 60} س", "${m / 60} h ago")
            else -> t("منذ ${m / 1440} يوم", "${m / 1440} days ago")
        }
    }
}
