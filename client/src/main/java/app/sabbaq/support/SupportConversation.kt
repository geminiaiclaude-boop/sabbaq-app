package app.sabbaq.support

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

enum class SupportSender { DRIVER, ADMIN }

/** SENDING and FAILED exist only on this device, until the server confirms the message. */
enum class SupportDelivery { SENT, SENDING, FAILED, RATE_LIMITED }

data class SupportMessage(
    val clientId: String,
    val sender: SupportSender,
    val body: String,
    val createdAtEpochMs: Long,
    val delivery: SupportDelivery = SupportDelivery.SENT,
    /** The server's message id, which reactions name; null until the server confirms it. */
    val id: String? = null,
    /** Paths in the private «support» bucket (0033). */
    val imagePath: String? = null,
    val audioPath: String? = null,
    val audioMs: Int? = null,
    val driverReaction: String? = null,
    val adminReaction: String? = null,
    /** The server's automatic acknowledgement of a new conversation. */
    val auto: Boolean = false,
    /** A not yet confirmed message's attachment, still on this device. */
    val localImage: String? = null,
    val localAudio: String? = null,
) {
    val hasImage: Boolean get() = imagePath != null || localImage != null
    val hasAudio: Boolean get() = audioPath != null || localAudio != null
}

/** A driver message not yet confirmed by the server; persisted so it survives a restart. */
@Serializable
data class PendingSupportMessage(
    val clientId: String,
    val body: String,
    val createdAtEpochMs: Long,
    val failed: Boolean = false,
    val rateLimited: Boolean = false,
    /** When a [rateLimited] message is sent again by itself (epoch ms; 0 = at the next flush, as saved by older builds). */
    val retryAfterAt: Long = 0L,
    /** The server refused it for good; a network failure only sets [failed] and is retried. */
    val rejected: Boolean = false,
    /** The photo or voice note waiting on this device (app cache), until it is uploaded. */
    val imageFile: String? = null,
    val audioFile: String? = null,
    val audioMs: Int? = null,
    /** The bucket path once uploaded, so a retry after a lost send does not upload it again. */
    val imagePath: String? = null,
    val audioPath: String? = null,
)

@Serializable
data class SupportOutbox(
    /** [app.sabbaq.network.SupabaseClient.accountKey] of the account that wrote these. */
    val owner: String? = null,
    val pending: List<PendingSupportMessage> = emptyList(),
)

data class SupportThread(
    val closed: Boolean = false,
    val messages: List<SupportMessage> = emptyList(),
    /** When each side last opened the conversation; the other side shows it as «read». */
    val driverReadAtEpochMs: Long? = null,
    val adminReadAtEpochMs: Long? = null,
)

object SupportConversation {
    /** The newest messages support_my_thread sends (SupabaseClient.fetchSupportThread). */
    const val PAGE = 100

    /** The server's limit is 20 messages in a sliding hour (0033): a refused message is tried again an hour later. */
    const val RATE_LIMIT_WAIT_MS = 60L * 60 * 1000

    /**
     * The message the flush sends next, oldest first: a refused-for-good one is skipped, but a rate-limited one holds
     * the line until its time comes (the ones after it were skipped past it before, out of order), and is then sent
     * again by itself instead of waiting for the driver's tap.
     */
    fun nextToSend(pending: List<PendingSupportMessage>, nowMs: Long): PendingSupportMessage? {
        val next = pending.firstOrNull { !it.rejected } ?: return null
        // The wait is at most the server's hour: a clock set back does not hold the message for longer (audit A4-19).
        return if (next.rateLimited && nowMs < next.retryAfterAt && next.retryAfterAt - nowMs <= RATE_LIMIT_WAIT_MS) null else next
    }

    const val MAX_LENGTH = 1000
    const val MAX_PENDING = 20
    /** The server's bounds for a voice note (`support_messages_media_check`). */
    const val MIN_AUDIO_MS = 500
    const val MAX_AUDIO_MS = 120_000
    /** The only reactions the server accepts, in the order the picker shows them. */
    val REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
    /** A file a message may carry: `<driver id>/<uuid>.jpg` (photo) or `.m4a` (voice note). */
    val FILE_PATH = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|m4a)$")
    private val LINK = Regex("""(?i)\bhttps?://[^\s<>"«»]+""")

    /** With an attachment the words are optional; null when the message cannot be sent. */
    fun bodyFor(raw: String, hasAttachment: Boolean): String? {
        val text = raw.trim()
        return when {
            text.length > MAX_LENGTH -> null
            text.isEmpty() && !hasAttachment -> null
            else -> text
        }
    }

    fun audioLengthOk(ms: Int?): Boolean = ms != null && ms in MIN_AUDIO_MS..MAX_AUDIO_MS

    /** Web links in a message, to show them as tappable; trailing punctuation is not part of a link. */
    fun links(text: String): List<IntRange> = LINK.findAll(text).map { match ->
        var end = match.range.last
        while (end > match.range.first && text[end] in ".,;:!?)]}،؛؟") end--
        match.range.first..end
    }.toList()

    /**
     * The support team's own message (audit 31-14) also links a page of Sabbaq (`sabbaq://open/setup`, `filters`,
     * `live-test`, `account`, `history`, `zones`) and a phone number (`tel:`). Only the administration's messages:
     * a driver's own words never open a page or dial.
     */
    fun links(text: String, trusted: Boolean): List<IntRange> {
        val web = links(text)
        if (!trusted) return web
        val extra = (IN_APP.findAll(text) + TEL.findAll(text)).map { it.range }.filter { r -> web.none { it.first <= r.last && r.first <= it.last } }
        return (web + extra).sortedBy { it.first }
    }

    /** The page a `sabbaq://open/<page>` link names, or null. */
    fun inAppPage(uri: String): String? = IN_APP.matchEntire(uri.trim())?.groupValues?.get(1)?.lowercase()

    private val IN_APP = Regex("""(?i)\bsabbaq://open/(setup|filters|live-test|account|history|zones)\b""")
    private val TEL = Regex("""\btel:\+?[0-9]{6,15}\b""")

    /**
     * Rows of `support_my_thread` (and `admin_support_thread`); malformed rows are skipped instead
     * of failing the screen. A row needs words or a valid file.
     */
    fun parseThread(json: Json, body: String): SupportThread? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val rows = root["messages"] as? JsonArray ?: JsonArray(emptyList())
        val messages = rows.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            runCatching {
                val clientId = row.text("client_id") ?: return@runCatching null
                val image = row.text("image_path")?.takeIf { FILE_PATH.matches(it) && it.endsWith(".jpg") }
                val audioMs = (row["audio_ms"] as? JsonPrimitive)?.intOrNull?.takeIf(::audioLengthOk)
                val audio = row.text("audio_path")?.takeIf { FILE_PATH.matches(it) && it.endsWith(".m4a") && audioMs != null }
                val text = row.text("body")?.takeIf { it.isNotBlank() }.orEmpty()
                if (text.isEmpty() && image == null && audio == null) return@runCatching null
                val sender = when (row.text("sender")) {
                    "driver" -> SupportSender.DRIVER
                    "admin" -> SupportSender.ADMIN
                    else -> return@runCatching null
                }
                val created = row.text("created_at")?.let(::parseInstant) ?: return@runCatching null
                SupportMessage(
                    clientId, sender, text, created.toEpochMilli(),
                    id = row.text("id"),
                    imagePath = image,
                    audioPath = audio,
                    audioMs = if (audio != null) audioMs else null,
                    driverReaction = row.text("driver_reaction")?.takeIf { it in REACTIONS },
                    adminReaction = row.text("admin_reaction")?.takeIf { it in REACTIONS },
                    auto = row.text("auto") == "true",
                )
            }.getOrNull()
        }
        return SupportThread(
            closed = root.text("status") == "closed",
            messages = messages,
            driverReadAtEpochMs = root.text("driver_read_at")?.let(::parseInstant)?.toEpochMilli(),
            adminReadAtEpochMs = root.text("admin_read_at")?.let(::parseInstant)?.toEpochMilli(),
        )
    }

    /** Server messages plus local ones the server has not confirmed yet, oldest first. */
    fun timeline(thread: SupportThread, pending: List<PendingSupportMessage>): List<SupportMessage> {
        val confirmed = thread.messages.mapTo(HashSet()) { it.clientId }
        val local = pending.filter { it.clientId !in confirmed }.map {
            SupportMessage(it.clientId, SupportSender.DRIVER, it.body, it.createdAtEpochMs, when {
                it.rateLimited -> SupportDelivery.RATE_LIMITED
                it.failed -> SupportDelivery.FAILED
                else -> SupportDelivery.SENDING
            }, audioMs = it.audioMs, localImage = it.imageFile, localAudio = it.audioFile)
        }
        return (thread.messages + local).sortedBy { it.createdAtEpochMs }
    }

    /** Pending messages the server has now confirmed are dropped from the outbox. */
    fun reconcile(outbox: SupportOutbox, thread: SupportThread): SupportOutbox {
        val confirmed = thread.messages.mapTo(HashSet()) { it.clientId }
        return outbox.copy(pending = outbox.pending.filter { it.clientId !in confirmed })
    }

    /**
     * True when the other side opened the conversation after [message] was sent. The thread is the server's one row for
     * both sides (both read marks), read by one parser in both apps; the driver's screen asks only about its own
     * messages (audit 23 C-04: kept two-sided on purpose, a second parser would drift).
     */
    fun readByOther(message: SupportMessage, thread: SupportThread): Boolean {
        if (message.delivery != SupportDelivery.SENT) return false
        val readAt = if (message.sender == SupportSender.DRIVER) thread.adminReadAtEpochMs else thread.driverReadAtEpochMs
        return readAt != null && readAt >= message.createdAtEpochMs
    }

    /**
     * Where the conversation opens: the first of the [unread] newest replies from the other side,
     * or null (then the newest message) when nothing is unread.
     */
    fun firstUnreadIndex(messages: List<SupportMessage>, unread: Int, reader: SupportSender = SupportSender.DRIVER): Int? {
        if (unread <= 0) return null
        var left = unread
        for (i in messages.indices.reversed()) {
            if (messages[i].sender != reader && !messages[i].auto) {
                left--
                if (left == 0) return i
            }
        }
        return messages.indexOfFirst { it.sender != reader }.takeIf { it >= 0 }
    }

    /** One message's reaction change: the same emoji again takes it back. */
    fun toggled(current: String?, chosen: String): String? = if (current == chosen) null else chosen

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun parseInstant(raw: String): Instant? = runCatching { Instant.parse(raw) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(raw).toInstant() }.getOrNull()
}
