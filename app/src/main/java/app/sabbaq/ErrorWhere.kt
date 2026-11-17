package app.sabbaq

/**
 * Where an error was thrown, as telemetry may carry it (detail ^[a-z0-9_.:=,-]{1,96}$): the first frame of Sabbaq's own
 * code, file, line and method, e.g. "at=enginehost.kt:612,m=scheduletap,e=illegalargumentexception". The release keeps
 * file names and line numbers for the engine (proguard-rules.pro), so the line is found without a mapping file.
 */
object ErrorWhere {
    private val OWN = listOf("app.sabbaq.")

    fun of(error: Throwable): String {
        val frame = error.stackTrace.firstOrNull { f -> OWN.any { f.className.startsWith(it) } } ?: error.stackTrace.firstOrNull()
        val at = frame?.let { "${it.fileName ?: "unknown"}:${it.lineNumber}" } ?: "unknown"
        val method = frame?.methodName ?: "unknown"
        return clean("at=$at,m=$method,e=${error.javaClass.simpleName}")
    }

    internal fun clean(s: String): String = s.lowercase().map { c -> if (c in 'a'..'z' || c in '0'..'9' || c in "_.:=,-") c else '_' }
        .joinToString("").take(96)
}
