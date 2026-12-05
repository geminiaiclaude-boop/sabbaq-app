package app.sabbaq.admin

import app.sabbaq.notifications.Announcement
import app.sabbaq.notifications.Announcements
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant

/** A sent announcement as the administration lists it, with how many accounts saw it and tapped a button. */
internal data class SentAnnouncement(val item: Announcement, val audience: String, val live: Boolean, val endsAt: Instant?, val shown: Long, val clicked: Long,
    val driverName: String? = null,
    /** Published for a later start (0123): drivers see it from [startsAt]. */
    val scheduled: Boolean = false, val startsAt: Instant? = null)

/** «ok» and «error» of an administration write (publish, stop, save): ok null when the answer is not an object. */
internal data class AdminReply(val ok: Boolean?, val error: String?)

internal fun adminReply(body: String): AdminReply {
    val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull() ?: return AdminReply(null, null)
    return AdminReply((o["ok"] as? JsonPrimitive)?.booleanOrNull, (o["error"] as? JsonPrimitive)?.contentOrNull)
}

/** The server's announcement answers read here, not in the screen (Gemini 279 #87). */
internal object AnnouncementReplies {
    fun reply(body: String): AdminReply = adminReply(body)

    fun sent(body: String): List<SentAnnouncement> = runCatching { Json.parseToJsonElement(body) as JsonArray }.getOrNull().orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        fun n(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: s(k)?.toLongOrNull() ?: 0L
        val item = Announcements.parseOne(o) ?: return@mapNotNull null
        SentAnnouncement(item, s("audience") ?: "all", (o["live"] as? JsonPrimitive)?.booleanOrNull == true,
            s("ends_at")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }, n("shown"), n("clicked"),
            s("driver_name"), (o["scheduled"] as? JsonPrimitive)?.booleanOrNull == true,
            s("starts_at")?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() })
    }
}
