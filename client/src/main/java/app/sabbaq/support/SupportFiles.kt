package app.sabbaq.support

import android.content.Context
import app.sabbaq.network.SupabaseClient
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Photos and voice notes of support conversations, kept in the app cache by their bucket file
 * name so each is downloaded once. A file the driver sent moves here instead of being downloaded
 * back. Cleared on sign-out; trimmed oldest first past [MAX_CACHE_BYTES].
 */
object SupportFiles {
    private const val MAX_CACHE_BYTES = 40L * 1024 * 1024
    @Volatile private var dir: File? = null
    private val mutex = Mutex()
    /** Moves at every [clear]: a download that began before a sign-out is never written into the next account's cache. */
    private val generation = java.util.concurrent.atomic.AtomicLong()

    fun init(context: Context) {
        if (dir == null) dir = File(context.applicationContext.cacheDir, "support_media")
    }

    private fun target(path: String): File? {
        if (!SupportConversation.FILE_PATH.matches(path)) return null
        val folder = dir ?: return null
        if (!folder.isDirectory && !folder.mkdirs()) return null
        return File(folder, path.substringAfter('/'))
    }

    fun cached(path: String): File? = target(path)?.takeIf { it.isFile && it.length() > 0 }

    /** The file for [path], downloaded if it is not here yet; null when it cannot be had now. */
    suspend fun fetch(path: String): File? {
        cached(path)?.let { return it }
        // Downloaded outside the lock, so several photos load at once; only the write is one at a time (audit 03 M-04).
        val began = generation.get()
        val bytes = SupabaseClient.downloadSupportFile(path).getOrNull() ?: return null
        return mutex.withLock {
            cached(path)?.let { return@withLock it }
            if (generation.get() != began) return@withLock null
            val file = target(path) ?: return@withLock null
            withContext(Dispatchers.IO) {
                runCatching {
                    val part = File(file.parentFile, file.name + ".part")
                    part.writeBytes(bytes)
                    if (!part.renameTo(file)) { part.delete(); return@runCatching null }
                    trim()
                    file
                }.getOrNull()
            }
        }
    }

    /** Moves a file this device just sent into the cache under its bucket [path]. */
    fun adopt(local: File, path: String) {
        val file = target(path) ?: run { local.delete(); return }
        if (!local.renameTo(file)) runCatching { local.copyTo(file, overwrite = true); local.delete() }
    }

    private val sweeper = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Forgets one file the administration deleted, so it is neither shown nor played from this phone again (audit 19 M-04). */
    fun evict(path: String) {
        val file = target(path) ?: return
        sweeper.launch { mutex.withLock { runCatching { file.delete() } } }
    }

    /**
     * Forgets every cached file. The generation moves at once, so a download still on the wire is never written; the
     * files go under the write lock, off the main thread (audit 05 M-05: a write that had passed the generation check
     * could rename its file in just after the deletion, and the deletion ran on the main thread).
     */
    fun clear() {
        generation.incrementAndGet()
        sweeper.launch { mutex.withLock { runCatching { dir?.listFiles()?.forEach { it.delete() } } } }
    }

    private fun trim() {
        val files = dir?.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= MAX_CACHE_BYTES) break
            total -= file.length()
            file.delete()
        }
    }
}
