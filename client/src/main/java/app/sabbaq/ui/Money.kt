package app.sabbaq.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.payments.Payments

/**
 * One way to show an amount and its currency on the driver's screens: hundredths for both currencies (Payments.money)
 * and the currency's name in the driver's language, never the raw code.
 */
internal object Money {
    fun format(minor: Int): String = Payments.money(minor)

    /** Outside composition (history rows built in an effect, commerce copy). The same words as pay_currency_*. */
    fun label(code: String, ar: Boolean = LocaleManager.isArabic()): String = when (code.trim().uppercase()) {
        "SAR" -> if (ar) "ر.س" else "SAR"
        "JOD" -> if (ar) "د.أ" else "JOD"
        else -> code
    }

    @Composable
    fun currencyLabel(code: String): String = when (code.trim().uppercase()) {
        "SAR" -> stringResource(R.string.pay_currency_sar)
        "JOD" -> stringResource(R.string.pay_currency_jod)
        else -> code
    }
}
