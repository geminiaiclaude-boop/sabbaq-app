package app.sabbaq.service.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The gate for the remote package's host commands (EngineHooks.HOST). The gate is checked when an event enters host
 * mode, but a command can come later: from a package timer (smart delay, retry, retake) that fires after the driver
 * stopped, after a licence refusal or while a notification accept holds window taps. While the gate is closed only the
 * package's account of itself runs (reports, telemetry, forgetting a read, cancelling a timer) and the end of a watch
 * (audit 10 UPG-03): a read, a timer, a zone question or a new watch is refused too, and answered so that the package
 * waits for nothing.
 */
object HostGate {
    /** Commands that touch the screen, press keys or open an app. */
    val ACTING = setOf("tap", "refresh", "launch", "global", "directions", "trip_mode")

    /** Commands that only record or let go: they run whatever the gate says. */
    val PASSIVE = setOf("report", "telemetry", "forget", "cancel", "pin")

    /** Whether command [c] may run now; [endsWatch] a watch with no packages, which only stops watching. */
    fun mayRun(c: String?, allowed: Boolean, endsWatch: Boolean = false): Boolean = allowed || c in PASSIVE || (c == "watch" && endsWatch)

    /** The package's answer for a command the gate refused, or null for one that expects none. */
    fun refusal(c: String?, id: String): JsonObject? = when (c) {
        "tap" -> buildJsonObject { put("e", "tapped"); put("id", id); put("method", "not_dispatched:gate") }
        "refresh" -> buildJsonObject { put("e", "refreshed"); put("id", id); put("ok", false) }
        "launch" -> buildJsonObject { put("e", "launched"); put("id", id); put("ok", false) }
        // A read, a wait or a zone question the phone will not answer: the package drops what it waited for
        // (AcceptHost.onReset). A read answered with no window would have been reported as an unreadable screen.
        "read", "timer", "zones" -> buildJsonObject { put("e", "reset") }
        else -> null
    }

    /** A package timer that fires while the gate is closed is dropped, and every other timer of the package with it. */
    fun timerFires(allowed: Boolean): Boolean = allowed
}
