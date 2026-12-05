package app.sabbaq.service.engine

import android.os.SystemClock
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.TouchAim
import app.sabbaq.telemetry.TelemetryRepository

// Where a touch on coordinates may land (TouchAim), out of EngineHost (Gemini 279 #62): the quick check on the point,
// the aim memo, and the full read of the ride app's window before any touch on coordinates.

internal fun EngineHost.aimOfferTouch(x: Int, y: Int): Pair<Int, Int>? {
    val started = SystemClock.uptimeMillis()
    try { return aimOfferTouchNow(x, y) } finally { lastAimMs = SystemClock.uptimeMillis() - started }
}

private fun EngineHost.aimOfferTouchNow(x: Int, y: Int): Pair<Int, Int>? {
    val cfg = config()
    val root = activeOrFrontRideRoot(cfg) ?: return null
    val pkg = root.packageName?.toString()
    if (pkg == service.packageName) return if (app.sabbaq.service.LiveAcceptTest.isArmed()) x to y else null
    val app = appOf(pkg, cfg) ?: return null
    // Fast: the point is on the accept control and the decision is fresh (the offer cannot have changed meanwhile).
    val pending = flow.pending
    val offer = if (pending == null) hostOffer else null
    // Without a decided offer (a package that names none) nothing is fresh: the screen is read before the touch.
    val decidedMsAgo = pending?.let { SystemClock.elapsedRealtime() - it.detectedAtMs }
        ?: offer?.let { SystemClock.elapsedRealtime() - it.decidedAtMs } ?: Long.MAX_VALUE
    if (decidedMsAgo < EngineHost.FRESH_DECISION_MS && TouchAim.acceptAt(LiveNode(root), x, y, cfg.policy)) return x to y
    val decided = pending?.identity ?: offer?.identity ?: 0
    aimMemo.get(x, y, decided, SystemClock.elapsedRealtime(), cfg.policy.timing.aimMemoMs)?.let { return it }
    val height = service.resources.displayMetrics.heightPixels
    val readStarted = SystemClock.elapsedRealtimeNanos()
    val read = safeRead("aim") {
        // Bounded as the live read is (audit 09 P0-5): a touch waits on this read, never past the policy's parse budget.
        RideApps.read(app, LiveNode(root), height, cfg, flow.learnedIds, { SystemClock.uptimeMillis() },
            hardDeadline = SystemClock.uptimeMillis() + cfg.policy.timing.subtreeParseBudgetMs, minutesSettled = true,
            appVersion = profileVersion(app, cfg, root))
    }
    val readMs = (SystemClock.elapsedRealtimeNanos() - readStarted) / 1_000_000L
    TelemetryRepository.trace(TelemetryStage.DEVICE_INFO, TouchAim.readReason(readMs), detail = "ms=$readMs", provider = app.name.lowercase())
    val accept = read?.acceptNode?.let { runCatching { it.bounds() }.getOrNull() }
    return TouchAim.aim(x, y, accept, read?.isActiveRide == true, decided, read?.identity ?: 0, screenBounds())
        .also { aimMemo.put(x, y, decided, SystemClock.elapsedRealtime(), it) }
}
