package app.sabbaq.ui

import app.sabbaq.LocaleManager
import app.sabbaq.network.PublicOffer
import java.net.URLEncoder

/**
 * Where «اشترك» takes the driver. The administration's WhatsApp number (set from the admin
 * panel) comes first: a chat opens with a ready message stating the price and length, and the
 * administration replies with an activation code. A configured purchase page is the fallback.
 * Null means the server offers no purchase channel, and the UI must not show a purchase button.
 */
internal object PurchaseLink {
    private val whatsappDigits = Regex("^[1-9][0-9]{7,14}$")

    fun whatsappMessage(offer: PublicOffer): String =
        (if (LocaleManager.isArabic()) "مرحبًا، أرغب في الاشتراك في سبّاق (${CustomerCommerceCopy.offerSummary(offer)}). أرجو إرسال طريقة الدفع ورمز التفعيل." else "Hello, I would like to subscribe to Sabbaq (${CustomerCommerceCopy.offerSummary(offer)}). Please send the payment method and the activation code.")

    fun whatsappUrl(number: String, offer: PublicOffer): String? = chatUrl(number, whatsappMessage(offer))

    /** A chat with the administration about moving an account to a new device. */
    fun supportChatUrl(number: String): String? =
        chatUrl(number, if (LocaleManager.isArabic()) "مرحبًا، أحتاج إلى نقل حسابي في سبّاق إلى جهاز جديد." else "Hello, I need to move my Sabbaq account to a new device.")

    /** A WhatsApp chat with the administration from the support page. */
    fun supportQuestionUrl(number: String): String? =
        chatUrl(number, if (LocaleManager.isArabic()) "مرحبًا، أحتاج مساعدة من دعم سبّاق." else "Hello, I need help from Sabbaq support.")

    private fun chatUrl(number: String, message: String): String? {
        if (!whatsappDigits.matches(number)) return null
        val text = URLEncoder.encode(message, "UTF-8").replace("+", "%20")
        return "https://wa.me/$number?text=$text"
    }

    fun target(offer: PublicOffer?): Target? {
        offer ?: return null
        offer.adminWhatsapp?.let { number -> whatsappUrl(number, offer)?.let { return Target(it, viaWhatsapp = true) } }
        return offer.purchaseContactUrl?.takeIf(::safeWeb)?.let { Target(it, viaWhatsapp = false) }
    }

    /**
     * An https address with a host and no user part (audit 04 3.9): the sign-in screen opened the server's contact link
     * as given, so a changed setting could send it to «intent:» or a disguised host. Every caller now gets it checked.
     */
    internal fun safeWeb(url: String): Boolean = runCatching { java.net.URI(url) }.getOrNull()?.let {
        it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() && it.rawUserInfo == null
    } == true && url.none { it.isISOControl() }

    data class Target(val url: String, val viaWhatsapp: Boolean)
}
