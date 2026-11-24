package app.sabbaq.ui.admin

import app.sabbaq.LocaleManager

/**
 * An administrator's role (0124): «full» sees the whole panel; «support» the drivers, support and diagnosis;
 * «payments» the drivers and the money. The server decides every call (public.is_admin with the role's functions);
 * the panel only shows what the role can use, so a limited administrator is not offered pages the server refuses.
 */
object AdminRoles {
    const val FULL = "full"
    const val SUPPORT = "support"
    const val PAYMENTS = "payments"
    val ALL = listOf(FULL, SUPPORT, PAYMENTS)

    fun of(wire: String?): String = wire?.takeIf { it in ALL } ?: FULL

    fun sections(role: String): List<AdminSection> = when (role) {
        SUPPORT -> listOf(AdminSection.HOME, AdminSection.DRIVERS, AdminSection.COMMS, AdminSection.DIAGNOSIS)
        PAYMENTS -> listOf(AdminSection.HOME, AdminSection.DRIVERS, AdminSection.PAYMENTS)
        else -> AdminSection.entries
    }

    fun commsParts(role: String): List<CommsPart> = if (role == SUPPORT) listOf(CommsPart.SUPPORT) else CommsPart.entries

    /** The bank details stay with a full administrator. */
    fun paymentsParts(role: String): List<PaymentsPart> =
        if (role == PAYMENTS) listOf(PaymentsPart.REQUESTS, PaymentsPart.REVENUE, PaymentsPart.CODES) else PaymentsPart.entries

    fun label(role: String): String {
        val ar = LocaleManager.isArabic()
        return when (role) {
            SUPPORT -> if (ar) "الدعم" else "Support"
            PAYMENTS -> if (ar) "المدفوعات" else "Payments"
            else -> if (ar) "كاملة" else "Full"
        }
    }

    fun describe(role: String): String {
        val ar = LocaleManager.isArabic()
        return when (role) {
            SUPPORT -> if (ar) "السائقون ورحلتهم وملاحظاتهم، والدعم، وتشخيص الشكاوى." else "Drivers, their journey and notes, support and complaint diagnosis."
            PAYMENTS -> if (ar) "السائقون، وطلبات التحويل، والإيرادات، وأكواد التفعيل، وتمديد الأيام." else "Drivers, transfer requests, revenue, activation codes and extra days."
            else -> if (ar) "كل اللوحة." else "The whole panel."
        }
    }
}
