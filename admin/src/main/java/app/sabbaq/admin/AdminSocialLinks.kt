package app.sabbaq.admin

import app.sabbaq.fleet.SocialLinks
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The administrator's side of «حسابات سبّاق» (audit 23 A-12): a link as it is stored (WhatsApp's tracking parameters
 * dropped, a typed number made a wa.me link) and an example per platform. The drivers' app only reads and opens the
 * stored links (SocialLinks), so these live in the administration app.
 */
object AdminSocialLinks {
    /** A phone number as a WhatsApp chat link: «0501234567» (Saudi) or «+962 7…» become https://wa.me/<digits>. */
    fun numberLink(input: String): String? {
        val digits = input.filter { it.isDigit() }.map { c ->
            when (c) { in '٠'..'٩' -> '0' + (c - '٠'); in '۰'..'۹' -> '0' + (c - '۰'); else -> c }
        }.joinToString("")
        if (input.any { it.isLetter() } || digits.isEmpty()) return null
        val e164 = when {
            digits.startsWith("00") -> digits.drop(2)
            digits.length == 10 && digits.startsWith("05") -> "966" + digits.drop(1)
            // A Jordanian mobile written locally (07X…), as the support numbers are (AdminInputs.whatsapp; audit A4-20).
            digits.length == 10 && digits.startsWith("07") && digits[2] in "789" -> "962" + digits.drop(1)
            else -> digits
        }
        // An international number never starts with 0: a local one left as it is was a dead link.
        return if (e164.length in 8..15 && e164[0] != '0') "https://wa.me/$e164" else null
    }

    /**
     * The link as it is stored: WhatsApp's share button appends tracking parameters
     * (`?s=cl&p=a&iam=2`) that the invite does not need and the server rule refuses, so a WhatsApp
     * group or channel link keeps only its address. Other platforms keep their link as written.
     */
    fun normalize(kind: String, url: String): String {
        val t = url.trim()
        if (kind == SocialLinks.QUICK && !t.startsWith("https://", ignoreCase = true)) numberLink(t)?.let { return it }
        return if (kind == "whatsapp_group" || kind == "whatsapp_channel" || kind == SocialLinks.QUICK) t.substringBefore('#').substringBefore('?') else t
    }

    /** Example of an accepted link, for the administrator. */
    fun example(kind: String): String = when (kind) {
        SocialLinks.QUICK -> "https://chat.whatsapp.com/…  /  https://wa.me/9665…  /  05…"
        "whatsapp_group" -> "https://chat.whatsapp.com/…"
        "whatsapp_channel" -> "https://whatsapp.com/channel/…"
        "facebook" -> "https://www.facebook.com/…"
        "tiktok" -> "https://www.tiktok.com/@…"
        "instagram" -> "https://www.instagram.com/…"
        "snapchat" -> "https://www.snapchat.com/add/…"
        "x" -> "https://x.com/…"
        "youtube" -> "https://www.youtube.com/@…"
        "telegram" -> "https://t.me/…"
        else -> "https://…"
    }
}

/**
 * Read in the administration layer, not the screen (Gemini 279 #87). The administration's rows (kind, link, shown), or null when the answer is not a list: shown as empty rows, one
 * saved by mistake wrote a blank over the real link.
 */
internal fun adminSocialRows(body: String): List<Triple<String, String, Boolean>>? = adminSocialRowsAt(body)?.map { Triple(it.kind, it.url, it.enabled) }

/** One row with the time it was last saved (audit 19 M-09: the server's «updated_at» was dropped). */
internal data class AdminSocialRow(val kind: String, val url: String, val enabled: Boolean, val updatedAt: java.time.Instant?)

internal fun adminSocialRowsAt(body: String): List<AdminSocialRow>? {
    val rows = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonArray }.getOrNull() ?: return null
    return rows.mapNotNull { e ->
        val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
        val kind = (o["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        AdminSocialRow(kind, (o["url"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty(), (o["enabled"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull == true,
            (o["updated_at"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() })
    }
}
