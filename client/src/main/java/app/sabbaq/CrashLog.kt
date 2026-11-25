package app.sabbaq

import android.content.Context
import java.io.File
import java.time.Instant

/**
 * On-device crash record for support diagnosis, with no third-party SDK and nothing sent
 * anywhere unless the driver chooses to share it. Only exception types and stack frames
 * are kept: messages are dropped because they can carry user input or server responses.
 */
object CrashLog {
    private const val FILE_NAME = "last_crash.txt"
    private const val MAX_FRAMES = 40

    private val installed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun install(context: Context) {
        // Once: a second install would chain the handler to itself and write every crash twice (audit A3-14).
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // One writer at a time (audit F-07): two threads crashing together shared the one temporary file.
            synchronized(this) { runCatching {
                // Written beside and moved in place: a second crash or a kill mid-write leaves the last whole record.
                val target = file(appContext)
                val tmp = File(target.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(format(error, Instant.now(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, thread.name))
                if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
            } }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: Context): String? = runCatching { file(context).takeIf { it.isFile }?.readText() }.getOrNull()

    fun clear(context: Context): Boolean = runCatching { file(context).delete() || !file(context).exists() }.getOrDefault(false)

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /** The first frame outside the platform: release classes are renamed and moved out of app.sabbaq. */
    internal fun firstOwnFrame(lines: List<String>): String? {
        val platform = ErrorWhere.PLATFORM
        return lines.map { it.trim() }.firstOrNull { line ->
            line.startsWith("at ") && platform.none { line.startsWith("at $it") }
        }?.removePrefix("at ")
    }

    /** Pure and message-free so it can be unit tested and safely shared. */
    internal fun format(error: Throwable, at: Instant, versionName: String, versionCode: Int, thread: String? = null): String = buildString {
        appendLine("Sabbaq $versionName ($versionCode)")
        appendLine("time: $at")
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 5) {
            appendLine((if (depth == 0) "" else "caused by: ") + current.javaClass.name)
            current.stackTrace.take(MAX_FRAMES).forEach { appendLine("  at $it") }
            current = current.cause?.takeIf { it !== current }
            depth++
        }
        // Last, so the exception stays the third line the crash telemetry reads; the thread's name only, never user data.
        thread?.let { appendLine("thread: " + it.filter { c -> c.isLetterOrDigit() || c in "-_ " }.take(40)) }
    }
}
