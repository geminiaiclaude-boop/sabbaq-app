package app.sabbaq.network


import java.time.Instant

/** العرض العام الوحيد القادم من الخادم؛ السعر بالهللات ولا يُعامل كدفعة محلية. */
data class PublicOffer(
    val trialEnabled: Boolean,
    val trialDays: Int,
    val priceMinor: Int,
    val currency: String,
    val subscriptionDays: Int,
    val purchaseContactUrl: String? = null,
    /** wa.me digits of the administration's WhatsApp, set from the admin panel. */
    val adminWhatsapp: String? = null,
)

/** لقطة قراءة فقط من آخر `license_status` ناجح للجلسة الذاكرية الحالية. */
data class SubscriptionSnapshot(
    val state: LicenseState,
    val serverTime: Instant?,
    val validUntil: Instant?,
    val trialUntil: Instant?,
    val proUntil: Instant?,
    val trialEligible: Boolean?,
    val trialEnabled: Boolean?,
    val trialDays: Int?,
    /** Confirmed accepts the server counted for the account; null when the server does not send it. */
    val confirmedAccepts: Long? = null,
    /** The current access period's start, its kind and the last transfer's months (audit 32-11). */
    val periodStart: Instant? = null,
    val planKind: String? = null,
    val planMonths: Int? = null,
)
