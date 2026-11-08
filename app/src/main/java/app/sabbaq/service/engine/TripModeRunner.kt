package app.sabbaq.service.engine

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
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
        if (busy) { busy = false; onPackages(emptySet()) }
    }

    private fun waitForMap(run: Int, other: RideApp, launch: Intent) {
        if (run != generation) return
        val elapsed = SystemClock.uptimeMillis() - startedAt
        val front = frontPackage()
        val mapInFront = front != null && RideApps.of(front, app.sabbaq.core.engine.TargetApp.BOTH) == null && !isSystem(front)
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
        val now = SystemClock.uptimeMillis()
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
        val here = root?.packageName?.toString()
        if (now - startedAt > TripMode.TIMEOUT_MS) {
            // The screen that showed no known word: a redacted sample of it tells what to add to the policy.
            stuck = if (root != null && here != null && here in packagesOf(other)) LiveNode(root) else null
            comeBack(run, other, false, 0)
            return
        }
        // Only the other app's own window: whatever else came to the front is left alone.
        if (root != null && here != null && here in packagesOf(other)) {
            val node: UiNode = LiveNode(root)
            val step = runCatching { if (other == RideApp.PETRA) TripMode.petraStep(node, policy) else TripMode.jeenyStep(node, menuOpened, policy) }.getOrDefault(TripStep.Wait)
            when (step) {
                is TripStep.Done -> { comeBack(run, other, true, 0); return }
                is TripStep.Tap -> if (now - lastActionAt >= TripMode.ACT_GAP_MS && step.node.click()) {
                    lastActionAt = now
                    if (other == RideApp.JEENY) menuOpened = true
                }
                is TripStep.Wait -> Unit
            }
        }
        main.postDelayed({ scan(run, other) }, TripMode.SCAN_MS)
    }

    private fun comeBack(run: Int, other: RideApp, offline: Boolean, backs: Int) {
        if (run != generation) return
        val here = frontPackage()
        if (here != null && here in packagesOf(other) && backs < TripMode.MAX_BACKS) {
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

    private fun isSystem(packageName: String) = packageName == "android" || "systemui" in packageName || "launcher" in packageName

    private fun packagesOf(app: RideApp): Set<String> = when (app) {
        RideApp.JEENY -> setOf(RideApps.JEENY_PACKAGE)
        RideApp.PETRA -> setOf("com.PetraRide_Captain", RideApps.PETRA_PACKAGE)
        RideApp.BOLT -> setOf(RideApps.BOLT_PACKAGE)
    }

    private fun launchIntent(app: RideApp): Intent? = packagesOf(app).firstNotNullOfOrNull {
        runCatching { service.packageManager.getLaunchIntentForPackage(it) }.getOrNull()
    }
}
