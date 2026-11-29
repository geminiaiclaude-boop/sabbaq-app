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

    /** Writes [text] as UTF-8 to a fresh file named [name] in the export folder; null when the name or the write fails. */
    fun write(context: Context, name: String, text: String): File? {
        if (!NAME.matches(name)) return null
        val file = File(dir(context), name)
        return runCatching { file.writeText(text, Charsets.UTF_8); file }.getOrNull()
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
