package app.sabbaq.fleet

import android.os.SystemClock
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.ShadowCheck
import app.sabbaq.core.engine.UiNode
import app.sabbaq.telemetry.TelemetryRepository

/**
 * Runs ShadowCheck on a ride-app screen that failed to read: on a low-priority thread, at most once every 20 seconds per
 * ride app and miss reason, read-only (the reader never taps). A hit is reported so the server can adopt the word once
 * enough drivers confirm it. Jeeny's words are its lexicon's; Bolt's and Petra's are their policy lists' (Gemini 279 #133).
 */
object ShadowTester {
    private const val GAP_MS = 20_000L
    /** A trip or map screen is tried once a minute at most: it shows for minutes, unchanged. */
    private const val NOT_OFFER_GAP_MS = 60_000L
    private val last = HashMap<String, Long>()

    private fun appOf(provider: String): RideApp? = when (provider) {
        "jeeny" -> RideApp.JEENY
        "bolt" -> RideApp.BOLT
        "petra" -> RideApp.PETRA
        else -> null
    }

    private fun due(key: String, gap: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(last) {
            val prev = last[key]
            if (prev != null && now - prev < gap) return false
            last[key] = now
        }
        return true
    }

    private fun reader(app: RideApp, screen: UiNode, screenHeight: Int): (EngineConfig) -> ParsedRide? = { cfg ->
        RideApps.read(app, screen, screenHeight, cfg, null, { SystemClock.uptimeMillis() })
    }

    /** A screen known not to be an offer: a shadow word that makes it one is reported (ShadowCheck.falseOffers). */
    fun testNotOffer(provider: String, screen: UiNode?, screenHeight: Int) {
        screen ?: return
        val app = appOf(provider) ?: return
        val shadow = FleetRepository.shadow()
        if (shadow.version <= 0) return
        if (app != RideApp.JEENY && ShadowCheck.RIDE_APP_LISTS.keys.none { it.startsWith("$provider.") && shadow.rideApp[it].orEmpty().isNotEmpty() }) return
        if (!due("$provider:not_offer", NOT_OFFER_GAP_MS)) return
        val base = FleetRepository.effectiveConfig(Settings.engineConfig)
        runCatching {
            ScreenSamples.walker.execute {
                val hits = runCatching {
                    if (app == RideApp.JEENY) ShadowCheck.falseOffers(base, shadow, reader(app, screen, screenHeight))
                    else ShadowCheck.rideAppHits(app, base, shadow, notOffer = true, read = reader(app, screen, screenHeight))
                }.getOrNull().orEmpty()
                for (hit in hits) TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, hit.reason, detail = hit.detail, provider = provider)
            }
        }
    }

    fun test(provider: String, reason: String, screen: UiNode?, screenHeight: Int) {
        screen ?: return
        val app = appOf(provider) ?: return
        val shadow = FleetRepository.shadow()
        if (shadow.version <= 0) return
        // Jeeny learns its time, fare and accept words; Bolt and Petra their accept words and ids.
        if (app == RideApp.JEENY && reason !in setOf("no_minutes", "no_price", "no_accept")) return
        if (app != RideApp.JEENY && reason != "no_accept") return
        if (!due("$provider:$reason", GAP_MS)) return
        val base = FleetRepository.effectiveConfig(Settings.engineConfig)
        runCatching {
            // The sampler's thread: AccessibilityNodeInfo must never be walked by two threads at once.
            ScreenSamples.walker.execute {
                val hits = runCatching {
                    if (app == RideApp.JEENY) ShadowCheck.findAll(base, shadow, reason, reader(app, screen, screenHeight))
                    else ShadowCheck.rideAppHits(app, base, shadow, notOffer = false, read = reader(app, screen, screenHeight))
                }.getOrNull().orEmpty()
                for (hit in hits) TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, hit.reason, detail = hit.detail, provider = provider)
            }
        }
    }
}
