package app.sabbaq.ui

/** Why the dashboard's «ابدأ» did not start monitoring; the dashboard says each one in its own words. */
enum class StartFailure { DISCLOSURE_NEEDED, NO_LICENCE, FOREGROUND_NOT_ALLOWED, OTHER }

/** A start the dashboard refused on purpose, carrying which check refused it. */
class StartRefused(val failure: StartFailure) : Exception(failure.name)

object KeeperStart {
    /**
     * Rule 1.6: a subscriber is never stopped because the server was not reached. The lease lives only in memory, so
     * after a process restart without network only the paid period saved on this phone proves the subscription; the
     * same rule as [app.sabbaq.service.MonitoringStarter.start].
     */
    fun licensed(hasValidLicense: Boolean, subscriptionEndsAtMs: Long, nowMs: Long): Boolean =
        hasValidLicense || subscriptionEndsAtMs > nowMs

    /** The failure a start threw, typed for the dashboard's message. */
    fun failureOf(error: Throwable?): StartFailure = when {
        error is StartRefused -> error.failure
        // ForegroundServiceStartNotAllowedException exists from API 31 only, so it is matched by name.
        error?.javaClass?.name == "android.app.ForegroundServiceStartNotAllowedException" -> StartFailure.FOREGROUND_NOT_ALLOWED
        error is SecurityException -> StartFailure.FOREGROUND_NOT_ALLOWED
        else -> StartFailure.OTHER
    }
}

/** The red count on the dashboard tab: only what blocks or weakens monitoring and the driver can fix. */
object DashboardBadge {
    fun missing(
        accessibility: Boolean,
        licenseInMemory: Boolean,
        subscriptionEndsAtMs: Long,
        nowMs: Long,
        batteryUnrestricted: Boolean,
        autostartDone: Boolean,
    ): Int = listOf(
        accessibility,
        KeeperStart.licensed(licenseInMemory, subscriptionEndsAtMs, nowMs),
        batteryUnrestricted,
        autostartDone,
    ).count { !it }
}
