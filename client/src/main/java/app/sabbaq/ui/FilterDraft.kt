package app.sabbaq.ui

import app.sabbaq.LocaleManager
import app.sabbaq.core.engine.DestinationMode
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.LogicMode
import app.sabbaq.core.engine.PaymentMode
import app.sabbaq.core.engine.TargetApp
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.core.engine.WaitSaveMode
import kotlinx.serialization.Serializable

/**
 * What the driver is typing on the conditions page: the reference engine's settings as text fields
 * (reference engine notes). An empty limit means "no limit" (0), exactly
 * like the reference engine, so a fresh install accepts every offer until the driver sets one.
 */
@Serializable
data class FilterDraft(
    val priceEnabled: Boolean = false,
    val minPrice: String = "",
    val maxPrice: String = "",
    val timeEnabled: Boolean = false,
    val minTime: String = "",
    val maxTime: String = "",
    val logicOr: Boolean = false,
    val destCheckEnabled: Boolean = false,
    val destKeywords: String = "",
    val destIncludeRejectOnUnknown: Boolean = false,
    val destExcludeEnabled: Boolean = false,
    val destExcludeKeywords: String = "",
    val destExcludeRejectOnUnknown: Boolean = false,
    val excludeMode: Boolean = false,
    val snipingNoDest: Boolean = true,
    val bypassTimeEnabled: Boolean = false,
    val bypassTimePrice: String = "",
    val bypassTimeMaxMinutes: String = "",
    val maxPickupKm: String = "",
    val destMaxKmEnabled: Boolean = false,
    val destMaxKm: String = "",
    val destMaxKmFare: String = "",
    val profitOn: Boolean = false,
    val autoDecline: Boolean = false,
    val minFarePerKm: String = "",
    val minFarePerMinute: String = "",
    val minHourlyRate: String = "",
    val profitCommissionPercent: String = "",
    /** «إنقاذ الرحلات عالية العائد» (Gemini 279 #269): the net hourly yield past which fare and time step aside. */
    val highYieldHourly: String = "",
    val targetApp: TargetApp = TargetApp.JEENY,
    val turboEnabled: Boolean = false,
    val stealthGestures: Boolean = false,
    val autoOpenMaps: Boolean = false,
    val bringRideAppToFront: Boolean = false,
    val tripMode: Boolean = false,
    val tripRearm: Boolean = false,
    val clickX: String = "",
    val clickY: String = "",
    val ratingEnabled: Boolean = false,
    val minRating: String = "",
    val ratingRejectOnUnknown: Boolean = false,
    val excludeWaitSave: Boolean = false,
    val paymentMode: PaymentMode = PaymentMode.ALL,
    val paymentRejectOnUnknown: Boolean = false,
    val smartDelayEnabled: Boolean = false,
    val smartDelayMin: String = "",
    val smartDelayMax: String = "",
    val zonesEnabled: Boolean = false,
    val zonesJson: String = "[]",
    val zonesRejectOnUnknown: Boolean = false,
    val zonesOnTheWay: Boolean = false,
    val excludeZonesEnabled: Boolean = false,
    val excludeZonesJson: String = "[]",
    val excludeZonesRejectOnUnknown: Boolean = false,
    /** The driver switched the administration’s shared exclude zones off for themselves. */
    val globalZonesOptOut: Boolean = false,
    /** «المناطق الحكومية»: the administration's shared zones, off until the driver switches them on (owner, 2026-11-09). */
    val governmentZones: Boolean = false,
    /** The administration's default zones the driver switched off one by one. */
    val globalZonesOffJson: String = "[]",
    /** The ready places switched on one by one (owner, 2026-11-11: each is off until the driver turns it on). */
    val globalZonesOnJson: String = "[]",
    val smartDestActive: Boolean = false,
    val smartDestLat: Double = 0.0,
    val smartDestLng: Double = 0.0,
    val smartDestAngle: String = "45",
    /** Fine zone settings; blank means the engine default shown as the hint. */
    val zonesBearingEnabled: Boolean = true,
    val zonesBearingMargin: String = "25",
    val travelAngleTol: String = "20",
    val travelOvershootKm: String = "2",
    val corridorHalfWidthKm: String = "1.5",
    val excludeProximityKm: String = "60",
) {
    /** Entering a limit is the driver switching its condition on; nothing is on by itself (owner, 2026-10-30). */
    fun withPriceLimits(min: String = minPrice, max: String = maxPrice): FilterDraft =
        copy(minPrice = min, maxPrice = max, priceEnabled = priceEnabled || min.isNotBlank() || max.isNotBlank())

    fun withTimeLimits(min: String = minTime, max: String = maxTime): FilterDraft =
        copy(minTime = min, maxTime = max, timeEnabled = timeEnabled || min.isNotBlank() || max.isNotBlank())

    val homeSet: Boolean get() = !(smartDestLat == 0.0 && smartDestLng == 0.0)

    /**
     * The include/exclude chips share one visible switch: the switch moves with the mode, so the other mode's flag is
     * never left on out of sight. A hidden include flag in exclude mode added an always-true destination check, and
     * under OR every offer passed, even one below the driver's minimum price.
     */
    fun withDestinationMode(exclude: Boolean): FilterDraft = when {
        exclude == excludeMode -> this
        exclude -> copy(excludeMode = true, destExcludeEnabled = destCheckEnabled || destExcludeEnabled, destCheckEnabled = false)
        else -> copy(excludeMode = false, destCheckEnabled = destExcludeEnabled || destCheckEnabled, destExcludeEnabled = false)
    }

    /** [base] supplies the fields this page does not edit (extra keyword lists, zones, smart destination). */
    fun validate(base: EngineConfig = EngineConfig()): DraftValidation {
        val errors = linkedMapOf<String, String>()
        val minP = decimal("minPrice", minPrice, errors)
        val maxP = decimal("maxPrice", maxPrice, errors)
        val minT = whole("minTime", minTime, errors)
        val maxT = whole("maxTime", maxTime, errors)
        val bypass = decimal("bypassTimePrice", bypassTimePrice, errors)
        val bypassMax = whole("bypassTimeMaxMinutes", bypassTimeMaxMinutes, errors)
        val pickupKm = decimal("maxPickupKm", maxPickupKm, errors)
        if (pickupKm != null && pickupKm > 500.0) errors["maxPickupKm"] = invalid()
        val destKm = decimal("destMaxKm", destMaxKm, errors)
        if (destMaxKmEnabled && (destKm == null || destKm <= 0.0 || destKm > 100.0)) errors["destMaxKm"] = invalid()
        val destKmFare = decimal("destMaxKmFare", destMaxKmFare, errors)
        val perKm = decimal("minFarePerKm", minFarePerKm, errors)
        val perMin = decimal("minFarePerMinute", minFarePerMinute, errors)
        val hourly = decimal("minHourlyRate", minHourlyRate, errors)
        val rescue = decimal("highYieldHourly", highYieldHourly, errors)
        val commission = decimal("profitCommissionPercent", profitCommissionPercent, errors)
        if (commission != null && commission > 50.0) errors["profitCommissionPercent"] = invalid()
        val dMin = whole("smartDelayMin", smartDelayMin, errors)
        val dMax = whole("smartDelayMax", smartDelayMax, errors)
        val rating = decimal("minRating", minRating, errors)
        val angle = whole("smartDestAngle", smartDestAngle, errors)
        if (smartDestActive && (angle == null || angle !in 1..180)) errors["smartDestAngle"] = invalid()
        val bearingMargin = ranged("zonesBearingMargin", zonesBearingMargin, 25.0, 5.0, 90.0, errors)
        val angleTol = ranged("travelAngleTol", travelAngleTol, 20.0, 5.0, 90.0, errors)
        val overshoot = ranged("travelOvershootKm", travelOvershootKm, 2.0, 0.5, 20.0, errors)
        val corridor = ranged("corridorHalfWidthKm", corridorHalfWidthKm, 1.5, 0.2, 10.0, errors)
        val proximity = ranged("excludeProximityKm", excludeProximityKm, 60.0, 5.0, 300.0, errors)
        if (smartDestActive && !homeSet) errors["smartDest"] = needHome()
        if (zonesEnabled && !ZoneGeo.hasDrawn(zonesJson)) errors["zones"] = needZone()
        if (excludeZonesEnabled && !ZoneGeo.hasDrawn(excludeZonesJson)) errors["excludeZones"] = needZone()
        val cx = whole("clickX", clickX, errors)
        val cy = whole("clickY", clickY, errors)
        // A point calibrated on a ride app (audit 31-03) is a point too.
        if (turboEnabled && (cx == null || cy == null) && base.turboPoints.isEmpty()) { errors["clickX"] = needPoint(); errors["clickY"] = needPoint() }
        if (boltWatched && rating != null && rating > 5.0) errors["minRating"] = invalid()
        if (bypassTimeEnabled && (bypass == null || bypass <= 0.0)) errors["bypassTimePrice"] = invalid()
        if (minP != null && maxP != null && maxP > 0 && minP > maxP) { errors["minPrice"] = rangeError(); errors["maxPrice"] = rangeError() }
        if (minT != null && maxT != null && maxT > 0 && minT > maxT) { errors["minTime"] = rangeError(); errors["maxTime"] = rangeError() }
        if (dMin != null && dMax != null && dMin > dMax) { errors["smartDelayMin"] = rangeError(); errors["smartDelayMax"] = rangeError() }
        if (errors.isNotEmpty()) return DraftValidation(null, errors)
        return DraftValidation(base.copy(
            minPrice = minP ?: 0.0, maxPrice = maxP ?: 0.0, minTime = minT ?: 0, maxTime = maxT ?: 0,
            priceEnabled = priceEnabled, timeEnabled = timeEnabled,
            logicMode = if (logicOr) LogicMode.OR else LogicMode.AND,
            // The include switch counts only in include mode (see withDestinationMode).
            destCheckEnabled = destCheckEnabled && !excludeMode, destKeywords = destKeywords.trim(),
            destHomeMode = if (excludeMode) DestinationMode.EXCLUDE else DestinationMode.INCLUDE,
            destExcludeEnabled = destExcludeEnabled, destExcludeKeywords = destExcludeKeywords.trim(),
            destIncludeRejectOnUnknown = destIncludeRejectOnUnknown, destExcludeRejectOnUnknown = destExcludeRejectOnUnknown,
            snipingNoDest = snipingNoDest,
            bypassTimeEnabled = bypassTimeEnabled, bypassTimePrice = bypass ?: 0.0,
            bypassTimeMaxMinutes = bypassMax ?: 0, maxPickupKm = pickupKm ?: 0.0,
            destMaxKmEnabled = destMaxKmEnabled, destMaxKm = destKm ?: 0.0, destMaxKmFareOverride = destKmFare ?: 0.0,
            autoDeclineRejected = autoDecline,
            profitOn = profitOn, minFarePerKm = perKm ?: 0.0, minFarePerMinute = perMin ?: 0.0, minHourlyRate = hourly ?: 0.0,
            profitCommissionPercent = commission ?: 0.0, highYieldRescueHourly = rescue ?: 0.0,
            paymentFilterMode = if (boltWatched) paymentMode else PaymentMode.ALL,
            paymentRejectOnUnknown = boltWatched && paymentRejectOnUnknown,
            ratingFilterEnabled = boltWatched && ratingEnabled, minRating = if (boltWatched) rating ?: 0.0 else 0.0,
            ratingRejectOnUnknown = boltWatched && ratingRejectOnUnknown,
            waitSaveFilterMode = if (boltWatched && excludeWaitSave) WaitSaveMode.EXCLUDE else WaitSaveMode.OFF,
            targetApp = targetApp,
            turboModeEnabled = turboEnabled, clickX = cx, clickY = cy, stealthGesturesEnabled = stealthGestures, autoOpenMaps = autoOpenMaps, bringRideAppToFront = bringRideAppToFront, tripModeEnabled = tripModeFits && tripMode, tripRearm = tripModeFits && tripMode && tripRearm,
            smartDelayEnabled = smartDelayEnabled, smartDelayMinMs = dMin ?: 0, smartDelayMaxMs = dMax ?: 0,
            destZonesEnabled = zonesEnabled, destZonesJson = zonesJson, destZonesRejectOnUnknown = zonesRejectOnUnknown,
            destZonesOnTheWayEnabled = zonesOnTheWay,
            destExcludeZonesEnabled = excludeZonesEnabled, destExcludeZonesJson = excludeZonesJson,
            destExcludeZonesRejectOnUnknown = excludeZonesRejectOnUnknown, globalDestExcludeOptOut = globalZonesOptOut,
            // On while at least one ready place is switched on (owner, 2026-11-11: each place is off until turned on).
            governmentZonesEnabled = app.sabbaq.core.engine.zones.SharedZones.parseOff(globalZonesOnJson).isNotEmpty(),
            globalDestExcludeOffJson = globalZonesOffJson, globalDestExcludeOnJson = globalZonesOnJson,
            smartDestActive = smartDestActive, smartDestLat = smartDestLat, smartDestLng = smartDestLng,
            smartDestAngle = (angle ?: 45).toDouble(),
            destZonesBearingEnabled = zonesBearingEnabled, destZonesBearingMarginDeg = bearingMargin,
            travelAngleTolDeg = angleTol, travelOvershootKm = overshoot, corridorHalfWidthKm = corridor,
            destExcludeProximityMaxKm = proximity,
        ), errors)
    }

    fun isDirtyComparedTo(saved: EngineConfig): Boolean = validate(saved).config?.let { it != saved } ?: true

    /** How many conditions are switched on, for the dashboard summary. */
    /** Bolt is watched: the only app whose offer card names the payment, the rider's rating and «wait and save». */
    val boltWatched: Boolean get() = targetApp == TargetApp.BOLT || targetApp == TargetApp.BOTH

    /** Trip mode switches Jeeny and Petra off for each other: it has nothing to do on the Bolt tab. */
    val tripModeFits: Boolean get() = targetApp != TargetApp.BOLT

    fun activeCount(): Int = listOf(
        // A limit counts when it is a limit: «0» is none, as the engine and the saved settings read it (audit A5-08).
        priceEnabled && (positive(minPrice) || positive(maxPrice)),
        timeEnabled && (positive(minTime) || positive(maxTime) || positive(maxPickupKm)),
        destCheckEnabled && !excludeMode && destKeywords.isNotBlank(),
        destExcludeEnabled && excludeMode && destExcludeKeywords.isNotBlank(),
        bypassTimeEnabled,
        boltWatched && paymentMode != PaymentMode.ALL,
        // «0» is no rating floor, as for the fare and the time (audit 04 5.5).
        boltWatched && ratingEnabled && positive(minRating),
        boltWatched && excludeWaitSave,
        boltWatched && profitOn && (positive(minFarePerKm) || positive(minFarePerMinute) || positive(minHourlyRate)),
        zonesEnabled,
        excludeZonesEnabled,
        smartDestActive,
        destMaxKmEnabled && positive(destMaxKm),
        // A ready place switched on is a condition too: a driver with only those could not start (audit A5-08).
        app.sabbaq.core.engine.zones.SharedZones.parseOff(globalZonesOnJson).isNotEmpty(),
    ).count { it }

    private fun positive(raw: String): Boolean =
        raw.isNotBlank() && (app.sabbaq.core.Text.parseNumber(app.sabbaq.core.Text.normalize(raw))?.toDouble() ?: 0.0) > 0.0

    companion object {
        /**
         * «ابدأ» needs at least one condition the driver set (owner: the setup guide's
         * conditions step became a requirement of starting). Nothing is on at first install, so
         * a new driver is taken to the conditions before monitoring can accept anything.
         */
        fun canStartWith(c: EngineConfig): Boolean = from(c).activeCount() > 0

        /** Conditions saved by older versions with the include switch left on, hidden, in exclude mode; it is cleared. */
        fun withoutHiddenInclude(c: EngineConfig): EngineConfig =
            if (c.destHomeMode == DestinationMode.EXCLUDE && c.destCheckEnabled) c.copy(destCheckEnabled = false) else c

        fun from(c: EngineConfig) = FilterDraft(
            priceEnabled = c.priceEnabled, minPrice = number(c.minPrice), maxPrice = number(c.maxPrice),
            timeEnabled = c.timeEnabled, minTime = whole(c.minTime), maxTime = whole(c.maxTime),
            logicOr = c.logicMode == LogicMode.OR,
            destCheckEnabled = c.destCheckEnabled, destKeywords = c.destKeywords,
            destIncludeRejectOnUnknown = c.destIncludeRejectOnUnknown,
            destExcludeEnabled = c.destExcludeEnabled, destExcludeKeywords = c.destExcludeKeywords,
            destExcludeRejectOnUnknown = c.destExcludeRejectOnUnknown,
            excludeMode = c.destHomeMode == DestinationMode.EXCLUDE, snipingNoDest = c.snipingNoDest,
            bypassTimeEnabled = c.bypassTimeEnabled, bypassTimePrice = number(c.bypassTimePrice),
            bypassTimeMaxMinutes = whole(c.bypassTimeMaxMinutes), maxPickupKm = number(c.maxPickupKm),
            destMaxKmEnabled = c.destMaxKmEnabled, destMaxKm = number(c.destMaxKm), destMaxKmFare = number(c.destMaxKmFareOverride),
            autoDecline = c.autoDeclineRejected,
            profitOn = c.profitOn, minFarePerKm = number(c.minFarePerKm), minFarePerMinute = number(c.minFarePerMinute),
            minHourlyRate = number(c.minHourlyRate), profitCommissionPercent = number(c.profitCommissionPercent),
            highYieldHourly = number(c.highYieldRescueHourly),
            paymentMode = c.paymentFilterMode, paymentRejectOnUnknown = c.paymentRejectOnUnknown,
            targetApp = c.targetApp, turboEnabled = c.turboModeEnabled, stealthGestures = c.stealthGesturesEnabled, autoOpenMaps = c.autoOpenMaps, bringRideAppToFront = c.bringRideAppToFront, tripMode = c.tripModeEnabled, tripRearm = c.tripRearm,
            clickX = c.clickX?.toString().orEmpty(), clickY = c.clickY?.toString().orEmpty(),
            ratingEnabled = c.ratingFilterEnabled,
            minRating = if (c.minRating <= 0.0) "" else c.minRating.toString(),
            ratingRejectOnUnknown = c.ratingRejectOnUnknown, excludeWaitSave = c.waitSaveFilterMode == WaitSaveMode.EXCLUDE,
            smartDelayEnabled = c.smartDelayEnabled, smartDelayMin = whole(c.smartDelayMinMs), smartDelayMax = whole(c.smartDelayMaxMs),
            zonesEnabled = c.destZonesEnabled, zonesJson = c.destZonesJson, zonesRejectOnUnknown = c.destZonesRejectOnUnknown,
            zonesOnTheWay = c.destZonesOnTheWayEnabled, excludeZonesEnabled = c.destExcludeZonesEnabled,
            excludeZonesJson = c.destExcludeZonesJson, excludeZonesRejectOnUnknown = c.destExcludeZonesRejectOnUnknown,
            globalZonesOptOut = c.globalDestExcludeOptOut, governmentZones = c.governmentZonesEnabled, globalZonesOffJson = c.globalDestExcludeOffJson, globalZonesOnJson = c.globalDestExcludeOnJson,
            smartDestActive = c.smartDestActive, smartDestLat = c.smartDestLat, smartDestLng = c.smartDestLng,
            smartDestAngle = c.smartDestAngle.toInt().toString(),
            zonesBearingEnabled = c.destZonesBearingEnabled, zonesBearingMargin = plain(c.destZonesBearingMarginDeg),
            travelAngleTol = plain(c.travelAngleTolDeg), travelOvershootKm = plain(c.travelOvershootKm),
            corridorHalfWidthKm = plain(c.corridorHalfWidthKm), excludeProximityKm = plain(c.destExcludeProximityMaxKm),
        )

        private fun number(v: Double): String = if (v <= 0.0) "" else if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        private fun whole(v: Int): String = if (v <= 0) "" else v.toString()
        private fun needHome() = if (LocaleManager.isArabic()) "حدد نقطة الوجهة على الخريطة." else "Set the destination point on the map."
        private fun needZone() = if (LocaleManager.isArabic()) "ارسم منطقة واحدة على الأقل على الخريطة." else "Draw at least one zone on the map."
        private fun rangeError() = if (LocaleManager.isArabic()) "يجب ألا يتجاوز الحد الأدنى الحد الأقصى." else "The minimum must not exceed the maximum."
        private fun needPoint() = if (LocaleManager.isArabic()) "حدد موضع زر القبول أولًا." else "Set the accept button position first."
        /** 25.0 -> "25", 1.5 -> "1.5". */
        private fun plain(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()

        /** Blank means [default]; otherwise a number inside [min]..[max]. */
        private fun ranged(field: String, raw: String, default: Double, min: Double, max: Double, errors: MutableMap<String, String>): Double {
            if (raw.isBlank()) return default
            val v = decimal(field, raw, errors) ?: return default
            if (v < min || v > max) {
                errors[field] = if (LocaleManager.isArabic()) "اختر قيمة بين ${plain(min)} و${plain(max)}." else "Choose a value between ${plain(min)} and ${plain(max)}."
                return default
            }
            return v
        }

        private fun invalid() = if (LocaleManager.isArabic()) "اكتب رقمًا صحيحًا موجبًا أو اتركه فارغًا." else "Enter a positive number or leave it empty."

        private fun latin(raw: String): String = app.sabbaq.core.engine.JeenyLexicon.latinDigits(raw.trim()).replace('٫', '.')

        private fun decimal(field: String, raw: String, errors: MutableMap<String, String>): Double? {
            if (raw.isBlank()) return null
            // As the stepper reads it (ProStepper): «1,500» is fifteen hundred, «3,5» three and a half; it was saved as 1.5.
            val v = app.sabbaq.core.Text.parseNumber(app.sabbaq.core.Text.normalize(raw))?.toDouble()
            if (v == null || v < 0 || v.isNaN() || v.isInfinite() || v > 100_000) { errors[field] = invalid(); return null }
            return v
        }

        private fun whole(field: String, raw: String, errors: MutableMap<String, String>): Int? {
            if (raw.isBlank()) return null
            val v = latin(raw).toIntOrNull()
            if (v == null || v < 0 || v > 100_000) { errors[field] = invalid(); return null }
            return v
        }
    }
}

data class DraftValidation(val config: EngineConfig?, val errors: Map<String, String>) {
    val isValid: Boolean get() = config != null
}
