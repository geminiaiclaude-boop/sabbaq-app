package app.sabbaq.service

import android.content.Context
import app.sabbaq.Settings
import app.sabbaq.core.engine.SnipingGate
import app.sabbaq.core.engine.TrustedClock
import app.sabbaq.fleet.EnginePolicyRepository
import app.sabbaq.fleet.FleetRepository

/**
 * The reference engine's gate, shared by the accessibility pipeline ([SabbaqA11yService]) and the
 * notification path ([SabbaqNotificationService]) so both act under exactly the same rules: the
 * driver's own switch, consent, the saved subscription end date, a required update, a tampered build
 * and a tampered clock. A network failure, a lost session or a process restart never stops a tap.
 */
object EngineGate {
    private const val NEWEST_SEEN_WRITE_STEP_MS = 60_000L

    fun check(context: Context): SnipingGate.Result {
        val result = SnipingGate.check(
            monitoringWanted = Settings.monitoringWanted,
            disclosureAccepted = Settings.a11yDisclosureAccepted,
            subscriptionEndsAtMs = Settings.subscriptionEndsAtMs,
            newestSeenMs = Settings.newestSeenMs,
            nowMs = System.currentTimeMillis(),
            updateRequired = FleetRepository.updateRequired(),
            // A resigned, repackaged or debugged copy of Sabbaq does not tap (owner, 2026-11-06).
            tampered = app.sabbaq.security.TamperInspector.tampered(context),
            clockTamperMs = EnginePolicyRepository.policy().decision.clockTamperHours * 3_600_000L,
            trustedNowMs = trustedNow(),
        )
        // The gate never lowers it; only a licence answer's server time does (SupabaseClient).
        if (result.newestSeenMs - Settings.newestSeenMs >= NEWEST_SEEN_WRITE_STEP_MS) Settings.newestSeenMs = result.newestSeenMs
        return result
    }

    /**
     * Whether monitoring may be started now, by the gate's own rules but for the switch it is about to turn on (audit
     * A4-02): every way of starting (the dashboard, the floating button, the tile, a pending start) asks this, so none
     * starts on a clock set back or under a forced update. Null, or "no_licence" (no paid period, or a clock set back),
     * "no_disclosure", "update_required", "app_tampered". A licence the server confirmed in this process counts as paid.
     */
    fun startRefusal(context: Context): String? {
        val r = SnipingGate.check(
            monitoringWanted = true,
            disclosureAccepted = Settings.a11yDisclosureAccepted,
            subscriptionEndsAtMs = Settings.subscriptionEndsAtMs,
            newestSeenMs = Settings.newestSeenMs,
            nowMs = System.currentTimeMillis(),
            updateRequired = FleetRepository.updateRequired(),
            tampered = app.sabbaq.security.TamperInspector.tampered(context),
            clockTamperMs = EnginePolicyRepository.policy().decision.clockTamperHours * 3_600_000L,
            trustedNowMs = trustedNow(),
        )
        return when (r.reason) {
            null -> null
            "subscription_unknown", "subscription_expired" -> if (app.sabbaq.network.SupabaseClient.hasValidLicense()) null else "no_licence"
            "clock_tampered" -> "no_licence"
            "disclosure_required" -> "no_disclosure"
            else -> r.reason
        }
    }

    /**
     * The time the paid period is judged by, as the gate judges it (audit M-12): the server's time for this boot, or
     * without it never earlier than the newest time Sabbaq has seen. The keeper read the wall clock alone, so a clock set
     * back showed «running» over a shut gate.
     */
    fun licenceNow(): Long = trustedNow() ?: maxOf(System.currentTimeMillis(), Settings.newestSeenMs)

    /** Anchor of the server time for the current boot, cached; read from Settings once per process or anchor. */
    @Volatile private var anchor: LongArray? = null

    private fun trustedNow(): Long? {
        val a = anchor ?: longArrayOf(Settings.clockAnchorWallMs, Settings.clockAnchorElapsedMs, Settings.clockAnchorBoot.toLong(),
            Settings.bootCount().toLong()).also { anchor = it }
        return TrustedClock.now(a[0], a[1], a[2].toInt(), android.os.SystemClock.elapsedRealtime(), a[3].toInt())
    }

    /** A licence answer's server time: the anchor for this boot, and the gate's window is worked out again. */
    fun anchorServerTime(serverMs: Long) {
        val elapsed = android.os.SystemClock.elapsedRealtime()
        val boot = Settings.bootCount()
        Settings.setClockAnchor(serverMs, elapsed, boot)
        anchor = longArrayOf(serverMs, elapsed, boot.toLong(), boot.toLong())
        window = null
    }

    /**
     * The gate's answer worked out ahead of the offer (owner, 2026-11-22: an offer is accepted in the least time, and
     * whether monitoring is on, the disclosure accepted, the subscription paid, an update forced or the build genuine
     * are not questions for that moment). Worked out again only when an input changes: a setting is written
     * ([Settings.gateInputsVersion]), the release or the engine policy is replaced. Between changes an offer reads one
     * window: open, and the clock inside [Window.fromMs, Window.untilMs] (the paid period's end, and the clock-tamper
     * bound), so expiry and a clock moved back still close it at once. A debugger attached later is caught by the next
     * full [check] (the keeper's minute loop and every blocked event run it).
     */
    fun open(context: Context): Boolean {
        val w = window
        if (w == null || w.version != Settings.gateInputsVersion || w.release !== FleetRepository.release.value ||
            w.policy !== EnginePolicyRepository.policy()) return refresh(context)
        val now = System.currentTimeMillis()
        // The paid period's end by the later of the wall clock and the anchored server time (audit A1-01).
        val effective = trustedNow()?.let { maxOf(now, it) } ?: now
        return w.open && now >= w.fromMs && effective <= w.untilMs
    }

    /** The full check, and the window it leaves for the offers that follow. */
    fun refresh(context: Context): Boolean {
        val release = FleetRepository.release.value
        val policy = EnginePolicyRepository.policy()
        val result = check(context)
        // Read after the check: the check itself may move the newest-seen time, which counts as a gate input, and the
        // window taken before it was stale at once (audit A3-02).
        val version = Settings.gateInputsVersion
        val tamperMs = policy.decision.clockTamperHours * 3_600_000L
        window = Window(result.allowed, version, release, policy,
            fromMs = Settings.newestSeenMs - tamperMs, untilMs = Settings.subscriptionEndsAtMs)
        return result.allowed
    }

    private class Window(
        val open: Boolean, val version: Int, val release: Any, val policy: Any, val fromMs: Long, val untilMs: Long,
    )

    @Volatile private var window: Window? = null
}
