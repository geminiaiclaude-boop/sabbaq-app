package app.sabbaq.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import app.sabbaq.Settings
import app.sabbaq.core.engine.DeviceSetup
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.TargetApp
import app.sabbaq.service.engine.LiveNode

/**
 * One check the driver started from Sabbaq: for up to 90 seconds, watches the phone's own settings for this step,
 * moves through menu entries toward it, and records it when the screen shows it set. It reads only the settings
 * packages of this phone's family, sends nothing, ends the moment a ride app comes to the front, and never taps a
 * switch: the driver makes the change.
 */
internal class DeviceSetupSession(
    private val service: AccessibilityService,
    private val main: Handler,
    private val onPackages: (Set<String>) -> Unit,
    private val onFinished: (DeviceSetup.Step, Boolean, String) -> Unit,
) {
    private val family = DeviceSetup.familyOf(Build.MANUFACTURER, Build.BRAND)
    private var step: DeviceSetup.Step? = null
    private var until = 0L
    private var moves = 0
    private var scrolls = 0
    private val tried = HashSet<String>()
    private var lastSeen = "none"
    private val check = Runnable { tick() }

    val active: Boolean get() = step != null

    fun start(step: DeviceSetup.Step) {
        stop()
        val packages = DeviceSetup.packages(family)
        if (packages.isEmpty()) return
        this.step = step
        until = SystemClock.uptimeMillis() + DeviceSetup.SESSION_MS
        moves = 0
        scrolls = 0
        tried.clear()
        lastSeen = "none"
        onPackages(packages)
        main.postDelayed(check, 500L)
    }

    fun stop() {
        main.removeCallbacks(check)
        if (step != null) { step = null; onPackages(emptySet()) }
    }

    private fun tick() {
        val step = this.step ?: return
        if (SystemClock.uptimeMillis() > until) { finish(step, false); return }
        val root = runCatching { service.rootInActiveWindow }.getOrNull()
        val here = root?.packageName?.toString()
        if (here != null && RideApps.of(here, TargetApp.BOTH) != null) { finish(step, false); return }
        var wait = DeviceSetup.CHECK_MS
        if (root != null && here != null && here in DeviceSetup.packages(family)) {
            val node = LiveNode(root)
            lastSeen = "pkg=" + here.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '.' }.take(40) + "," + runCatching { DeviceSetup.shape(node) }.getOrDefault("app=0,tog=0")
            val policy = app.sabbaq.fleet.EnginePolicyRepository.policy()
            if (runCatching { DeviceSetup.isCorrect(family, step, node, policy = policy) }.getOrDefault(false)) { finish(step, true); return }
            val entry = if (moves < DeviceSetup.MAX_MOVES && policy.switches.setupMoves) runCatching { DeviceSetup.nextEntry(family, step, node, tried, policy = policy) }.getOrNull() else null
            if (entry != null) {
                tried += entry.first
                moves++
                entry.second.click()
                wait = DeviceSetup.AFTER_MOVE_MS
            } else if (scrolls < DeviceSetup.MAX_SCROLLS && !DeviceSetup.showsApp(node) && node.scrollForward()) {
                scrolls++
                wait = DeviceSetup.AFTER_MOVE_MS
            }
        }
        main.postDelayed(check, wait)
    }

    private fun finish(step: DeviceSetup.Step, verified: Boolean) {
        val key = DeviceSetup.key(family, step)
        if (verified) Settings.markDeviceSetupDone(key) else Settings.markDeviceSetupTried(key)
        stop()
        onFinished(step, verified, "$lastSeen,mv=$moves,sc=$scrolls")
    }
}
