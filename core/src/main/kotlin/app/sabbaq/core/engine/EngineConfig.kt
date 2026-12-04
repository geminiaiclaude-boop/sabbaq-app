package app.sabbaq.core.engine

import kotlinx.serialization.Serializable

@Serializable
enum class LogicMode { AND, OR }

@Serializable
enum class DestinationMode { INCLUDE, EXCLUDE }

/** The reference engine `paymentFilterMode`: all, cash only, card only. */
@Serializable
enum class PaymentMode { ALL, CASH, CARD }

/** The reference engine `waitSaveFilterMode`: off, or exclude "wait & save" (economy) offers (Bolt). */
@Serializable
enum class WaitSaveMode { OFF, EXCLUDE }

/**
 * The driver's settings, field for field the subset of the reference engine's EngineConfig that its
 * decision and reader use (reference engine notes). No condition is on at first install (owner,
 * 2026-10-30): every offer is accepted until the driver switches a condition on, and missing
 * screen data never rejects unless the driver switches a reject-on-unknown option on. Settings
 * saved by older versions keep their values (EngineConfigStore).
 */
@Serializable
data class EngineConfig(
    val minPrice: Double = 0.0,
    val maxPrice: Double = 0.0,
    val minTime: Int = 0,
    val maxTime: Int = 0,
    val priceEnabled: Boolean = false,
    val timeEnabled: Boolean = false,
    val logicMode: LogicMode = LogicMode.AND,
    /** The reference engine `dest_check_enabled` with `dest_home_mode` include. */
    val destCheckEnabled: Boolean = false,
    val destKeywords: String = "",
    val destHomeMode: DestinationMode = DestinationMode.INCLUDE,
    val destExcludeEnabled: Boolean = false,
    val destExcludeKeywords: String = "",
    val destIncludeRejectOnUnknown: Boolean = false,
    val destExcludeRejectOnUnknown: Boolean = false,
    /** Accept offers whose destination cannot be read. */
    val snipingNoDest: Boolean = true,
    val bypassTimeEnabled: Boolean = false,
    val bypassTimePrice: Double = 0.0,
    /** The time bypass up to this many minutes only (audit 32-04); 0 = any time. */
    val bypassTimeMaxMinutes: Int = 0,
    /** The farthest pickup in km, beside the pickup minutes (audit 32-04); 0 = none. Unread = never a rejection. */
    val maxPickupKm: Double = 0.0,
    /**
     * «أقصى بُعد للوجهة» (a driver taken 40 km north and back empty, 2026-12-04): refuse a destination farther than this
     * from the driver, straight-line km; 0 = none. A destination whose place is not known is never refused by it (rule 1.5),
     * and a fare at or above [destMaxKmFareOverride] (0 = no exception) takes it however far.
     */
    val destMaxKmEnabled: Boolean = false,
    val destMaxKm: Double = 0.0,
    val destMaxKmFareOverride: Double = 0.0,
    /** «ربحية الرحلة» (ProfitabilityEngine, audit 33-09): off by default; each limit at 0 is none. */
    val profitOn: Boolean = false,
    val minFarePerKm: Double = 0.0,
    val minFarePerMinute: Double = 0.0,
    val minHourlyRate: Double = 0.0,
    val profitCommissionPercent: Double = 0.0,
    /** The driver's time counts the way to the rider too (the trip alone when false). */
    val profitCountsPickup: Boolean = true,
    /**
     * «إنقاذ الرحلات عالية العائد» (audit 33-09, Gemini 279 #269): a trip whose net hourly yield reaches this passes the
     * fare and time limits it would miss; 0 = off. Only a card that prints the trip's minutes is judged (Bolt).
     */
    val highYieldRescueHourly: Double = 0.0,
    /** Decline a turned-down offer on its own decline button (SafeAutoDecline, audit 33-23); off by default. */
    val autoDeclineRejected: Boolean = false,
    /** The driver's shifts (ShiftSchedule, audit 33-10), as JSON; "" = none. */
    val shiftsJson: String = "",
    /** The driver's «avoid similar offers» ranges (AvoidanceBands, audit 32-06), as JSON; "" = none. */
    val avoidBandsJson: String = "",
    val paymentFilterMode: PaymentMode = PaymentMode.ALL,
    val paymentRejectOnUnknown: Boolean = false,
    val ratingFilterEnabled: Boolean = false,
    val minRating: Double = 0.0,
    val ratingRejectOnUnknown: Boolean = false,
    val waitSaveFilterMode: WaitSaveMode = WaitSaveMode.OFF,
    val smartDelayEnabled: Boolean = false,
    val smartDelayMinMs: Int = 0,
    val smartDelayMaxMs: Int = 0,
    val acceptKeywordsExtra: String = "",
    val timeKeywordsExtra: String = "",
    val currencyKeywordsExtra: String = "",
    val noiseKeywordsExtra: String = "",
    /** Accept-button ids learned from the fleet's confirmed accepts (comma list); never typed by the driver. */
    val acceptViewIdsExtra: String = "",
    val targetApp: TargetApp = TargetApp.JEENY,
    /** The reference engine turbo: tap the saved point the instant an offer word appears. */
    val turboModeEnabled: Boolean = false,
    /** The reference engine's `stealth_gestures_enabled` (off by default): a jittered, human-length gesture tap (TapStyle). */
    val stealthGesturesEnabled: Boolean = false,
    /** Taps the trip's directions button once the accept is confirmed (off by default; beyond the reference). */
    val autoOpenMaps: Boolean = false,
    /**
     * A Jeeny offer notification while the driver is in another app opens Jeeny's offer screen (audit 31-05, off by
     * default): the window shows the destination the notification lacks, so the offer is decided with it. Never on a
     * locked screen or during a call, once per offer.
     */
    val bringRideAppToFront: Boolean = false,
    /** Trip mode: after a confirmed accept, stop taking offers in the other ride app (off by default; TripMode). */
    val tripModeEnabled: Boolean = false,
    /** With trip mode: the other app turned back on by itself once the trip ended (Gemini 279 #272; off by default). */
    val tripRearm: Boolean = false,
    val clickX: Int? = null,
    val clickY: Int? = null,
    /**
     * Turbo points calibrated on each ride app (audit 31-03): provider ("jeeny", "bolt", "petra") to [x, y] in screen
     * pixels, set by dragging a crosshair over that app's real screen. One wins over [clickX]/[clickY] for its app's
     * offers. Every coordinate touch still goes through TouchAim, so nothing is tapped unless the accept button is there.
     */
    val turboPoints: Map<String, List<Int>> = emptyMap(),
    /** Geographic zones (the reference engine `dest_zones_*`): accept only destinations inside these polygons. */
    val destZonesEnabled: Boolean = false,
    val destZonesJson: String = "[]",
    val destZonesRejectOnUnknown: Boolean = false,
    val destZonesBearingEnabled: Boolean = true,
    val destZonesBearingMarginDeg: Double = 25.0,
    val destZonesOnTheWayEnabled: Boolean = false,
    val travelAngleTolDeg: Double = 20.0,
    val travelOvershootKm: Double = 2.0,
    val corridorHalfWidthKm: Double = 1.5,
    val destZonesRouteApiBudgetMs: Long = 0L,
    /** Exclude zones: reject destinations inside these polygons. */
    val destExcludeZonesEnabled: Boolean = false,
    val destExcludeZonesJson: String = "[]",
    val destExcludeZonesRejectOnUnknown: Boolean = false,
    val destExcludeProximityMaxKm: Double = 60.0,
    val destExcludeBearingMarginDeg: Double = 30.0,
    /** Shared exclude zones published to every driver; [globalDestExcludeOptOut] ignores them. */
    val globalDestExcludeZonesJson: String = "[]",
    val globalDestExcludeOptOut: Boolean = false,
    /**
     * «المناطق الحكومية» (owner, 2026-11-09): the administration's shared zones apply only when the driver switches
     * them on, off by default and apart from the driver's own avoid zones. A config saved before has no value: off.
     */
    val governmentZonesEnabled: Boolean = false,
    /** The default zones the driver switched off one by one ([zones.SharedZones.key] of each, as a JSON list). */
    val globalDestExcludeOffJson: String = "[]",
    /** The ready places the driver switched on, by [app.sabbaq.core.engine.zones.SharedZones.key]; none by default. */
    val globalDestExcludeOnJson: String = "[]",
    val globalZoneProximityKm: Double = 0.0,
    /** Smart destination ("heading home"): accept only destinations within [smartDestAngle]° of this point's bearing. */
    val smartDestActive: Boolean = false,
    val smartDestLat: Double = 0.0,
    val smartDestLng: Double = 0.0,
    val smartDestAngle: Double = 45.0,
    /** The administration's engine policy (0031); never saved with the driver's settings. */
    @kotlinx.serialization.Transient val policy: EnginePolicy = EnginePolicy.DEFAULT,
) {
    /** The reference engine `priceEnabled && priceFilterEnabled` (the second flag is always on in its UI). */
    val priceFilterOn: Boolean get() = priceEnabled && (minPrice > 0.0 || maxPrice > 0.0)
    /** As the price check: switched on without a limit it checks nothing (it passed every offer under «or»). */
    val timeFilterOn: Boolean get() = timeEnabled && (minTime > 0 || maxTime > 0)
    val excludeOn: Boolean get() = destHomeMode == DestinationMode.EXCLUDE && destExcludeEnabled
    val includeOn: Boolean get() = destHomeMode == DestinationMode.INCLUDE && destCheckEnabled

    /**
     * The include rule actually checks something: include mode with at least one word. The raw switch stayed on and
     * hidden when an older page flipped the chip to «exclude», or with no words: it added an always-true check, so
     * under «or» every offer passed, one under the minimum fare included (ui review #25, 2026-11-20).
     */
    val includeActive: Boolean get() = includeOn && destKeywords.split(*DecisionEngine.LIST_SEPARATORS).any { it.isNotBlank() }

    /**
     * A condition that can turn an offer down is on, so turbo's instant tap (before any read) is off. The reference
     * engine `areAnyFiltersActive` counts the price and time checks, the include rule, the smart destination and
     * offers without a destination refused. Sabbaq counts every condition its decision applies (avoided words, zones,
     * payment, rating, wait and save): the blind tap accepted what the driver had excluded. The engine policy's
     * `turboWaitsForEveryCondition = false` is the reference's list.
     */
    /** The avoid ranges, parsed once per configuration (a delegated property is not serialized). */
    val avoidBands: List<AvoidBand> by lazy { AvoidanceBands.parse(avoidBandsJson) }

    /** The pickup distance condition (audit 32-04): on with the time card's switch and a limit. */
    val pickupKmOn: Boolean get() = timeEnabled && maxPickupKm > 0.0
    /** The destination distance limit in force: switched on with a limit. */
    val destDistanceOn: Boolean get() = destMaxKmEnabled && destMaxKm > 0.0

    val anyFilterActive: Boolean get() {
        // The include rule when it checks something (includeActive): a hidden or wordless switch turned turbo's instant
        // tap and the fast read off for nothing (audit M-8).
        val reference = priceFilterOn || timeFilterOn || includeActive || !snipingNoDest || (smartDestActive && smartDestLat != 0.0)
        if (reference || !policy.decision.turboWaitsForEveryCondition) return reference
        return excludeOn || zoneStageOn || paymentFilterMode != PaymentMode.ALL || pickupKmOn || profitOn ||
            AvoidanceBands.active(avoidBands, app.sabbaq.core.Platform.nowMs()).isNotEmpty() ||
            (ratingFilterEnabled && minRating > 0.0) || waitSaveFilterMode == WaitSaveMode.EXCLUDE
    }

    /** Turbo can tap blind: it is on and a point is saved (the shared one or one calibrated on a ride app). */
    val hasBlindCoords: Boolean get() = turboModeEnabled && ((clickX != null && clickY != null) || turboPoints.values.any { usablePoint(it) })

    /** The point turbo taps for [provider]'s offers: the one calibrated on that app, else the shared one, else none. */
    fun turboPoint(provider: String): Pair<Int, Int>? =
        turboPoints[provider.lowercase()]?.takeIf { usablePoint(it) }?.let { it[0] to it[1] }
            ?: if (clickX != null && clickY != null) clickX to clickY else null

    private fun usablePoint(p: List<Int>): Boolean = p.size == 2 && p[0] >= 0 && p[1] >= 0

    /** The instant (before any read) turbo tap of `handleJeenyEvent`. */
    val instantTurbo: Boolean get() = hasBlindCoords && !anyFilterActive

    /** `Pk.execute(config)`: destination rules need the whole tree, never the subtree or view-id shortcut. */
    val needsFullTree: Boolean get() = includeActive || excludeOn || zoneStageOn || paymentFilterMode != PaymentMode.ALL

    /** A rule that needs the offer's destination: keywords, zones or the smart destination. */
    val destinationMatters: Boolean get() = includeActive || excludeOn || zoneStageOn

    /** Any geographic rule is switched on, so the decision takes the full path (b9 fast-path guard). */
    val zoneStageOn: Boolean get() = smartDestActive || destZonesEnabled || destExcludeZonesEnabled || sharedZonesOn || destDistanceOn

    /** The administration's shared zones apply: the driver's government switch is on and not opted out. */
    val sharedZonesOn: Boolean get() = governmentZonesEnabled && !globalDestExcludeOptOut

    /** The reader records map markers for the direction check (`Pk`: bearing on and some zone list in use). */
    val markersWanted: Boolean get() = destZonesBearingEnabled && (destZonesEnabled ||
        (destExcludeZonesEnabled && destExcludeZonesJson.length > 2) || (sharedZonesOn && globalDestExcludeZonesJson.length > 2))

    /** Compiled once per change of the extra words or the policy: a reader is made for every frame. */
    fun lexicon(): JeenyLexicon {
        val key = LexiconCache.Key(acceptKeywordsExtra, timeKeywordsExtra, currencyKeywordsExtra, noiseKeywordsExtra, policy)
        LexiconCache.entries.firstOrNull { it.key == key }?.let { e ->
            e.hits++
            return e.lexicon
        }
        val lex = JeenyLexicon(acceptKeywordsExtra, timeKeywordsExtra, currencyKeywordsExtra, noiseKeywordsExtra, policy)
        LexiconCache.entries = LexiconCache.keep(listOf(LexiconCache.Entry(key, lex)) + LexiconCache.entries)
        return lex
    }
}

/**
 * The last compiled lexicons and what they were compiled from, newest first. A few, not one: a shadow check or a warm-up
 * with other words evicted the live lexicon, and the next offer compiled its patterns again (audit A1-20). The list is
 * replaced whole, never changed in place, so a reader on another thread sees one list or the next.
 */
private object LexiconCache {
    // A shadow check tries up to ten words, each its own lexicon: with four kept, the live one was evicted and the next
    // offer compiled its patterns again (audit I-2).
    const val SIZE = 16
    data class Key(val accept: String, val time: String, val currency: String, val noise: String, val policy: EnginePolicy)
    class Entry(val key: Key, val lexicon: JeenyLexicon) { var hits = 0 }
    @app.sabbaq.core.Shared var entries: List<Entry> = emptyList()

    /**
     * Over [SIZE], the oldest lexicon used once goes first: a shadow check's 30 one-word lexicons (ShadowCheck.falseOffers)
     * each read one screen and filled the cache, evicting the live one the next offer needed (Gemini 279 #53).
     */
    fun keep(all: List<Entry>): List<Entry> {
        if (all.size <= SIZE) return all
        // Never the newest, just compiled for the frame in hand: with every other entry used, it was the one dropped.
        val older = all.drop(1)
        val drop = older.lastOrNull { it.hits == 0 } ?: older.last()
        return keep(all.filter { it !== drop })
    }
}
