package app.sabbaq.core.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 0210: the agent's slug read from the app's own APK and from Google Play's referrer; anything else is no agent. */
class ApkAgentMarkTest {
    private fun block(pairs: List<Pair<Int, ByteArray>>): ByteArray {
        val size = pairs.sumOf { 12 + it.second.size } + 24
        val b = ByteBuffer.allocate(size + 8).order(ByteOrder.LITTLE_ENDIAN)
        b.putLong(size.toLong())
        pairs.forEach { (id, v) -> b.putLong(v.size + 4L); b.putInt(id); b.put(v) }
        b.putLong(size.toLong()); b.put("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
        return b.array()
    }

    private fun apk(sig: ByteArray, comment: Int = 0): ByteArray {
        val body = ByteArray(3000) { (it * 7).toByte() }
        val cd = ByteArray(150) { 3 }
        val eocd = ByteBuffer.allocate(22 + comment).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50); eocd.position(16); eocd.putInt(body.size + sig.size); eocd.putShort(comment.toShort())
        return body + sig + cd + eocd.array()
    }

    private fun mark(slug: String) = ApkAgentMark.PAIR_ID to "agent=$slug".toByteArray()

    @Test fun the_slug_is_read_from_the_file() {
        val f = File.createTempFile("agent", ".apk")
        try {
            f.writeBytes(apk(block(listOf(0x7109871a to ByteArray(200) { 9 }, mark("abc23456")))))
            assertEquals("abc23456", ApkAgentMark.read(f.path))
            f.writeBytes(apk(block(listOf(0x7109871a to ByteArray(200) { 9 }, mark("abc23456"))), comment = 40))
            assertEquals("a ZIP comment after the EOCD", "abc23456", ApkAgentMark.read(f.path))
            f.writeBytes(apk(block(listOf(0x7109871a to ByteArray(200) { 9 }))))
            assertNull("no mark", ApkAgentMark.read(f.path))
            f.writeBytes(ByteArray(5000) { 1 })
            assertNull("not an APK", ApkAgentMark.read(f.path))
        } finally { f.delete() }
        assertNull("no file", ApkAgentMark.read("/no/such/file.apk"))
    }

    @Test fun only_a_well_formed_slug_counts() {
        assertEquals("abc23456", ApkAgentMark.fromBlock(block(listOf(mark("abc23456")))))
        listOf("ABC23456", "abc2345", "abc1o456", "abc23456x", "").forEach {
            assertNull(it, ApkAgentMark.fromBlock(block(listOf(mark(it)))))
        }
        assertNull("a broken pair length", ApkAgentMark.fromBlock(block(listOf(mark("abc23456"))).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putLong(8, 1_000_000L)
        }))
    }

    @Test fun the_play_referrer_names_the_agent() {
        assertEquals("abc23456", ApkAgentMark.fromReferrer("agent=abc23456"))
        assertEquals("abc23456", ApkAgentMark.fromReferrer("utm_source=x&agent%3Dabc23456"))
        assertEquals("abc23456", ApkAgentMark.fromReferrer("utm_source=google-play&agent=abc23456&utm_medium=organic"))
        assertNull(ApkAgentMark.fromReferrer("utm_source=google-play&utm_medium=organic"))
        assertNull(ApkAgentMark.fromReferrer("agent=../x"))
        assertNull(ApkAgentMark.fromReferrer(null))
    }
}
