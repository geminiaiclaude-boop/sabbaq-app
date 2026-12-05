package app.sabbaq.service.maps

import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File

/** File and download helpers for the city files (audit A2-10). */
internal object FileWrites {
    /**
     * The body as text, or null when it is larger than [maxBytes]: the length the server gives is checked first and the
     * stream is never read past the bound, so an oversized file is never held whole in memory.
     */
    fun boundedText(r: Response, maxBytes: Long): String? {
        if (!r.isSuccessful) return null
        val body = r.body ?: return null
        if (body.contentLength() > maxBytes) return null
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Writes [text] beside [file] and moves it in place: a killed process leaves the old file or the new, never half. */
    fun writeAtomic(file: File, text: String): Boolean {
        // Its own temporary file (audit 28 M-07: two writers of the same file shared one «.tmp» and could move in each
        // other's half), the folder made if missing, the bytes on disk before the move, and no temporary left behind.
        val dir = file.absoluteFile.parentFile ?: return false
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        val tmp = File.createTempFile(file.name + ".", ".tmp", dir)
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (tmp.renameTo(file)) return true
            // Some file systems refuse a rename over an existing file.
            file.delete()
            return tmp.renameTo(file)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
