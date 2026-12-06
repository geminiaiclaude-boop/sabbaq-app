package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.Instant

/** One notice the server sent this administrator (0208): where it opens ([target]) and its kind ([category]). */
data class AdminAlert(
    val id: String,
    val title: String,
    val body: String,
    val kind: String,
    val target: String?,
    val category: String,
    val read: Boolean,
    val createdAt: Instant?,
)

/** A page of notices, the unread count of each kind (and «all»), and whether older ones remain. */
data class AdminAlertPage(val items: List<AdminAlert>, val unread: Map<String, Int>, val hasMore: Boolean)

/**
 * The administration's own notices (owner 2026-12-03: «الإشعارات تفتح مكان البطاقة مباشرة مع عدم ضياعها»): read from the
 * server (my_admin_notices), so a notice removed from the phone's shade is still here, 90 days; each opens the place it
 * names. The same list feeds the page, the bell's count and the phone notifications (AdminInboxJob).
 */
object AdminAlerts {
    /** The page's tabs after «all» and «unread», in the server's order (private.admin_notice_categories). */
    val CATEGORIES = listOf("autoheal", "engine", "payments", "support", "drivers", "system", "agents", "other")
    const val PAGE = 50

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(body: String): AdminAlertPage {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return AdminAlertPage(emptyList(), emptyMap(), false)
        val items = (root["items"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            AdminAlert(
                id = s("id") ?: return@mapNotNull null,
                title = s("title").orEmpty(), body = s("body").orEmpty(), kind = s("kind") ?: "info",
                target = s("target")?.takeIf { it.isNotBlank() },
                category = s("category")?.takeIf { it in CATEGORIES } ?: "other",
                read = (o["read"] as? JsonPrimitive)?.booleanOrNull == true,
                createdAt = s("created_at")?.let { runCatching { Instant.parse(normalize(it)) }.getOrNull() },
            )
        }
        val unread = (root["unread"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.intOrNull?.let { k to it } }.toMap()
        return AdminAlertPage(items, unread, (root["has_more"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    /** Postgres writes «2026-12-03 10:00:00.123+00»; Instant.parse wants ISO-8601. */
    internal fun normalize(ts: String): String {
        var t = ts.trim().replace(' ', 'T')
        if (Regex("[+-]\\d{2}$").containsMatchIn(t)) t += ":00"
        return t
    }

    /** One page: a kind or all ([category] null), only the unread ones, older than [before]. */
    suspend fun load(category: String? = null, before: Instant? = null, unreadOnly: Boolean = false, limit: Int = PAGE): Result<AdminAlertPage> =
        SupabaseClient.rpcRaw("my_admin_notices", buildJsonObject {
            category?.let { put("p_category", it) }
            before?.let { put("p_before", it.toString()) }
            put("p_limit", limit)
            put("p_unread_only", unreadOnly)
        }).mapCatching { parse(it) }

    suspend fun markRead(ids: List<String>): Result<Int> =
        if (ids.isEmpty()) Result.success(0)
        else SupabaseClient.rpcRaw("my_admin_notices_read", buildJsonObject {
            put("p_ids", buildJsonArray { ids.take(200).forEach { add(JsonPrimitive(it)) } })
        }).mapCatching { it.trim().toIntOrNull() ?: 0 }

    /** Every unread notice of a kind ([category] null: all kinds). */
    suspend fun markAllRead(category: String?): Result<Int> =
        SupabaseClient.rpcRaw("my_admin_notices_read", buildJsonObject {
            category?.let { put("p_category", it) }
            put("p_all", true)
        }).mapCatching { it.trim().toIntOrNull() ?: 0 }

    /**
     * The page a notice opens, from its server target («autoheal:bolt:6.1» opens the self-repair card); an older server
     * sends none, and the notice's title names it as before (AdminDeepLink.targetOf).
     */
    // «other» (0217) marks a notice as the administration's when its title names no page: it opens nothing.
    fun destination(alert: AdminAlert): String? = (alert.target ?: AdminDeepLink.targetOf(alert.title))?.substringBefore(':')?.takeIf { it != "other" }

    /** How long ago, in whole units: (0, minutes) under an hour, (1, hours) under a day, (2, days); null without a time. */
    fun ago(at: Instant?, now: Instant): Pair<Int, Long>? {
        at ?: return null
        val minutes = java.time.Duration.between(at, now).toMinutes().coerceAtLeast(0)
        return when {
            minutes < 60 -> 0 to minutes
            minutes < 24 * 60 -> 1 to minutes / 60
            else -> 2 to minutes / (24 * 60)
        }
    }
}
