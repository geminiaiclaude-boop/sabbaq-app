package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * One driver on «رحلة السائق» (0118): who they are, the stages of the cycle they reached (proven by their phone's
 * telemetry), what is in their way now ([step], the driver page's rules, 0092) and the last time we reached them.
 */
data class JourneyDriver(
    val id: String,
    val name: String,
    val phone: String?,
    val createdAt: Instant?,
    val status: String?,
    val plan: String?,
    val stages: Set<String>,
    val firstAccept: Instant?,
    val lastSeen: Instant?,
    val step: String,
    val contactAt: Instant?,
    val contactChannel: String?,
    val contactStep: String?,
    val contacts: Int,
)

/** The page's answer: the scope, the median to the first accept, and every driver of the scope. */
data class JourneyReport(val scope: String, val days: Int, val medianHoursToAccept: Double?, val drivers: List<JourneyDriver>,
                         /** The scope's own size (0141; null before it): more than [drivers] when the list is capped. */
                         val total: Int? = null)

/** A stage of the cycle: how many reached it, how many stopped right before it, and the share of the scope it holds. */
/** The driver after a contact the page recorded itself (audit 19 H-02: the whole page was asked again after each one). */
fun JourneyDriver.contacted(channel: String, at: Instant = Instant.now()): JourneyDriver =
    copy(contactAt = at, contactChannel = channel, contactStep = step, contacts = contacts + 1)

data class JourneyStage(val stage: String, val reached: Int, val stoppedBefore: Int, val reachedPct: Int)

/**
 * «رحلة السائق» (owner, 2026-11-22): the «new driver's journey» card as a full page, merged with the stuck drivers. Ten
 * stages from sign-up to accepting steadily; the counts are drawn from the list of drivers itself, so a number and the
 * drivers it opens always agree, and for the new drivers they equal the card's (0071, `driver_journey_page_test.sql`).
 */
object DriverJourneys {
    const val NEW = "new"
    const val ACTIVE = "active"
    const val OK = "ok"

    /** The periods of the new drivers' scope; the server takes 1–60 days, as the card (0071). */
    val PERIODS = listOf(7, 30, 60)

    /** The stages in order. A driver «reached» a stage only having reached every one before it, as the card counts. */
    val STAGES = listOf("signed_up", "access", "app_on", "disclosure", "a11y", "conditions", "monitoring", "first_offer", "first_accept", "continuing")

    fun parse(o: JsonObject): JourneyReport {
        if (o.bool("ok") != true) throw IllegalStateException(o.str("error") ?: "failed")
        return JourneyReport(
            scope = o.str("scope") ?: NEW,
            days = o.int("days") ?: 30,
            medianHoursToAccept = (o["median_hours_to_accept"] as? JsonPrimitive)?.doubleOrNull,
            drivers = (o["drivers"] as? JsonArray).orEmpty().mapNotNull { e ->
                val d = e as? JsonObject ?: return@mapNotNull null
                val firstAccept = d.instant("first_accept")
                JourneyDriver(
                    id = d.str("id") ?: return@mapNotNull null,
                    name = d.str("full_name").orEmpty(),
                    phone = d.str("phone"),
                    createdAt = d.instant("created_at"),
                    status = d.str("status"),
                    plan = d.str("plan"),
                    stages = buildSet {
                        add("signed_up")
                        if (d.bool("access") == true) add("access")
                        if (d.bool("app_on") == true) add("app_on")
                        if (d.bool("disclosure") == true) add("disclosure")
                        if (d.bool("a11y") == true) add("a11y")
                        if (d.bool("conditions") == true) add("conditions")
                        if (d.bool("monitoring") == true) add("monitoring")
                        if (d.bool("saw_offer") == true) add("first_offer")
                        if (firstAccept != null) add("first_accept")
                        if (d.bool("continuing") == true) add("continuing")
                    },
                    firstAccept = firstAccept,
                    lastSeen = d.instant("last_seen"),
                    // A step this build does not know reads as the first one, never as «nothing in the way».
                    step = d.str("step")?.takeIf { it == OK || it in StuckDrivers.STEPS } ?: StuckDrivers.STEPS.first(),
                    contactAt = d.instant("contact_at"),
                    contactChannel = d.str("contact_channel"),
                    contactStep = d.str("contact_step"),
                    contacts = d.int("contacts") ?: 0,
                )
            },,
            total = o.int("cohort_total")
        )
    }

    /** How many stages in a row, from the first, the driver reached. */
    fun depth(d: JourneyDriver): Int = STAGES.indexOfFirst { it !in d.stages }.let { if (it < 0) STAGES.size else it }

    /** The stage the driver stopped before, or null when they reached every one (accepting steadily). */
    fun stoppedBefore(d: JourneyDriver): String? = STAGES.getOrNull(depth(d))

    fun stages(drivers: List<JourneyDriver>): List<JourneyStage> = STAGES.mapIndexed { i, stage ->
        val reached = drivers.count { depth(it) > i }
        val before = if (i == 0) reached else drivers.count { depth(it) == i }
        JourneyStage(stage, reached, if (i == 0) 0 else before, if (drivers.isEmpty()) 0 else reached * 100 / drivers.size)
    }

    /** The stage most drivers stopped before, or null when nobody stopped. */
    fun biggestStop(drivers: List<JourneyDriver>): JourneyStage? = stages(drivers).filter { it.stoppedBefore > 0 }.maxByOrNull { it.stoppedBefore }

    /**
     * The drivers to show: stopped before [stage] (null = every driver not accepting steadily), matching [query] by name
     * or phone digits, newest sign-up first.
     */
    fun filter(drivers: List<JourneyDriver>, stage: String?, query: String): List<JourneyDriver> {
        val q = query.trim().lowercase()
        val digits = AdminInputs.digits(q)
        return drivers.filter { if (stage == null) stoppedBefore(it) != null else stoppedBefore(it) == stage }
            .filter { d ->
                q.isEmpty() || d.name.lowercase().contains(q) ||
                    // Leading zeros dropped first, three digits still needed: «000» matched every number (audit A6-13).
                    digits.trimStart('0').let { needle -> needle.length >= 3 && d.phone?.let(AdminInputs::digits)?.contains(needle) == true }
            }
            .sortedByDescending { it.createdAt ?: Instant.MIN }
    }

    /** Whether guidance can go to the driver: a step in their way, and an account that is not banned or rejected. */
    fun guidable(d: JourneyDriver): Boolean = d.step in StuckDrivers.STEPS && d.status != "banned" && d.status != "rejected"

    /** The drivers to guide, grouped by the step in their way, each group with its own guidance (in step order). */
    fun guideGroups(drivers: List<JourneyDriver>): List<Pair<String, List<JourneyDriver>>> =
        drivers.filter(::guidable).groupBy { it.step }.entries.sortedBy { StuckDrivers.STEPS.indexOf(it.key) }.map { it.key to it.value }

    fun contacted(drivers: List<JourneyDriver>): Int = drivers.count { it.contactAt != null }

    /** The button the in-app guidance carries: the page of the app where the step is done. */
    fun guideAction(step: String): String = when (step) {
        "no_disclosure", "a11y_off", "not_started", "stopped" -> "open_setup"
        "no_access" -> "open_account"
        "no_conditions", "no_accept" -> "open_filters"
        else -> ""
    }

    fun guideTitle(): String = if (LocaleManager.isArabic()) "خطوتك التالية في سبّاق" else "Your next step in Sabbaq"

    /** A stage once reached. */
    fun stageLabel(stage: String): String = if (LocaleManager.isArabic()) when (stage) {
        "signed_up" -> "سجّل حسابًا"
        "access" -> "بدأت تجربته أو اشتراكه"
        "app_on" -> "فتح سبّاق واتصل تطبيقه"
        "disclosure" -> "وافق على شرح القبول التلقائي"
        "a11y" -> "فعّل خدمة الوصول"
        "conditions" -> "ضبط شرطًا"
        "monitoring" -> "شغّل المتابعة"
        "first_offer" -> "وصله أول طلب"
        "first_accept" -> "قبل سبّاق له أول طلب"
        "continuing" -> "مستمر: قُبل له طلب في آخر 3 أيام"
        else -> stage
    } else when (stage) {
        "signed_up" -> "Signed up"
        "access" -> "Trial or plan started"
        "app_on" -> "Opened Sabbaq, the app reported"
        "disclosure" -> "Accepted the auto-accept explanation"
        "a11y" -> "Turned accessibility on"
        "conditions" -> "Set a condition"
        "monitoring" -> "Started monitoring"
        "first_offer" -> "Saw a first offer"
        "first_accept" -> "First accept confirmed"
        "continuing" -> "Still accepting: an accept in the last 3 days"
        else -> stage
    }

    /** What the administration can do about the drivers who stopped before [stage]. */
    fun stageHint(stage: String): String = if (LocaleManager.isArabic()) when (stage) {
        "access" -> "لم تبدأ التجربة: راجع «حالة التجربة» وأكواد التفعيل."
        "app_on" -> "لم يصل الجوال بعد الدخول: دليل الإعداد وإذن الإشعارات والبطارية."
        "disclosure" -> "لم يوافق على الشرح: اطلب منه الضغط على «ابدأ» والموافقة."
        "a11y" -> "خدمة الوصول لم تُفعَّل قط: أرشده خطوة بخطوة، وفي أندرويد 13 وما بعده عبر «السماح بالإعدادات المقيدة»."
        "conditions" -> "لم يضبط شرطًا: ساعده في السعر أو الوقت في «طلبات تناسبك»."
        "monitoring" -> "لم يضغط «ابدأ» قط رغم اكتمال الإعداد."
        "first_offer" -> "شغّل ولم يرَ طلبًا: تطبيق رحلات غير مدعوم أو لم يكن متاحًا فيه."
        "first_accept" -> "رأى طلبات ولم يُقبل شيء: شروطه أو القراءة؛ افتح «تشخيص الشكاوى»."
        "continuing" -> "قُبل له من قبل ولا قبول في آخر 3 أيام: عائقه الحالي في بطاقته."
        else -> ""
    } else when (stage) {
        "access" -> "No trial: check the trial setting and activation codes."
        "app_on" -> "No phone report after signing in: the setup guide, notifications and battery."
        "disclosure" -> "Did not accept the explanation: ask them to press «Start» and accept."
        "a11y" -> "Accessibility never turned on: guide them step by step, through «Allow restricted settings» on Android 13+."
        "conditions" -> "No condition set: help with the price or time in «Orders that suit you»."
        "monitoring" -> "Never pressed «Start» though setup is complete."
        "first_offer" -> "Started but saw no offer: an unsupported ride app, or offline in it."
        "first_accept" -> "Saw offers, nothing accepted: conditions or reading; open «Diagnose complaints»."
        "continuing" -> "Accepted before, none in the last 3 days: what is in their way now is on their card."
        else -> ""
    }

    fun channelLabel(channel: String?): String = if (LocaleManager.isArabic()) when (channel) {
        "whatsapp" -> "واتساب"
        "call" -> "اتصال"
        "notification" -> "إرشاد في التطبيق"
        else -> "—"
    } else when (channel) {
        "whatsapp" -> "WhatsApp"
        "call" -> "Call"
        "notification" -> "In-app guidance"
        else -> "—"
    }

    /** How long ago, in hours under two days and in days after, in the panel's language. */
    fun ago(at: Instant?, now: Instant = Instant.now()): String {
        at ?: return "—"
        val ar = LocaleManager.isArabic()
        val hours = Duration.between(at, now).toHours().coerceAtLeast(0)
        return when {
            hours < 1 -> if (ar) "قبل أقل من ساعة" else "under an hour ago"
            hours < 48 -> if (ar) "قبل $hours ساعة" else "$hours h ago"
            else -> (hours / 24).let { if (ar) "قبل $it يومًا" else "$it days ago" }
        }
    }
}
