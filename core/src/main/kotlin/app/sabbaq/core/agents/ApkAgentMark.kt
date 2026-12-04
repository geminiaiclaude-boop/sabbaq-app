package app.sabbaq.core.agents

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The marketing agent an APK was downloaded for (0210; supabase/functions/agent-apk/apk_block.ts writes it): a pair with
 * Sabbaq's ID in the APK Signing Block, «agent=<slug>». The signing block sits just before the ZIP central directory, and
 * the verifier ignores pairs it does not know, so the mark leaves the signature valid. Read once, from the app's own file,
 * at its first launch; never throws, never reads more than the block (64 KiB of tail, then the block itself).
 */
object ApkAgentMark {
    const val PAIR_ID = 0x53425131 // "SBQ1", as apk_block.ts
    private const val EOCD_SIG = 0x06054b50
    private val MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
    private val SLUG = Regex("^[2-9a-hjkmnp-z]{8}$")
    private const val MAX_BLOCK = 4 * 1024 * 1024

    /** The slug in the APK at [path], or null (no mark, not an APK, unreadable). */
    fun read(path: String): String? = runCatching {
        RandomAccessFile(path, "r").use { f ->
            val length = f.length()
            if (length < 22) return@use null
            val tailLen = minOf(length, 65_557L).toInt()
            val tail = ByteArray(tailLen)
            f.seek(length - tailLen)
            f.readFully(tail)
            val eocd = findEocd(tail) ?: return@use null
            val cd = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).getInt(eocd + 16).toLong() and 0xffffffffL
            if (cd < 32 || cd > length) return@use null
            val footer = ByteArray(24)
            f.seek(cd - 24)
            f.readFully(footer)
            if (!footer.copyOfRange(8, 24).contentEquals(MAGIC)) return@use null
            val size = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
            if (size < 24 || size > MAX_BLOCK || size + 8 > cd) return@use null
            val block = ByteArray((size + 8).toInt())
            f.seek(cd - size - 8)
            f.readFully(block)
            fromBlock(block)
        }
    }.getOrNull()

    /** The slug in a whole signing block (both size fields and the magic included). */
    fun fromBlock(block: ByteArray): String? {
        val b = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val end = block.size - 24
        var at = 8
        while (at + 12 <= end) {
            val len = b.getLong(at)
            if (len < 4 || at + 8 + len > end) return null
            val id = b.getInt(at + 8)
            if (id == PAIR_ID) {
                val text = String(block, at + 12, (len - 4).toInt(), Charsets.UTF_8)
                return text.removePrefix("agent=").takeIf { text.startsWith("agent=") && SLUG.matches(it) }
            }
            at += (8 + len).toInt()
        }
        return null
    }

    private fun findEocd(tail: ByteArray): Int? {
        val b = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        var i = tail.size - 22
        while (i >= 0) {
            if (b.getInt(i) == EOCD_SIG && (b.getShort(i + 20).toInt() and 0xffff) == tail.size - 22 - i) return i
            i--
        }
        return null
    }

    /** «agent=<slug>» from Google Play's install referrer («agent%3D…» decoded, among other pairs). */
    fun fromReferrer(referrer: String?): String? = referrer.orEmpty().split('&')
        .map { java.net.URLDecoder.decode(it, "UTF-8") }
        .firstNotNullOfOrNull { p -> p.removePrefix("agent=").takeIf { p.startsWith("agent=") && SLUG.matches(it) } }
}
