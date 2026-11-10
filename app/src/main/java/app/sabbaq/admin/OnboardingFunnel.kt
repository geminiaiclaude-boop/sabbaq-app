package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** One step of the new driver's journey: how many reached it and how many stopped right before it. */
data class FunnelStep(val name: String, val reached: Long, val stoppedBefore: Long, val share: Int, val hint: String)

/** The new drivers of the period (0071 admin_onboarding_funnel). */
data class AdminOnboardingFunnel(
    val days: Int, val signedUp: Long, val access: Long, val appOn: Long, val monitoring: Long, val sawOffer: Long,
    val accepted: Long, val medianHoursToAccept: Double?,
)

/**
 * «رحلة السائق الجديد» (owner, 2026-11-09, UX review): from sign-up to the first confirmed accept, where new drivers
 * stop and what the administration can do about each step.
 */
object OnboardingFunnel {
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L

    fun parse(o: JsonObject) = AdminOnboardingFunnel(
        days = o.long("days").toInt(), signedUp = o.long("signed_up"), access = o.long("access"), appOn = o.long("app_on"),
        monitoring = o.long("monitoring"), sawOffer = o.long("saw_offer"), accepted = o.long("accepted"),
        medianHoursToAccept = (o["median_hours_to_accept"] as? JsonPrimitive)?.doubleOrNull,
    )

    fun steps(f: AdminOnboardingFunnel): List<FunnelStep> {
        val ar = LocaleManager.isArabic()
        fun t(a: String, e: String) = if (ar) a else e
        val rows = listOf(
            Triple(t("سجّل حسابًا", "Signed up"), f.signedUp, ""),
            Triple(t("بدأت تجربته أو اشتراكه", "Trial or plan started"), f.access, t("لم تبدأ التجربة: راجع «حالة التجربة» وأكواد التفعيل.", "No trial: check the trial setting and activation codes.")),
            Triple(t("فتح سبّاق وأعدّه", "Opened and set up Sabbaq"), f.appOn, t("لم يصل الجوال بعد الدخول: دليل الإعداد وإذن الإشعارات والبطارية.", "No phone report after signing in: the setup guide, notifications and battery.")),
            Triple(t("شغّل المتابعة", "Started monitoring"), f.monitoring, t("لم يضغط «ابدأ»: غالبًا خدمة الوصول أو شرط لم يُضبط؛ فيديو الإعداد يساعد.", "Never pressed «Start»: usually accessibility or no condition set; the setup video helps.")),
            Triple(t("وصله أول طلب", "Saw a first offer"), f.sawOffer, t("شغّل ولم يرَ طلبًا: تطبيق رحلات غير مدعوم أو لم يكن متاحًا فيه.", "Started but saw no offer: an unsupported ride app, or offline in it.")),
            Triple(t("قبل سبّاق له أول طلب", "First accept confirmed"), f.accepted, t("رأى طلبات ولم يُقبل شيء: شروطه أو القراءة؛ افتح «تشخيص الشكاوى».", "Saw offers, nothing accepted: conditions or reading; open «Diagnose complaints».")),
        )
        return rows.mapIndexed { i, (name, reached, hint) ->
            val before = if (i == 0) reached else rows[i - 1].second
            FunnelStep(name, reached, (before - reached).coerceAtLeast(0), if (f.signedUp > 0) (reached * 100 / f.signedUp).toInt() else 0, hint)
        }
    }

    /** The step that loses the most drivers, said in one line, or null when nobody signed up. */
    fun biggestLoss(f: AdminOnboardingFunnel): FunnelStep? = steps(f).drop(1).filter { it.stoppedBefore > 0 }.maxByOrNull { it.stoppedBefore }
}
