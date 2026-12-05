package app.sabbaq.notifications

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * A fare as the driver's ride app shows it: Petra's in Jordanian dinars with three decimals, the others in riyals with
 * two. Every accepted order used to say «ر.س»/"SAR" rounded to one decimal, so a Petra fare of 2.750 read «2.8 ر.س».
 */
object FareText {
    enum class Currency(val scale: Int, val arShort: String, val enShort: String, val arSpoken: String, val enSpoken: String) {
        SAR(2, "ر.س", "SAR", "ريال", "SAR"),
        JOD(3, "د.أ", "JOD", "دينار", "JOD"),
    }

    /** The currency of [provider]'s fares; unknown or missing stays the riyal, as before. */
    fun currencyOf(provider: String?): Currency = if (provider?.lowercase() == "petra") Currency.JOD else Currency.SAR

    /** The amount without trailing zeros: 25.50 is «25.5», 20.00 is «20», 2.750 is «2.75». */
    fun amount(value: BigDecimal, currency: Currency): String =
        value.setScale(currency.scale, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /** «2.75 د.أ» / "2.75 JOD", for written text. */
    fun written(value: BigDecimal, provider: String?, arabic: Boolean): String {
        val currency = currencyOf(provider)
        return "${amount(value, currency)} ${if (arabic) currency.arShort else currency.enShort}"
    }

    /** «2.75 دينار» / "2.75 JOD", for the voice. */
    fun spoken(value: BigDecimal, provider: String?, arabic: Boolean): String {
        val currency = currencyOf(provider)
        return "${amount(value, currency)} ${if (arabic) currency.arSpoken else currency.enSpoken}"
    }
}
