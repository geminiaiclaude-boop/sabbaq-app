package app.sabbaq.service.engine

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The gate for the remote package's host commands (EngineHooks.HOST). The gate is checked when an event enters host
 * mode, but a command can come later: from a package timer (smart delay, retry, retake) that fires after the driver
 * stopped, after a licence refusal or while a notification accept holds window taps. Every command that acts on the
 * screen or another app is checked again when it runs, like the phone's own tap path; reads and reports are not.
 */
object HostGate {
    /** Commands that touch the screen, press keys or open an app. */
    val ACTING = setOf("tap", "refresh", "launch", "global", "directions", "trip_mode")

    /** Whether command [c] may run now. */
    fun mayRun(c: String?, allowed: Boolean): Boolean = allowed || c !in ACTING

    /** The package's answer for an acting command the gate refused, or null for one that expects none. */
    fun refusal(c: String?, id: String): JsonObject? = when (c) {
        "tap" -> buildJsonObject { put("e", "tapped"); put("id", id); put("method", "not_dispatched:gate") }
        "refresh" -> buildJsonObject { put("e", "refreshed"); put("id", id); put("ok", false) }
        "launch" -> buildJsonObject { put("e", "launched"); put("id", id); put("ok", false) }
        else -> null
    }

    /** A package timer that fires while the gate is closed is dropped, and every other timer of the package with it. */
    fun timerFires(allowed: Boolean): Boolean = allowed
}
