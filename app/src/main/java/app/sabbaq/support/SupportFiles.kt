package app.sabbaq.support

import android.content.Context
import app.sabbaq.network.SupabaseClient
import java.io.File
import kotlinx.coroutines.Dispatchers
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
    private var dir: File? = null
    private val mutex = Mutex()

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
        return mutex.withLock {
            cached(path)?.let { return@withLock it }
            val file = target(path) ?: return@withLock null
            val bytes = SupabaseClient.downloadSupportFile(path).getOrNull() ?: return@withLock null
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

    fun clear() {
        runCatching { dir?.listFiles()?.forEach { it.delete() } }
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
