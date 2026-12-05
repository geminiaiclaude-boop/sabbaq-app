package app.sabbaq.admin

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * One way every file export goes (audit 20 U-03): the rows are read page by page, written to a file in the app's own
 * cache (never kept whole in the saved screen state), and then saved where the administrator chooses or shared to
 * WhatsApp, Telegram or e-mail. A file older than an hour is removed when the app starts: drivers' phone numbers and
 * unused codes do not stay on the phone.
 */
object AdminExports {
    const val DIR = "exports"
    const val MAX_AGE_MS = 60 * 60 * 1000L
    private val NAME = Regex("^[A-Za-z0-9_.-]{1,80}$")

    fun dir(context: Context): File = File(context.cacheDir, DIR).apply { mkdirs() }

    /** The phone could not write the cache file (full storage, a refused name): not the server's failure. */
    class WriteFailed(cause: Throwable) : RuntimeException(cause)

    /** Writes to the file and turns its write errors into [WriteFailed]. */
    private class FileOut(private val out: java.io.Writer) : Appendable {
        override fun append(csq: CharSequence?): Appendable = apply { guard { out.append(csq) } }
        override fun append(csq: CharSequence?, start: Int, end: Int): Appendable = apply { guard { out.append(csq, start, end) } }
        override fun append(c: Char): Appendable = apply { guard { out.append(c) } }
        private inline fun guard(write: () -> Unit) { try { write() } catch (e: java.io.IOException) { throw WriteFailed(e) } }
    }

    /**
     * Writes the file named [name] in [dir] (the export folder, [dir] of the context) as [fill] reads its pages (Gemini 279 #194, #197, #206: every row and then the whole text
     * were held in memory, 20 000 rows at most). [fill] answers how many rows it wrote; the file is kept under its name only
     * for one row or more, and a failure, an empty answer or a cancelled read leaves nothing behind. Answers the file (null
     * when none is kept) and the count, or the failure ([WriteFailed] when the phone could not write).
     */
    suspend fun stream(dir: File, name: String, fill: suspend (Appendable) -> Result<Int>): Result<Pair<File?, Int>> {
        if (!NAME.matches(name)) return Result.failure(WriteFailed(IllegalArgumentException("name")))
        val file = File(dir, name)
        val part = File(file.path + ".part")
        val out = runCatching { part.bufferedWriter(Charsets.UTF_8) }.getOrElse { return Result.failure(WriteFailed(it)) }
        var kept = false
        try {
            val count = fill(FileOut(out)).getOrElse { return Result.failure(it) }
            runCatching { out.close() }.onFailure { return Result.failure(WriteFailed(it)) }
            if (count <= 0) return Result.success(null to count)
            file.delete()
            if (!part.renameTo(file)) return Result.failure(WriteFailed(java.io.IOException("rename")))
            kept = true
            return Result.success(file to count)
        } finally {
            runCatching { out.close() }
            if (!kept) part.delete()
        }
    }

    /** A file this folder holds, by its path as kept on screen; anything else is refused. */
    fun file(context: Context, path: String?): File? {
        val f = path?.let(::File) ?: return null
        val base = dir(context).canonicalFile
        return f.canonicalFile.takeIf { it.parentFile == base && it.isFile }
    }

    /** Copies the file into what the system picker returned. */
    fun saveTo(context: Context, file: File, uri: Uri): Boolean = runCatching {
        context.contentResolver.openOutputStream(uri, "wt")?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
    }.getOrDefault(false)

    /** The share sheet for the file, readable by the chosen app only for this share. */
    fun shareIntent(context: Context, file: File, mime: String): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".exports", file)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, null)
    }

    /** Removes the exports older than [maxAgeMs]; answers how many went. */
    fun cleanup(context: Context, now: Long = System.currentTimeMillis(), maxAgeMs: Long = MAX_AGE_MS): Int =
        dir(context).listFiles().orEmpty().count { it.isFile && now - it.lastModified() > maxAgeMs && it.delete() }
}
