package app.sabbaq.fleet

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.sabbaq.LocaleManager
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One of Sabbaq's accounts: the platform and its link. */
data class SocialLink(val kind: String, val url: String)

/**
 * Sabbaq's social accounts (0032): the WhatsApp group, Facebook, TikTok and the rest, set by the
 * administration. Kept on the phone so «مجتمع سبّاق» shows offline; only a link on the platform's
 * own https domain is ever opened, the same rule as the server's private.social_link_ok.
 */
object SocialLinks {
    private const val PREFS = "sabbaq_social"
    private const val KEY = "links_v1"

    /** Every platform, in the order the administration and the drivers see them. */
    val KINDS = listOf("whatsapp_quick", "whatsapp_group", "facebook", "tiktok", "whatsapp_channel", "instagram", "snapchat", "x", "youtube", "telegram")

    /** The domain rule after «https://» for each platform, word for word the server's (SocialLinksTest). */
    internal val PATTERNS = mapOf(
        "whatsapp_quick" to "(chat\\.whatsapp\\.com/[A-Za-z0-9]+/?|(www\\.)?whatsapp\\.com/channel/[A-Za-z0-9]+/?|wa\\.me/[0-9]{8,15}/?)$",
        "whatsapp_group" to "chat\\.whatsapp\\.com/[A-Za-z0-9]+/?$",
        "whatsapp_channel" to "(www\\.)?whatsapp\\.com/channel/[A-Za-z0-9]+/?$",
        "facebook" to "(www\\.|m\\.|web\\.)?(facebook\\.com|fb\\.com)/.+",
        "tiktok" to "(www\\.|vm\\.|vt\\.)?tiktok\\.com/.+",
        "instagram" to "(www\\.)?instagram\\.com/.+",
        "snapchat" to "(www\\.)?snapchat\\.com/.+",
        "x" to "(www\\.)?(x\\.com|twitter\\.com)/.+",
        "youtube" to "(www\\.|m\\.)?(youtube\\.com/.+|youtu\\.be/.+)",
        "telegram" to "t\\.me/.+",
    )
    private val RULES = PATTERNS.mapValues { (_, r) -> Regex("^https://$r") }

    @Volatile private var appContext: Context? = null
    private val state = MutableStateFlow<List<SocialLink>>(emptyList())
    /** The community rows; the quick button is not one of them. */
    val links: StateFlow<List<SocialLink>> = state.asStateFlow()
    private val quickState = MutableStateFlow<SocialLink?>(null)
    /** The WhatsApp quick button above the bottom bar (0069), or null when the administration has not set it. */
    val quick: StateFlow<SocialLink?> = quickState.asStateFlow()

    private fun publish(list: List<SocialLink>) {
        state.value = list.filter { it.kind != QUICK }
        quickState.value = list.firstOrNull { it.kind == QUICK }
    }

    const val QUICK = "whatsapp_quick"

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
        if (kind == QUICK && !t.startsWith("https://", ignoreCase = true)) numberLink(t)?.let { return it }
        return if (kind == "whatsapp_group" || kind == "whatsapp_channel" || kind == QUICK) t.substringBefore('#').substringBefore('?') else t
    }

    /** A link of [kind] that may be opened: https, on the platform's own domain, no spaces, 300 characters at most. */
    fun valid(kind: String, url: String): Boolean =
        url.length <= 300 && url.none { it.isWhitespace() || hidden(it) } && RULES[kind]?.containsMatchIn(url) == true &&
            // A real https address as the announcements' links (audit 03 N-03): no control or direction marks, no user part.
            runCatching { java.net.URI(url) }.getOrNull()?.let { it.scheme == "https" && it.rawUserInfo == null && !it.host.isNullOrEmpty() } == true

    /** A control character or an invisible direction mark: a link can be made to read as another with them. */
    private fun hidden(c: Char): Boolean = c.isISOControl() || c.code in 0x200B..0x200F || c.code in 0x202A..0x202E || c.code in 0x2066..0x2069

    /** The server's list, valid entries only, in the platforms' order. */
    fun parse(body: String): List<SocialLink> = runCatching { Json.parseToJsonElement(body) as JsonArray }.getOrNull().orEmpty()
        .mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val kind = (o["kind"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val url = (o["url"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return@mapNotNull null
            SocialLink(kind, url).takeIf { valid(kind, url) }
        }.sortedBy { KINDS.indexOf(it.kind) }

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { publish(parse(it)) }
    }

    /** True when the server answered. */
    suspend fun refresh(): Boolean {
        val body = SupabaseClient.socialLinks().getOrNull() ?: return false
        publish(parse(body))
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY, body)?.apply()
        return true
    }

    /** Opens the link in its app (or the browser); false when nothing can open it. */
    fun open(context: Context, link: SocialLink): Boolean {
        if (!valid(link.kind, link.url)) return false
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun label(kind: String): String {
        val ar = LocaleManager.isArabic()
        return when (kind) {
            QUICK -> if (ar) "زر واتساب السريع" else "WhatsApp quick button"
            "whatsapp_group" -> if (ar) "مجموعة واتساب" else "WhatsApp group"
            "whatsapp_channel" -> if (ar) "قناة واتساب" else "WhatsApp channel"
            "facebook" -> if (ar) "فيسبوك" else "Facebook"
            "tiktok" -> if (ar) "تيك توك" else "TikTok"
            "instagram" -> if (ar) "إنستغرام" else "Instagram"
            "snapchat" -> if (ar) "سناب شات" else "Snapchat"
            "x" -> if (ar) "إكس (تويتر)" else "X (Twitter)"
            "youtube" -> if (ar) "يوتيوب" else "YouTube"
            "telegram" -> if (ar) "تيليجرام" else "Telegram"
            else -> kind
        }
    }

    /** What the driver finds there, one line. */
    fun purpose(kind: String): String {
        val ar = LocaleManager.isArabic()
        return when (kind) {
            QUICK -> if (ar) "مجتمع سبّاق على واتساب بضغطة" else "Sabbaq's WhatsApp community in one tap"
            "whatsapp_group" -> if (ar) "اسأل وتعلّم من سائقي سبّاق مباشرة" else "Ask and learn from other Sabbaq drivers"
            "whatsapp_channel", "telegram" -> if (ar) "أخبار سبّاق وتحديثاته أولًا بأول" else "Sabbaq news and updates as they happen"
            "tiktok", "youtube" -> if (ar) "شروحات قصيرة ونصائح لقبول أكثر" else "Short guides and tips to accept more"
            else -> if (ar) "تابع سبّاق" else "Follow Sabbaq"
        }
    }

    /** Example of an accepted link, for the administrator. */
    fun example(kind: String): String = when (kind) {
        QUICK -> "https://chat.whatsapp.com/…  /  https://wa.me/9665…  /  05…"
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
