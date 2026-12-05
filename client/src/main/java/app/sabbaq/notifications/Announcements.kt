package app.sabbaq.notifications

import app.sabbaq.fleet.BackgroundRetry
import android.content.Context
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** A button on an announcement: its words and an https link or one of Sabbaq's pages («app:account»). */
data class AnnouncementButton(val label: String, val url: String)

/** One announcement from the administration (0068). */
data class Announcement(val id: Long, val title: String, val body: String, val icon: String, val buttons: List<AnnouncementButton>)

/**
 * The announcements board (owner, 2026-11-09): what the administration broadcasts shows once per
 * announcement, as a popup in the middle of the app, when Sabbaq is opened from closed. The rules for
 * an icon and a button are the server's private.announcement_errors word for word (AnnouncementsTest).
 */
object Announcements {
    private const val PREFS = "sabbaq_announcements"
    private const val KEY_SHOWN = "shown_ids"
    /** Shown ids kept, newest last; older ones have long ended. */
    private const val KEEP = 200

    val ICONS = listOf("campaign", "celebration", "gift", "star", "info", "warning", "update", "discount")
    val APP_PAGES = listOf("app:account", "app:support", "app:referrals", "app:zones", "app:settings")
    const val MAX_BUTTONS = 3
    const val MAX_TITLE = 80
    const val MAX_BODY = 800
    const val MAX_LABEL = 30
    private val WEB = Regex("^https://[^\\s/]+\\.\\S+$")

    // The server's rule, and on the phone a real https address too: no user part to disguise the host («user@evil»),
    // no control or direction marks (audit A4-20).
    fun validUrl(url: String): Boolean = url in APP_PAGES || (url.length <= 300 && WEB.matches(url) &&
        url.none { it.isISOControl() || it in '​'..'‏' || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' } &&
        runCatching { java.net.URI(url) }.getOrNull()?.let { it.scheme == "https" && it.rawUserInfo == null && !it.host.isNullOrEmpty() } == true)

    /** Why the server would refuse this draft (its own codes), or null when it is accepted. */
    fun error(title: String, body: String, icon: String, buttons: List<AnnouncementButton>): String? = when {
        title.trim().length !in 1..MAX_TITLE -> "bad_title"
        body.length > MAX_BODY -> "bad_body"
        icon !in ICONS -> "bad_icon"
        buttons.size > MAX_BUTTONS -> "bad_buttons"
        buttons.any { it.label.trim().length !in 1..MAX_LABEL } -> "bad_button_label"
        buttons.any { !validUrl(it.url.trim()) } -> "bad_button_url"
        else -> null
    }

    /** The server's list; anything the app cannot show safely is dropped, never shown half. */
    fun parse(body: String): List<Announcement> = runCatching { Json.parseToJsonElement(body) as JsonArray }.getOrNull().orEmpty()
        .mapNotNull { e -> (e as? JsonObject)?.let(::parseOne) }

    /** One announcement from its object, or null when the app cannot show it safely. */
    fun parseOne(o: JsonObject): Announcement? = run {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return@run null
            val buttons = (o["buttons"] as? JsonArray).orEmpty().mapNotNull { b ->
                val x = b as? JsonObject ?: return@mapNotNull null
                AnnouncementButton((x["label"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return@mapNotNull null,
                    (x["url"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return@mapNotNull null)
            }
            Announcement(id, s("title")?.trim().orEmpty(), s("body").orEmpty(), s("icon") ?: "campaign", buttons)
                .takeIf { error(it.title, it.body, it.icon, it.buttons) == null }
        }

    /** The one to show on this opening: the newest not shown yet on this phone. */
    fun next(list: List<Announcement>, shown: Set<Long>): Announcement? = list.firstOrNull { it.id !in shown }

    private val state = MutableStateFlow<Announcement?>(null)
    /** The announcement on screen now, or null. */
    val current: StateFlow<Announcement?> = state.asStateFlow()

    // Per account (its one-way key): an announcement one driver saw on a shared phone still shows to the next (A4-07).
    private fun shownKey(): String = SupabaseClient.accountKey()?.let { "${KEY_SHOWN}_$it" } ?: KEY_SHOWN

    private fun shownIds(context: Context): List<Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(shownKey(), null)
            ?.split(',')?.mapNotNull { it.trim().toLongOrNull() }.orEmpty()

    /**
     * Once per cold start: asks the server and puts the newest unseen announcement on screen. It is
     * recorded as shown before it appears, so a crash or a killed app never shows it twice.
     */
    suspend fun checkOnOpen(context: Context) {
        if (!fetchAndShow(context)) {
            val app = context.applicationContext
            BackgroundRetry.retry("announcements") { fetchAndShow(app) }
        }
    }

    /** False only when the server did not answer: the caller then asks again in the background. */
    private suspend fun fetchAndShow(context: Context): Boolean = fetching.withLock {
        if (state.value != null) return@withLock true
        // No account: nothing to ask, and nothing to retry until the next open (audit 03 M-05: retried every 30 minutes
        // without end). An answer for an account that signed out meanwhile is not shown to the next one.
        val key = SupabaseClient.accountKey() ?: return@withLock true
        val body = SupabaseClient.announcements().getOrNull() ?: return@withLock false
        if (SupabaseClient.accountKey() != key) return@withLock true
        val shown = shownIds(context)
        val pick = next(parse(body), shown.toSet()) ?: return@withLock true
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(shownKey(), (shown + pick.id).takeLast(KEEP).joinToString(",")).apply()
        state.value = pick
        runCatching { SupabaseClient.announcementSeen(pick.id, clicked = false) }
        true
    }

    /** The open's ask and its background retry, one at a time: never two popups for one announcement. */
    private val fetching = kotlinx.coroutines.sync.Mutex()

    /** Closes the popup; a tapped button is counted once for the administration. */
    suspend fun dismiss(clicked: Boolean) {
        val shown = state.value ?: return
        state.value = null
        if (clicked) runCatching { SupabaseClient.announcementSeen(shown.id, clicked = true) }
    }
}
