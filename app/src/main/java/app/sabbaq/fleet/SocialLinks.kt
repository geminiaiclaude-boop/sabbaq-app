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
    val KINDS = listOf("whatsapp_group", "facebook", "tiktok", "whatsapp_channel", "instagram", "snapchat", "x", "youtube", "telegram")

    /** The domain rule after «https://» for each platform, word for word the server's (SocialLinksTest). */
    internal val PATTERNS = mapOf(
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
    val links: StateFlow<List<SocialLink>> = state.asStateFlow()

    /**
     * The link as it is stored: WhatsApp's share button appends tracking parameters
     * (`?s=cl&p=a&iam=2`) that the invite does not need and the server rule refuses, so a WhatsApp
     * group or channel link keeps only its address. Other platforms keep their link as written.
     */
    fun normalize(kind: String, url: String): String {
        val t = url.trim()
        return if (kind == "whatsapp_group" || kind == "whatsapp_channel") t.substringBefore('#').substringBefore('?') else t
    }

    /** A link of [kind] that may be opened: https, on the platform's own domain, no spaces, 300 characters at most. */
    fun valid(kind: String, url: String): Boolean =
        url.length <= 300 && url.none { it.isWhitespace() } && RULES[kind]?.containsMatchIn(url) == true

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
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { state.value = parse(it) }
    }

    suspend fun refresh() {
        val body = SupabaseClient.socialLinks().getOrNull() ?: return
        state.value = parse(body)
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY, body)?.apply()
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
            "whatsapp_group" -> if (ar) "اسأل وتعلّم من سائقي سبّاق مباشرة" else "Ask and learn from other Sabbaq drivers"
            "whatsapp_channel", "telegram" -> if (ar) "أخبار سبّاق وتحديثاته أولًا بأول" else "Sabbaq news and updates as they happen"
            "tiktok", "youtube" -> if (ar) "شروحات قصيرة ونصائح لقبول أكثر" else "Short guides and tips to accept more"
            else -> if (ar) "تابع سبّاق" else "Follow Sabbaq"
        }
    }

    /** Example of an accepted link, for the administrator. */
    fun example(kind: String): String = when (kind) {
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
