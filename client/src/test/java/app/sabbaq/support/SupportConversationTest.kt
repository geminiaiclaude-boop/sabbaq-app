package app.sabbaq.support

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportConversationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `message text is trimmed and bounded`() {
        assertEquals("مرحبا", SupportConversation.bodyFor("  مرحبا \n", hasAttachment = false))
        assertNull(SupportConversation.bodyFor("   ", hasAttachment = false))
        assertNull(SupportConversation.bodyFor("a".repeat(SupportConversation.MAX_LENGTH + 1), hasAttachment = false))
        assertEquals(SupportConversation.MAX_LENGTH, SupportConversation.bodyFor("a".repeat(SupportConversation.MAX_LENGTH), false)!!.length)
    }

    @Test
    fun `thread parses tolerantly`() {
        val body = """{"status":"closed","driver_unread":0,"messages":[
            {"id":"1","client_id":"c1","sender":"driver","body":"لا يقبل","created_at":"2026-10-27T08:00:00+00:00"},
            {"id":"2","client_id":"c2","sender":"admin","body":"فعّل الإذن","created_at":"2026-10-27T08:05:00.5+00:00"},
            {"id":"3","client_id":"c3","sender":"bot","body":"x","created_at":"2026-10-27T08:06:00Z"},
            {"id":"4","client_id":"c4","sender":"admin","body":"","created_at":"2026-10-27T08:07:00Z"}
        ]}"""
        val thread = SupportConversation.parseThread(json, body)!!
        assertTrue(thread.closed)
        assertEquals(listOf("c1", "c2"), thread.messages.map { it.clientId })
        assertEquals(SupportSender.ADMIN, thread.messages[1].sender)
        assertNull(SupportConversation.parseThread(json, "not json"))
    }

    @Test
    fun `pending messages appear until the server confirms them`() {
        val thread = SupportThread(messages = listOf(SupportMessage("c1", SupportSender.DRIVER, "أولى", 1_000)))
        val pending = listOf(
            PendingSupportMessage("c1", "أولى", 1_000),
            PendingSupportMessage("c2", "ثانية", 2_000),
            PendingSupportMessage("c3", "ثالثة", 3_000, failed = true),
            PendingSupportMessage("c4", "رابعة", 4_000, rateLimited = true),
        )
        val timeline = SupportConversation.timeline(thread, pending)
        assertEquals(listOf("c1", "c2", "c3", "c4"), timeline.map { it.clientId })
        assertEquals(
            listOf(SupportDelivery.SENT, SupportDelivery.SENDING, SupportDelivery.FAILED, SupportDelivery.RATE_LIMITED),
            timeline.map { it.delivery },
        )
        val reconciled = SupportConversation.reconcile(SupportOutbox(owner = "k", pending = pending), thread)
        assertEquals(listOf("c2", "c3", "c4"), reconciled.pending.map { it.clientId })
        assertEquals("k", reconciled.owner)
    }

    private val driver = "fa800000-0000-4000-8000-000000000002"
    private val photo = "$driver/11111111-1111-4111-8111-111111111111.jpg"
    private val voice = "$driver/22222222-2222-4222-8222-222222222222.m4a"

    @Test
    fun `a photo or a voice note alone is a message, words become optional`() {
        val body = """{"status":"open","driver_read_at":"2026-11-03T10:00:00Z","admin_read_at":"2026-11-03T10:05:00Z","messages":[
            {"id":"a1a1a1a1-0000-4000-8000-000000000001","client_id":"c1","sender":"driver","body":"","image_path":"$photo","created_at":"2026-11-03T09:00:00Z","driver_reaction":"👍","admin_reaction":"🙏"},
            {"id":"a1a1a1a1-0000-4000-8000-000000000002","client_id":"c2","sender":"admin","body":"","audio_path":"$voice","audio_ms":4200,"created_at":"2026-11-03T09:01:00Z","auto":false},
            {"id":"a1a1a1a1-0000-4000-8000-000000000003","client_id":"c3","sender":"admin","body":"","audio_path":"$voice","audio_ms":200,"created_at":"2026-11-03T09:02:00Z"},
            {"id":"a1a1a1a1-0000-4000-8000-000000000004","client_id":"c4","sender":"driver","body":"","image_path":"../x/y.jpg","created_at":"2026-11-03T09:03:00Z"},
            {"id":"a1a1a1a1-0000-4000-8000-000000000005","client_id":"c5","sender":"admin","body":"استلمنا","created_at":"2026-11-03T09:04:00Z","auto":true,"driver_reaction":"🤬"}
        ]}"""
        val thread = SupportConversation.parseThread(json, body)!!
        // A voice note under half a second and a path outside the folder shape are dropped, not shown broken.
        assertEquals(listOf("c1", "c2", "c5"), thread.messages.map { it.clientId })
        val (first, second, auto) = thread.messages
        assertEquals(photo, first.imagePath)
        assertEquals("👍" to "🙏", first.driverReaction to first.adminReaction)
        assertEquals(voice to 4200, second.audioPath to second.audioMs)
        assertTrue(auto.auto)
        assertNull("only the six reactions the server accepts", auto.driverReaction)
        assertEquals(java.time.Instant.parse("2026-11-03T10:05:00Z").toEpochMilli(), thread.adminReadAtEpochMs)
    }

    @Test
    fun `body rules follow the attachment`() {
        assertNull(SupportConversation.bodyFor("  ", hasAttachment = false))
        assertEquals("", SupportConversation.bodyFor("  ", hasAttachment = true))
        assertEquals("نص", SupportConversation.bodyFor(" نص ", hasAttachment = true))
        assertNull(SupportConversation.bodyFor("a".repeat(SupportConversation.MAX_LENGTH + 1), hasAttachment = true))
        assertFalse(SupportConversation.audioLengthOk(null))
        assertFalse(SupportConversation.audioLengthOk(499))
        assertTrue(SupportConversation.audioLengthOk(500))
        assertTrue(SupportConversation.audioLengthOk(120_000))
        assertFalse(SupportConversation.audioLengthOk(120_001))
    }

    @Test
    fun `read ticks come from the administration's read time`() {
        val thread = SupportThread(adminReadAtEpochMs = 2_000)
        assertTrue(SupportConversation.readByAdmin(SupportMessage("a", SupportSender.DRIVER, "x", 1_000), thread))
        assertFalse(SupportConversation.readByAdmin(SupportMessage("b", SupportSender.DRIVER, "x", 3_000), thread))
        assertFalse("the driver's app never answers for the driver's own reading",
            SupportConversation.readByAdmin(SupportMessage("c", SupportSender.ADMIN, "x", 1_000), thread))
        assertFalse("a message still sending is never read",
            SupportConversation.readByAdmin(SupportMessage("d", SupportSender.DRIVER, "x", 1_000, SupportDelivery.SENDING), thread))
        assertFalse(SupportConversation.readByAdmin(SupportMessage("e", SupportSender.DRIVER, "x", 1_000), SupportThread()))
    }

    @Test
    fun `the conversation opens at the first unread reply`() {
        val messages = listOf(
            SupportMessage("1", SupportSender.DRIVER, "x", 1),
            SupportMessage("2", SupportSender.ADMIN, "auto", 2, auto = true),
            SupportMessage("3", SupportSender.ADMIN, "r1", 3),
            SupportMessage("4", SupportSender.DRIVER, "y", 4),
            SupportMessage("5", SupportSender.ADMIN, "r2", 5),
        )
        assertNull(SupportConversation.firstUnreadIndex(messages, 0))
        assertEquals(4, SupportConversation.firstUnreadIndex(messages, 1))
        assertEquals(2, SupportConversation.firstUnreadIndex(messages, 2))
        assertEquals("more unread than shown: the first reply", 1, SupportConversation.firstUnreadIndex(messages, 9))
    }

    @Test
    fun `links are found without trailing punctuation`() {
        val text = "حدّث من https://yahooyahoo99.github.io/download/. أو http://x.test/a?b=1، شكرًا"
        val found = SupportConversation.links(text).map { text.substring(it) }
        assertEquals(listOf("https://yahooyahoo99.github.io/download/", "http://x.test/a?b=1"), found)
        assertTrue(SupportConversation.links("لا روابط هنا javascript:alert(1)").isEmpty())
    }

    @Test
    fun `the same reaction again takes it back`() {
        assertEquals("👍", SupportConversation.toggled(null, "👍"))
        assertNull(SupportConversation.toggled("👍", "👍"))
        assertEquals("❤️", SupportConversation.toggled("👍", "❤️"))
    }

    @Test
    fun `pending attachments show until confirmed and old outboxes still read`() {
        val pending = PendingSupportMessage("p1", "", 1_000, imageFile = "/data/x.jpg")
        val shown = SupportConversation.timeline(SupportThread(), listOf(pending)).single()
        assertEquals("/data/x.jpg", shown.localImage)
        assertTrue(shown.hasImage)
        val old = json.decodeFromString(SupportOutbox.serializer(), """{"owner":"k","pending":[{"clientId":"c","body":"قديم","createdAtEpochMs":1}]}""")
        assertNull(old.pending.single().imageFile)
    }

    @Test
    fun `phone and server agree on reactions, file paths and voice length`() {
        val sql = File("../supabase/migrations/0033_support_media.sql").readText()
        val listed = Regex("""driver_reaction in \(([^)]*)\)""").find(sql)!!.groupValues[1]
            .split(",").map { it.trim().trim('\'') }
        assertEquals(SupportConversation.REACTIONS, listed)
        assertTrue(sql.contains("audio_ms between ${SupportConversation.MIN_AUDIO_MS} and ${SupportConversation.MAX_AUDIO_MS}"))
        assertTrue(SupportConversation.FILE_PATH.matches(photo) && SupportConversation.FILE_PATH.matches(voice))
        assertFalse(SupportConversation.FILE_PATH.matches("$driver/x.png"))
        assertFalse(SupportConversation.FILE_PATH.matches("../$driver/11111111-1111-4111-8111-111111111111.jpg"))
        assertTrue(sql.contains("file_size_limit") && sql.contains("2097152"))
        assertEquals(2097152, app.sabbaq.network.SupabaseClient.MAX_SUPPORT_BYTES)
    }
}
