package app.sabbaq.service.engine

/**
 * The ride-app version screen profiles are matched against: the version of the package whose window was read. The
 * telemetry's installed version looks only at the built-in package list, so after a package move handled by the
 * policy (apps.*_packages) an old package still installed won, or no version was found at all. Looked up per package
 * and kept [TTL_MS] (an update of the ride app shows within a minute); the installed version only when no window
 * package is known or it cannot be read.
 */
class WindowVersion(private val lookup: (String) -> String?) {
    private val cache = HashMap<String, Pair<String?, Long>>()

    fun of(packageName: String?, nowMs: Long, fallback: () -> String?): String? {
        if (packageName.isNullOrEmpty()) return fallback()
        val known = synchronized(cache) { cache[packageName] }
        val version = if (known != null && nowMs - known.second in 0 until TTL_MS) known.first else
            runCatching { lookup(packageName) }.getOrNull().also { v -> synchronized(cache) { if (cache.size >= MAX_PACKAGES) cache.clear(); cache[packageName] = v to nowMs } }
        return version ?: fallback()
    }

    companion object {
        const val TTL_MS = 60_000L
        /** Ride-app packages are few: a bound so a stream of other packages never grows it (audit A3-20). */
        const val MAX_PACKAGES = 32
    }
}
