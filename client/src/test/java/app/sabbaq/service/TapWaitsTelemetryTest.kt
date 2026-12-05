package app.sabbaq.service

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every tap's telemetry says what its offer waited for (owner 2026-11-19: offer to tap 294 ms at the median, the tap
 * 18 ms, and nothing to say where the rest went). The waits of the booked reads reach the tap's CLICK_RESULT, on the
 * phone and in the engine package.
 */
class TapWaitsTelemetryTest {
    private val host = (app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/service/engine/EngineHost.kt") + "\n" + File("src/main/java/app/sabbaq/service/engine/EngineHostRemote.kt").readText())
    private val pkg = File("../core/src/main/kotlin/app/sabbaq/core/engine/remote/AcceptHost.kt").readText()

    @Test fun the_phone_s_tap_carries_its_waits() {
        assertTrue("each hold, place wait and re-read is logged on the frame",
            listOf("frame.afterPriceHold(pricePart, destinationPart)", "frame.afterZoneHold(zoneHold)", "frame.afterReread(delays[frame.rereads])").all { it in host })
        assertTrue("the deciding frame's log goes to the tap", "booked = result, rereads = frame.rereads," in host && "waits = frame.waits.arrived(result.parsed, elapsed)" in host)
        assertTrue("with the read time and the smart delay", "waits.detail(parseMs, action.pending.delayMs)" in host)
        assertTrue("after the ladder's words", "app.sabbaq.core.engine.WaitLog.join(ladderDetail(), app.sabbaq.core.engine.WaitLog.endToEnd(eventLagMs, sinceFrame) + it + aimed)" in host)
    }

    @Test fun the_package_s_tap_carries_its_waits() {
        assertTrue("frame.waits = frame.waits.hold(priceHold, destinationHold)" in pkg)
        assertTrue("frame.waits = frame.waits.reread(delays[frame.rereads - 1])" in pkg)
        assertTrue("put(\"ladder\", p.waits.detail(0L, p.pending.delayMs))" in pkg)
    }
}
