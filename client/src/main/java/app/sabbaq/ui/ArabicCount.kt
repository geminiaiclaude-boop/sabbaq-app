package app.sabbaq.ui

import app.sabbaq.LocaleManager
import java.util.Locale

/**
 * Arabic month names with Western digits, the one numeral system used across the app
 * (fares, steppers, counters); "ar-SA" alone switches some devices to Arabic-Indic digits
 * and mixes "٠" with "0" on the same screen.
 */
val SabbaqLocale: Locale = Locale.forLanguageTag("ar-u-nu-latn")

/** The locale used to format dates and month names: Arabic (Latin digits) or English. */
internal fun sabbaqDateLocale(): Locale = if (LocaleManager.isArabic()) SabbaqLocale else Locale.ENGLISH

/**
 * Counted-noun agreement for the counts the UI shows. Arabic changes the noun form with the number
 * ("شرط واحد" / "شرطان" / "5 شروط" / "11 شرطًا" / "100 شرط"); English keeps the plain singular/plural.
 * Each function returns the phrase in whichever language is in force, so call sites stay unchanged.
 */
object ArabicCount {
    private fun ar(): Boolean = LocaleManager.isArabic()

    /**
     * The Arabic rule on the last two digits (CLDR): 3–10 take the plural ("103 أيام"), 11–99 the accusative singular
     * ("11 يومًا", "250 يومًا"), and 0, 100, 101, 102, 200… the genitive singular ("100 يوم"). 1 and 2 have their own
     * words; only the bare numbers 1 and 2 use them, so 101 and 102 read "101 يوم".
     */
    internal fun arabic(n: Int, one: String, two: String, few: String, many: String, other: String): String {
        if (n == 1) return one
        if (n == 2) return two
        val tail = Math.floorMod(n, 100)
        return when (tail) {
            in 3..10 -> "$n $few"
            in 11..99 -> "$n $many"
            else -> "$n $other"
        }
    }

    private fun english(n: Int, singular: String, plural: String): String = if (n == 1) "1 $singular" else "$n $plural"

    /** e.g. 1 → "شرط واحد" / "1 condition", else "5 شروط" / "5 conditions". */
    fun conditions(n: Int): String =
        if (!ar()) english(n, "condition", "conditions") else arabic(n, "شرط واحد", "شرطان", "شروط", "شرطًا", "شرط")

    /** Accusative form used after a verb in Arabic; plain plural in English. */
    fun conditionsObject(n: Int): String =
        if (!ar()) english(n, "condition", "conditions") else arabic(n, "شرطًا واحدًا", "شرطين", "شروط", "شرطًا", "شرط")

    /** Corners of a drawn zone. */
    fun points(n: Int): String =
        if (!ar()) english(n, "point", "points") else arabic(n, "نقطة واحدة", "نقطتان", "نقاط", "نقطة", "نقطة")

    /** Remaining steps. */
    fun steps(n: Int): String =
        if (!ar()) english(n, "step", "steps") else arabic(n, "خطوة واحدة", "خطوتان", "خطوات", "خطوة", "خطوة")

    /** Permissions/requirements. */
    fun permissions(n: Int): String =
        if (!ar()) english(n, "permission", "permissions") else arabic(n, "إذن واحد", "إذنان", "أذونات", "إذنًا", "إذن")

    /** Unread notifications. */
    fun unreadNotifications(n: Int): String =
        if (!ar()) english(n, "unread notification", "unread notifications")
        else arabic(n, "إشعار واحد غير مقروء", "إشعاران غير مقروءين", "إشعارات غير مقروءة", "إشعارًا غير مقروء", "إشعار غير مقروء")

    /** Days. */
    fun days(n: Int): String =
        if (!ar()) english(n, "day", "days") else arabic(n, "يوم واحد", "يومان", "أيام", "يومًا", "يوم")

    fun days(n: Int?): String = days(n ?: 0)

    /** Phones, after «على» or «من» in Arabic (the signed-in phones card). */
    fun phones(n: Int): String =
        if (!ar()) english(n, "phone", "phones") else arabic(n, "جوال واحد", "جوالين", "جوالات", "جوالًا", "جوال")

    /** How many times («signed in 3 times»). */
    fun times(n: Int): String =
        if (!ar()) english(n, "time", "times") else arabic(n, "مرة واحدة", "مرتين", "مرات", "مرة", "مرة")

    /** Days still left: «باقي يومان» / «2 days left». */
    fun daysLeft(n: Int): String = if (ar()) "باقي ${days(n)}" else if (n == 1) "1 day left" else "$n days left"

    /** Devices (the administration's counts, audit 21 MED-05.2). */
    fun devices(n: Long): String = n.coerceIn(0, Int.MAX_VALUE.toLong()).toInt().let {
        if (!ar()) english(it, "device", "devices") else arabic(it, "جهاز واحد", "جهازان", "أجهزة", "جهازًا", "جهاز")
    }

    /** Drivers. */
    fun drivers(n: Int): String =
        if (!ar()) english(n, "driver", "drivers") else arabic(n, "سائق واحد", "سائقان", "سائقين", "سائقًا", "سائق")

    /** Orders (the acceptance milestones). */
    fun orders(n: Int): String =
        if (!ar()) english(n, "order", "orders") else arabic(n, "طلب واحد", "طلبان", "طلبات", "طلبًا", "طلب")

    /** Months. */
    fun months(n: Int): String =
        if (!ar()) english(n, "month", "months") else arabic(n, "شهر واحد", "شهران", "أشهر", "شهرًا", "شهر")

    /** Seconds. */
    fun seconds(n: Int): String =
        if (!ar()) english(n, "second", "seconds") else arabic(n, "ثانية واحدة", "ثانيتين", "ثوانٍ", "ثانية", "ثانية")

    /** Minutes. */
    fun minutes(n: Int): String =
        if (!ar()) english(n, "minute", "minutes") else arabic(n, "دقيقة واحدة", "دقيقتين", "دقائق", "دقيقة", "دقيقة")

    /** Hours. */
    fun hours(n: Int): String =
        if (!ar()) english(n, "hour", "hours") else arabic(n, "ساعة واحدة", "ساعتين", "ساعات", "ساعة", "ساعة")
}
