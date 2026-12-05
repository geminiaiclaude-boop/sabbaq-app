package app.sabbaq.ui

import app.sabbaq.network.SupabaseClient
import app.sabbaq.payments.Payments

/**
 * The administration's WhatsApp number for the driver's country (the transfer settings), else the public offer's.
 * payment_offer refuses a blocked account (0048), so a closed account's only action on «حسابك موقوف» found no number;
 * the support page already fell back to the public number.
 */
internal object SupportContact {
    /** The digits wa.me takes (audit 04 4.16: a «+» or spaces in the setting made the link fail); null for no number. */
    fun pick(paymentNumber: String?, publicNumber: String?): String? =
        digits(paymentNumber) ?: digits(publicNumber)

    private fun digits(raw: String?): String? = raw?.filter { it in '0'..'9' }?.takeIf { it.length in 8..15 }

    suspend fun whatsapp(): String? {
        val fromPayments = runCatching { Payments.offer().getOrNull()?.validWhatsapp }.getOrNull()
        if (fromPayments != null) return fromPayments
        return pick(null, runCatching { SupabaseClient.fetchPublicOffer().getOrNull()?.adminWhatsapp }.getOrNull())
    }
}

/**
 * The waiting trial on «بلا وصول» is tried again until the server answers about it. One network failure used to end it
 * for the rest of the visit (handbook §4, new-user sequence 2: «فلا يبقى معلّقًا بلا تجربة»).
 */
internal object TrialRetry {
    /** True when this attempt settled the trial: started, or refused by the server; a failed request tries again. */
    fun settled(result: Result<Boolean>): Boolean = result.isSuccess || when (TrialError.kind(result.exceptionOrNull()?.message)) {
        TrialError.Kind.CANNOT, TrialError.Kind.RELOGIN -> true
        else -> false
    }
}
