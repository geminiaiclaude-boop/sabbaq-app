package app.sabbaq

/**
 * Where an error was thrown, as telemetry may carry it (detail ^[a-z0-9_.:=,-]{1,96}$): the first frame of Sabbaq's own
 * code, file, line and method, e.g. "at=enginehost.kt:612,m=scheduletap,e=illegalargumentexception". The release keeps
 * file names and line numbers for the engine (proguard-rules.pro), so the line is found without a mapping file.
 */
object ErrorWhere {
    private val OWN = listOf("app.sabbaq.")
    /** The platform's and libraries' packages (CrashLog.firstOwnFrame's list). */
    internal val PLATFORM = listOf("java.", "javax.", "android.", "androidx.", "dalvik.", "com.android.", "kotlin.", "kotlinx.", "libcore.", "sun.",
        "okhttp3.", "okio.", "com.google.")

    fun of(error: Throwable): String {
        // Sabbaq's own frame; in a release most classes are renamed out of app.sabbaq (-repackageclasses), so the first
        // frame outside the platform is theirs (audit A3-14: an Android frame was named instead).
        val frame = error.stackTrace.firstOrNull { f -> OWN.any { f.className.startsWith(it) } }
            ?: error.stackTrace.firstOrNull { f -> PLATFORM.none { f.className.startsWith(it) } }
            ?: error.stackTrace.firstOrNull()
        val at = frame?.let { "${it.fileName ?: "unknown"}:${it.lineNumber}" } ?: "unknown"
        val method = frame?.methodName ?: "unknown"
        // An anonymous class has no simple name (audit I-06: «e=» after R8): its binary name's last part instead.
        val type = error.javaClass.simpleName.ifEmpty { error.javaClass.name.substringAfterLast('.') }
        return clean("at=$at,m=$method,e=$type")
    }

    internal fun clean(s: String): String = s.lowercase().map { c -> if (c in 'a'..'z' || c in '0'..'9' || c in "_.:=,-") c else '_' }
        .joinToString("").take(96)
}
