package app.sabbaq.network


import android.os.SystemClock

/** جلسة ومهلة ترخيص محميتان بالقفل نفسه، ولا تُحفظان خارج الذاكرة. */
internal class AuthSessionStore(
    private val clock: MonotonicClock = MonotonicClock { android.os.SystemClock.elapsedRealtime() }
) {
    private val lock = Any()
    private val licenseLease = LicenseLease(clock)
    private var generation = 0L
    private var session: SessionSnapshot? = null
    /** Every write is under [lock]; the screens follow it without asking (Gemini 279 #73). */
    private val subscriptionState = kotlinx.coroutines.flow.MutableStateFlow<SubscriptionSnapshot?>(null)
    private var subscriptionSnapshot: SubscriptionSnapshot?
        get() = subscriptionState.value
        set(value) { subscriptionState.value = value }
    val subscriptions: kotlinx.coroutines.flow.StateFlow<SubscriptionSnapshot?> get() = subscriptionState

    fun beginAuthentication(): Long = synchronized(lock) {
        generation += 1
        session = null
        subscriptionSnapshot = null
        licenseLease.invalidate()
        generation
    }

    fun activate(attempt: Long, token: String, refresh: String? = null, issuedAt: Long = clock.nowMillis()): Boolean = synchronized(lock) {
        if (attempt != generation || session != null) return false
        session = SessionSnapshot(generation = generation, token = token, deviceId = null, refresh = refresh, issuedAt = issuedAt)
        subscriptionSnapshot = null
        licenseLease.invalidate()
        true
    }

    /**
     * The saved session, renewed after a restart, becomes the current one only if no sign-in or sign-out happened since
     * [expectedGeneration] (audit 03 H-01): the check and the activation are one step under the lock.
     */
    fun resume(expectedGeneration: Long, token: String, refresh: String, issuedAt: Long): Boolean = synchronized(lock) {
        if (generation != expectedGeneration || session != null) return false
        generation += 1
        subscriptionSnapshot = null
        licenseLease.invalidate()
        session = SessionSnapshot(generation = generation, token = token, deviceId = null, refresh = refresh, issuedAt = issuedAt)
        true
    }

    fun snapshot(): SessionSnapshot? = synchronized(lock) { session }

    fun isCurrentToken(token: String): Boolean = synchronized(lock) { session?.token == token }

    /**
     * The signed-in session's token now when [token] is it, or the one it was renewed from (audit 03 M-01: the sign-in
     * screen keeps the token it signed in with, and a renewal meanwhile made its device move fail); null otherwise.
     */
    fun liveToken(token: String): String? = synchronized(lock) {
        session?.takeIf { it.token == token || it.previousToken == token }?.token
    }

    fun monotonicNow(): Long = clock.nowMillis()

    fun hasValidLicense(): Boolean = synchronized(lock) { licenseLease.isValid() }

    fun subscriptionSnapshot(): SubscriptionSnapshot? = synchronized(lock) { subscriptionSnapshot }

    fun bindDevice(token: String, deviceId: String): Boolean = synchronized(lock) {
        val current = session ?: return false
        if (current.token != token) return false
        // The same device again (every periodic check) keeps the lease: only a new device waits for its answer
        // (audit A4-10: each check opened a moment with no valid licence).
        if (current.deviceId != deviceId) {
            session = current.copy(deviceId = deviceId)
            licenseLease.invalidate()
        }
        true
    }

    /** null تعني أن الجلسة تغيّرت قبل تطبيق الاستجابة. */
    fun replaceLicenseIfMatches(
        token: String,
        status: LicenseStatus,
        appVersionCode: Int,
        requestStartedAt: Long
    ): Boolean? = synchronized(lock) {
        if (session?.token != token) return@synchronized null
        licenseLease.replace(status, appVersionCode, requestStartedAt)
    }

    fun updateSubscriptionIfMatches(token: String, status: LicenseStatus): Boolean = synchronized(lock) {
        if (session?.token != token) return false
        subscriptionSnapshot = status.toSubscriptionSnapshot()
        true
    }

    fun invalidateLicenseIfMatches(token: String): Boolean = synchronized(lock) {
        if (session?.token != token) return@synchronized false
        licenseLease.invalidate()
        true
    }

    /** Renewed access token for the same session: device binding and license lease are kept. */
    fun replaceToken(oldToken: String, newToken: String, newRefresh: String, issuedAt: Long): Boolean = synchronized(lock) {
        val current = session ?: return false
        if (current.token != oldToken) return false
        session = current.copy(token = newToken, refresh = newRefresh, issuedAt = issuedAt, previousToken = oldToken)
        true
    }

    /** True when [token]'s session was the one signed in, and is cleared now. */
    fun clearIfMatches(token: String): Boolean = synchronized(lock) {
        if (session?.token != token) return@synchronized false
        licenseLease.invalidate()
        session = null
        subscriptionSnapshot = null
        true
    }

    /** Bumped by every sign-in attempt and sign-out: what began before a change must not act after it. */
    fun generation(): Long = synchronized(lock) { generation }

    fun clear() = synchronized(lock) {
        generation += 1
        licenseLease.invalidate()
        session = null
        subscriptionSnapshot = null
    }

}
