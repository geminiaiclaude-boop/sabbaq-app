package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A driver who installed Sabbaq and is not accepting, with the step they stopped at (0086 admin_stuck_drivers). */
data class StuckDriver(
    val id: String,
    val name: String?,
    val phone: String?,
    val createdAt: Instant?,
    val lastSeen: Instant?,
    val plan: String?,
    val step: String,
)

/**
 * «Stuck drivers» (owner, 2026-11-13: of 23 new drivers in 30 days, 9 stopped before Accessibility): each step said in
 * words, with what to tell the driver on the phone.
 */
object StuckDrivers {
    val STEPS = listOf("no_report", "no_disclosure", "a11y_off", "no_access", "no_conditions", "not_started", "stopped", "no_offers", "no_accept")

    fun parse(array: JsonArray?): List<StuckDriver> = array.orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        StuckDriver(o.str("id") ?: return@mapNotNull null, o.str("full_name"), o.str("phone"), o.instant("created_at"),
            o.instant("last_seen"), o.str("plan"), o.str("step") ?: "no_report")
    }

    fun stepLabel(step: String): String = if (LocaleManager.isArabic()) when (step) {
        "no_report" -> "لم يفتح التطبيق بعد التسجيل، أو التطبيق لا يتصل"
        "no_disclosure" -> "لم يوافق على شرح القبول التلقائي"
        "a11y_off" -> "خدمة الوصول غير مفعّلة"
        "no_access" -> "لا تجربة ولا اشتراك"
        "no_conditions" -> "لم يضبط أي شرط (السعر أو الوقت…)"
        "not_started" -> "لم يضغط «ابدأ» قط"
        "stopped" -> "المتابعة متوقفة الآن"
        "no_offers" -> "يعمل لكن لا تصله عروض من تطبيق الرحلات"
        "no_accept" -> "تصله عروض ولم يُقبل أي عرض في 3 أيام"
        else -> step
    } else when (step) {
        "no_report" -> "Has not opened the app since signing up, or the app does not connect"
        "no_disclosure" -> "Has not accepted the auto-accept explanation"
        "a11y_off" -> "The accessibility service is off"
        "no_access" -> "No trial and no subscription"
        "no_conditions" -> "Set no condition (price, time…)"
        "not_started" -> "Never pressed «Start»"
        "stopped" -> "Monitoring is stopped now"
        "no_offers" -> "Running, but no offers reach it from the ride app"
        "no_accept" -> "Offers arrive and none was accepted in 3 days"
        else -> step
    }

    /** What to tell the driver on the phone. */
    fun advice(step: String): String = if (LocaleManager.isArabic()) when (step) {
        "no_report" -> "اطلب منه فتح سبّاق وتسجيل الدخول، والتأكد من الإنترنت."
        "no_disclosure" -> "اطلب منه الضغط على «ابدأ» والموافقة على الشرح."
        "a11y_off" -> "وجّهه خطوة بخطوة: إمكانية الوصول ← سبّاق ← «موافق» على «إعداد محظور» ← معلومات التطبيق ← ⋮ ← السماح بالإعدادات المقيدة ← فعّل سبّاق."
        "no_access" -> "اعرض عليه الاشتراك أو مدّد له أيامًا من صفحته."
        "no_conditions" -> "ساعده في ضبط السعر أو الوقت في «طلبات تناسبك»."
        "not_started", "stopped" -> "اطلب منه الضغط على «ابدأ» أو زر التشغيل العائم."
        "no_offers" -> "تأكد أن تطبيق الرحلات مفتوح ومتصل، وأنه من التطبيقات التي يقرؤها سبّاق."
        "no_accept" -> "افتح صفحته وانظر «تحليل الرفض»: الشروط قد تكون أضيق من العروض."
        else -> ""
    } else when (step) {
        "no_report" -> "Ask them to open Sabbaq and sign in, and check their internet."
        "no_disclosure" -> "Ask them to press «Start» and accept the explanation."
        "a11y_off" -> "Guide them: Accessibility → Sabbaq → «OK» on «Restricted setting» → App info → ⋮ → Allow restricted settings → turn Sabbaq on."
        "no_access" -> "Offer a subscription, or extend days from their page."
        "no_conditions" -> "Help them set a price or time in «Orders that suit you»."
        "not_started", "stopped" -> "Ask them to press «Start» or the floating start button."
        "no_offers" -> "Check the ride app is open and online, and one Sabbaq reads."
        "no_accept" -> "Open their page and read «Rejection analysis»: the conditions may be narrower than the offers."
        else -> ""
    }

    /** Drivers per step, in the order of the steps. */
    fun counts(list: List<StuckDriver>): List<Pair<String, Int>> =
        list.groupingBy { it.step }.eachCount().entries.sortedBy { STEPS.indexOf(it.key).let { i -> if (i < 0) 99 else i } }.map { it.key to it.value }
}
