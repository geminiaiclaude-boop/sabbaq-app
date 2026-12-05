package app.sabbaq.core.engine

import kotlinx.serialization.json.JsonObject

/**
 * The accept cycle's remaining decisions the phone takes itself (EngineHost), each one a point where the remote package
 * may decide instead (docs/REMOTE_ENGINE_CODE.md; owner 2026-11-17: this build is the last update). The phone asks the
 * package with the point's facts; an answer replaces its own decision, null keeps it. This built-in version answers null
 * everywhere: a fix is a package whose EngineHooks answers.
 *
 * - [ACTION]: a decided frame (tap or no tap): {"kind","accept","reason","price","minutes","provider","pending"} →
 *   {"tap":false} to hold a tap back.
 * - [TAP]: the tap about to be sent: {"methods","delay","button":[l,t,r,b],"screen":[w,h],"turbo"} →
 *   {"methods":[…],"delay":ms,"point":[x,y]}, each optional.
 * - [AFTER_TAP]: what follows a sent tap: {"method","held","next"} → {"next":"RETRY"|"RETRY_NOW"|"WAIT"|"RELEASE"}.
 * - [WATCHDOG]: how long a tap waits for its confirmation: {"ms","provider"} → {"ms":n}.
 * - [TURBO]: turbo's tap before any read: {"x","y","provider","seen"} → {"tap":true} to tap though no offer word was
 *   seen, {"tap":false} to wait for the read instead.
 * - [REPEAT]: an offer held back as already handled: {"reason":"post_click_suppressed"|"same_ride_cooldown"|
 *   "global_click_cooldown"|"turbo_cooldown","identity","price","minutes","provider","since"} → {"tap":true} to take it
 *   as a new offer.
 */
object EngineHooks {
    const val ACTION = "action"
    const val TAP = "tap"
    const val AFTER_TAP = "after_tap"
    const val WATCHDOG = "watchdog"
    const val TURBO = "turbo"
    const val REPEAT = "repeat"
    /**
     * The whole accept cycle run by the package: the phone hands it every event and carries out its commands only.
     * Event in: {"e":"event","type","pkg","t","src"} (src: a handle to read with), {"e":"read","id","pkg","tree"},
     * {"e":"tapped","id","method"}, {"e":"timer","id"}, {"e":"zones","id","reject","diag"}, {"e":"refreshed","id","ok"}.
     * Answer: {"cmds":[…]} with, each by "c":
     * read {id, window:"active"|"ride"|"source", max, async} · tap {id, read, node, method:"ladder"|"semantic"|"parent"|
     * "gesture"|"root", methods, x, y, w, h} · refresh {id, read, node} · timer {id, ms} · cancel {id} · zones {id, read,
     * ride, accepted} · report {kind:"offer"|"rejected"|"tap"|"retry"|"outcome"|"idle"|"miss", read, ride, decision,
     * pending, method, latency, outcome, late, elapsed, reason, detail, source, first} · telemetry {stage, reason, detail}
     * · directions {app} · trip_mode {app} · forget {read}. An answer of null (or no answer in time) runs the event the
     * phone's own way, so a host package that fails never stops the cycle.
     */
    const val HOST = "host"

    /** The points this package answers: the phone asks no other, so an unused hook costs no time on the tap path. */
    val points: Set<String> = emptySet()

    /** The package's answer at [point], or null to keep the phone's own decision. */
    @Suppress("UNUSED_PARAMETER")
    fun answer(point: String, input: JsonObject, config: EngineConfig): JsonObject? = null
}
