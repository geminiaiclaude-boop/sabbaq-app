package app.sabbaq.service.engine

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.TargetApp
import app.sabbaq.core.engine.TripMode
import app.sabbaq.core.engine.TripStep
import app.sabbaq.core.engine.UiNode

/**
 * Runs trip mode (TripMode): lets the map settle, opens the other ride app, works its screen until it says it is
 * offline or the deadline passes, and comes back. The driver's option, off by default; a phone without the other
 * app does nothing.
 */
internal class TripModeRunner(
    private val service: AccessibilityService,
    private val main: Handler,
    private val onPackages: (Set<String>) -> Unit,
    private val onFinished: (RideApp, Boolean, UiNode?) -> Unit,
    // The tap gate, asked again before each act (audit H-08): monitoring stopped or the licence refused after the accept
    // opens no app and taps nothing more; the back keys that leave the other app it opened still run.
    private val allowed: () -> Boolean = { true },
) {
    @Volatile var busy = false
        private set
    private var generation = 0
    private var startedAt = 0L
    private var lastActionAt = 0L
    private var menuOpened = false
    private var savedMap: String? = null
    private var stuck: UiNode? = null

    private var policy = app.sabbaq.core.engine.EnginePolicy.DEFAULT

    fun start(accepted: RideApp, policy: app.sabbaq.core.engine.EnginePolicy) {
        this.policy = policy
        if (busy) return
        val other = TripMode.otherApp(accepted) ?: return
        val launch = launchIntent(other) ?: return
        busy = true
        val run = ++generation
        startedAt = SystemClock.uptimeMillis()
        lastActionAt = 0L
        menuOpened = false
        savedMap = null
        stuck = null
        onPackages(packagesOf(other))
        waitForMap(run, other, launch)
    }

    fun stop() {
        generation++
        // The other app's screen is not held after a stop (audit A3-05).
        stuck = null
        if (busy) { busy = false; onPackages(emptySet()) }
    }

    private fun waitForMap(run: Int, other: RideApp, launch: Intent) {
        if (run != generation) return
        val elapsed = SystemClock.uptimeMillis() - startedAt
        val front = frontPackage()
        // A navigation app, not any app that is neither a ride app nor the system (MapApps, audit A3-15).
        val mapInFront = front != null && RideApps.of(front, app.sabbaq.core.engine.TargetApp.BOTH) == null && MapApps.isMap(service, front)
        if (!allowed()) { finish(run, other, false); return }
        if ((mapInFront && elapsed >= TripMode.MAP_MIN_MS) || elapsed >= TripMode.MAP_MAX_MS) {
            if (mapInFront) savedMap = front
            if (runCatching { service.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }.isFailure) {
                finish(run, other, false)
                return
            }
            startedAt = SystemClock.uptimeMillis()
            main.postDelayed({ scan(run, other) }, TripMode.SCAN_MS)
        } else {
            main.postDelayed({ waitForMap(run, other, launch) }, TripMode.MAP_POLL_MS)
        }
    }

    private fun scan(run: Int, other: RideApp) {
        if (run != generation) return
        if (!allowed()) { comeBack(run, other, false, 0); return }
        val now = SystemClock.uptimeMillis()
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
        val here = root?.packageName?.toString()
        if (now - startedAt > TripMode.TIMEOUT_MS) {
            // The screen that showed no known word: a redacted sample of it tells what to add to the policy.
            stuck = if (root != null && here != null && TripModePackages.owns(other, here)) LiveNode(root) else null
            comeBack(run, other, false, 0)
            return
        }
        // Only the other app's own window: whatever else came to the front is left alone.
        if (root != null && here != null && TripModePackages.owns(other, here)) {
            val node: UiNode = LiveNode(root)
            val step = runCatching { if (other == RideApp.PETRA) TripMode.petraStep(node, policy) else TripMode.jeenyStep(node, menuOpened, policy) }.getOrDefault(TripStep.Wait)
            when (step) {
                is TripStep.Done -> { comeBack(run, other, true, 0); return }
                is TripStep.Tap -> if (now - lastActionAt >= TripMode.ACT_GAP_MS && step.node.click()) {
                    lastActionAt = now
                    // Only the menu's own tap opens it (audit 09 P1-6: the end-call tap marked it open, and it was never asked for).
                    if (other == RideApp.JEENY && step.menu) menuOpened = true
                }
                is TripStep.Wait -> Unit
            }
        }
        main.postDelayed({ scan(run, other) }, TripMode.SCAN_MS)
    }

    private fun comeBack(run: Int, other: RideApp, offline: Boolean, backs: Int) {
        if (run != generation) return
        val here = frontPackage()
        if (here != null && TripModePackages.owns(other, here) && backs < TripMode.MAX_BACKS) {
            runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            main.postDelayed({ comeBack(run, other, offline, backs + 1) }, TripMode.RETURN_CHECK_MS)
            return
        }
        // The back key may have gone home rather than to the map.
        savedMap?.let { map ->
            if (frontPackage() != map) runCatching {
                service.packageManager.getLaunchIntentForPackage(map)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)?.let(service::startActivity)
            }
        }
        finish(run, other, offline)
    }

    private fun finish(run: Int, other: RideApp, offline: Boolean) {
        if (run != generation) return
        busy = false
        onPackages(emptySet())
        onFinished(other, offline, stuck.takeIf { !offline })
        stuck = null
    }

    private fun frontPackage(): String? = runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /** The app's packages as the engine knows them: built-in and the policy's «apps.*_packages» (TripModePackages). */
    private fun packagesOf(app: RideApp): Set<String> = TripModePackages.of(app)

    private fun launchIntent(app: RideApp): Intent? = TripModePackages.launchOrder(app).firstNotNullOfOrNull {
        runCatching { service.packageManager.getLaunchIntentForPackage(it) }.getOrNull()
    }
}

/**
 * Trip mode's packages of a ride app, from [RideApps] (built-in and the policy's «apps.*_packages»): they were hard-coded,
 * so after a package move followed by the policy trip mode could neither open nor recognise the other app.
 */
internal object TripModePackages {
    fun of(app: RideApp): Set<String> =
        RideApps.packages(TargetApp.valueOf(app.name), "").filter { it.isNotEmpty() }.toSet()

    /** The policy's packages first: one it adds is where the app moved to, the built-in one may linger installed. */
    fun launchOrder(app: RideApp): List<String> = of(app).toList().reversed()

    fun owns(app: RideApp, packageName: String): Boolean = of(app).any { it.equals(packageName, ignoreCase = true) }
}
