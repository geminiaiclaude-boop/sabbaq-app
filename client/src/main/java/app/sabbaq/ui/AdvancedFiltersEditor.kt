package app.sabbaq.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.core.engine.PaymentMode
import app.sabbaq.core.engine.TargetApp
import app.sabbaq.ui.theme.LocalReducedMotion
import app.sabbaq.ui.theme.SabbaqMotion

/**
 * «طلبات تناسبك»: the reference engine's conditions (engine notes) in Sabbaq's own condition cards.
 * An empty limit is "no limit", so with nothing set every offer is accepted, as in the reference engine.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdvancedFiltersEditor(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Grouped by the question the driver asks: which app, how much and how far, where to, how
        // paid, then what only experienced drivers touch.
        // The ride app is one card that names itself; a group heading over it would only repeat it.
        TargetAppCondition(draft, onDraftChange)

        ConditionGroupHeader(stringResource(R.string.afe_group_fare_time))
        FareRangeCondition(draft, errors, onDraftChange)
        PickupTimeCondition(draft, errors, onDraftChange)
        HighFareOverrideCondition(draft, errors, onDraftChange)

        ConditionGroupHeader(stringResource(R.string.afe_group_destination))
        DestinationCondition(draft, onDraftChange)
        NoDestinationCondition(draft, onDraftChange)
        DestinationDistanceCondition(draft, errors, onDraftChange)

        // The ride-app tab above decides the conditions under it (owner 2026-11-24): payment, rating and «wait and
        // save» are on Bolt's card only, so the Jeeny and Petra tabs never offer them; «All» shows them named «(بولت)».
        if (draft.boltWatched) {
            ConditionGroupHeader(stringResource(R.string.afe_group_payment))
            PaymentCondition(draft, onDraftChange)
            BoltOnlyConditions(draft, errors, onDraftChange)
            ProfitCondition(draft, errors, onDraftChange)
        }

        ConditionGroupHeader(stringResource(R.string.afe_group_advanced))
        FilterGroup(
            title = stringResource(R.string.afe_combo_title),
            subtitle = stringResource(R.string.afe_combo_sub),
            filledCount = 1,
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SabbaqChip(
                    selected = !draft.logicOr,
                    onClick = { onDraftChange(draft.copy(logicOr = false)) },
                    label = { Text(stringResource(R.string.afe_combo_all), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("logic-and"),
                )
                SabbaqChip(
                    selected = draft.logicOr,
                    onClick = { onDraftChange(draft.copy(logicOr = true)) },
                    label = { Text(stringResource(R.string.afe_combo_any), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("logic-or"),
                )
            }
            RuleLogicBanner(draft)
        }
        CityStarterCard(draft, onDraftChange)
        AvoidBandsCard()
        AutoDeclineCondition(draft, onDraftChange)
        ShiftScheduleCard()
        ProfileShareRow()
        SpeedModeRow(draft, onDraftChange)
        SmartDelayCondition(draft, errors, onDraftChange)
        TurboCondition(draft, errors, onDraftChange)
        AcceptPointCard(draft, errors, onDraftChange)
        StealthGesturesCondition(draft, onDraftChange)
        AutoOpenMapsCondition(draft, onDraftChange)
        if (draft.targetApp == app.sabbaq.core.engine.TargetApp.JEENY || draft.targetApp == app.sabbaq.core.engine.TargetApp.BOTH) {
            BringRideAppCondition(draft, onDraftChange)
        }
        if (draft.tripModeFits) TripModeCondition(draft, onDraftChange)
    }
}

/** A group's name on «طلبات تناسبك»: smaller than the page title, in the brand colour. */
@Composable
private fun ConditionGroupHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp).semantics { heading() },
    )
}

/**
 * The quick conditions, shared by «طلبات تناسبك» (framed cards) and the «شروط القيادة» card on
 * «حالة العمل» (unframed rows, [keyPrefix] "quick-"): one implementation for both.
 */
@Composable
internal fun FareRangeCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    ProConditionCard(
        title = stringResource(R.string.afe_fare_range),
        // On «شروط القيادة» a plain one-liner of what Sabbaq does with it (owner, 2026-11-10).
        subtitle = stringResource(if (framed) R.string.afe_fare_range_sub else R.string.qc_hint_fare),
        enabled = draft.priceEnabled,
        testKey = keyPrefix + "fare-range",
        framed = framed,
        onEnabledChange = { onDraftChange(draft.copy(priceEnabled = it)) },
        // A limit typed switches the fare on (FilterDraft.withPriceLimits).
        editPolicy = OptionEditPolicy.EDIT_TURNS_ON,
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.afe_min_fare), draft.minPrice, "", "1", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.withPriceLimits(min = it)) }, testKey = keyPrefix + "min-fare",
            modifier = Modifier.weight(1f), error = errors["minPrice"], dimmed = dimmed,
        )
        CompactStepperValue(
            stringResource(R.string.afe_max_fare), draft.maxPrice, "", "1", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.withPriceLimits(max = it)) }, testKey = keyPrefix + "max-fare",
            modifier = Modifier.weight(1f), error = errors["maxPrice"], dimmed = dimmed,
        )
    }
}

@Composable
internal fun PickupTimeCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    ProConditionCard(
        title = stringResource(R.string.afe_pickup_time_title),
        subtitle = if (framed) stringResource(R.string.afe_pickup_time_sub) else null,
        enabled = draft.timeEnabled,
        testKey = keyPrefix + "pickup-time",
        framed = framed,
        onEnabledChange = { onDraftChange(draft.copy(timeEnabled = it)) },
        // A limit typed switches the pickup time on (FilterDraft.withTimeLimits, and the distance's own copy).
        editPolicy = OptionEditPolicy.EDIT_TURNS_ON,
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.afe_min_time), draft.minTime, stringResource(R.string.ss_unit_min), "1", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.withTimeLimits(min = it)) }, testKey = keyPrefix + "min-pickup-minutes",
            modifier = Modifier.weight(1f), error = errors["minTime"], dimmed = dimmed,
        )
        CompactStepperValue(
            stringResource(R.string.afe_max_time), draft.maxTime, stringResource(R.string.ss_unit_min), "1", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.withTimeLimits(max = it)) }, testKey = keyPrefix + "max-pickup-minutes",
            modifier = Modifier.weight(1f), error = errors["maxTime"], dimmed = dimmed,
        )
        // The distance the card prints beside the minutes (audit 32-04); a card without it is never refused by it.
        CompactStepperValue(
            stringResource(R.string.afe_max_pickup_km), draft.maxPickupKm, stringResource(R.string.unit_km), "0.5", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.copy(maxPickupKm = it, timeEnabled = draft.timeEnabled || it.isNotBlank())) }, testKey = keyPrefix + "max-pickup-km",
            modifier = Modifier.weight(1f), error = errors["maxPickupKm"], dimmed = dimmed,
        )
    }
}

@Composable
internal fun HighFareOverrideCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    var showHelp by rememberSaveable(keyPrefix) { mutableStateOf(false) }
    ProConditionCard(
        title = stringResource(R.string.afe_highfare_title),
        subtitle = stringResource(if (framed) R.string.afe_highfare_sub else R.string.qc_hint_highfare),
        enabled = draft.bypassTimeEnabled,
        testKey = keyPrefix + "high-fare-override",
        framed = framed,
        headerAction = {
            // The standard 48dp target (audit 04 7.8): 28 was hard to hit with one hand while driving.
            IconButton(onClick = { showHelp = true }) {
                Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.afe_highfare_help_cd), modifier = Modifier.size(16.dp))
            }
        },
        onEnabledChange = { enabled ->
            onDraftChange(draft.copy(bypassTimeEnabled = enabled, bypassTimePrice = if (enabled) draft.bypassTimePrice.ifBlank { "35" } else draft.bypassTimePrice))
        },
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.afe_highfare_from), draft.bypassTimePrice, "", "1", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.copy(bypassTimePrice = it)) }, testKey = keyPrefix + "high-fare-amount",
            modifier = Modifier.weight(1f), error = errors["bypassTimePrice"], dimmed = dimmed,
        )
        CompactStepperValue(
            stringResource(R.string.afe_highfare_max_min), draft.bypassTimeMaxMinutes, stringResource(R.string.ss_unit_min), "1", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.copy(bypassTimeMaxMinutes = it)) }, testKey = keyPrefix + "high-fare-max-minutes",
            modifier = Modifier.weight(1f), error = errors["bypassTimeMaxMinutes"], dimmed = dimmed,
        )
    }
    if (showHelp) HighFareOverrideHelp { showHelp = false }
}

@Composable
internal fun HighFareOverrideHelp(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.afe_highfare_title)) },
        text = { Text(stringResource(R.string.afe_highfare_body)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.afe_understood)) } },
    )
}

/** Destination words: only orders going there (include) or never there (exclude), as in the reference engine. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DestinationCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    val include = !draft.excludeMode
    val on = if (include) draft.destCheckEnabled else draft.destExcludeEnabled
    ProConditionCard(
        title = stringResource(R.string.afe_dest_title),
        subtitle = stringResource(R.string.afe_dest_sub),
        enabled = on,
        testKey = "destination-words",
        onEnabledChange = { enabled ->
            onDraftChange(if (include) draft.copy(destCheckEnabled = enabled) else draft.copy(destExcludeEnabled = enabled))
        },
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SabbaqChip(
                        selected = include,
                        onClick = { onDraftChange(draft.withDestinationMode(exclude = false)) },
                        label = { Text(stringResource(R.string.afe_dest_mode_include), style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.height(32.dp).testTag("destination-include"),
                    )
                    SabbaqChip(
                        selected = !include,
                        onClick = { onDraftChange(draft.withDestinationMode(exclude = true)) },
                        label = { Text(stringResource(R.string.afe_dest_mode_exclude), style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.height(32.dp).testTag("destination-exclude"),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.afe_dest_reject_unknown), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    RiskySwitch(
                        checked = if (include) draft.destIncludeRejectOnUnknown else draft.destExcludeRejectOnUnknown,
                        onCheckedChange = {
                            onDraftChange(if (include) draft.copy(destIncludeRejectOnUnknown = it) else draft.copy(destExcludeRejectOnUnknown = it))
                        },
                        risk = Risk.REJECT_UNKNOWN, label = stringResource(R.string.afe_dest_reject_unknown),
                        modifier = Modifier.testTag("destination-reject-unknown"),
                    )
                }
            }
        },
    ) { dimmed ->
        DraftField(
            value = if (include) draft.destKeywords else draft.destExcludeKeywords,
            label = stringResource(if (include) R.string.afe_dest_include_label else R.string.afe_dest_exclude_label),
            error = null,
            keyboardType = KeyboardType.Text,
            singleLine = false,
            modifier = Modifier.weight(1f).testTag("destination-keywords"),
            enabled = !dimmed,
        ) { onDraftChange(if (include) draft.copy(destKeywords = it) else draft.copy(destExcludeKeywords = it)) }
    }
}

@Composable
internal fun NoDestinationCondition(
    draft: FilterDraft,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    ProConditionCard(
        title = stringResource(R.string.afe_no_dest_title),
        subtitle = null,
        enabled = draft.snipingNoDest,
        testKey = keyPrefix + "no-destination",
        framed = framed,
        onEnabledChange = { onDraftChange(draft.copy(snipingNoDest = it)) },
        risk = Risk.NO_DESTINATION,
    ) {
        Text(
            stringResource(R.string.afe_no_dest_on),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 2,
        )
    }
}

/**
 * The reference engine `targetApp`: which ride app Sabbaq watches (Jeeny by default). Framed on
 * «طلبات تناسبك»; unframed at the top of «شروط القيادة» on the dashboard, editing the same draft.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TargetAppCondition(
    draft: FilterDraft,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    val chips: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                TargetApp.JEENY to R.string.afe_target_jeeny, TargetApp.BOLT to R.string.afe_target_bolt,
                TargetApp.PETRA to R.string.afe_target_petra, TargetApp.BOTH to R.string.afe_target_all,
            ).forEach { (app, label) ->
                SabbaqChip(
                    selected = draft.targetApp == app,
                    onClick = { onDraftChange(draft.copy(targetApp = app)) },
                    label = { Text(stringResource(label), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.height(32.dp).testTag(keyPrefix + "target-" + app.name.lowercase()),
                )
            }
        }
    }
    if (framed) {
        FilterGroup(
            title = stringResource(R.string.afe_target_title),
            subtitle = stringResource(R.string.afe_target_sub),
            filledCount = 1,
        ) { chips() }
    } else {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.afe_target_title), style = MaterialTheme.typography.titleSmall)
            chips()
        }
    }
}

/** Rating and wait-&-save: the reference engine reads them on Bolt only. */
@Composable
internal fun BoltOnlyConditions(draft: FilterDraft, errors: Map<String, String>, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_rating_title),
        subtitle = stringResource(R.string.afe_rating_sub),
        enabled = draft.ratingEnabled,
        testKey = "rating",
        onEnabledChange = { enabled ->
            onDraftChange(draft.copy(ratingEnabled = enabled, minRating = if (enabled) draft.minRating.ifBlank { "4.5" } else draft.minRating))
        },
        footer = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.afe_rating_reject_unknown), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                RiskySwitch(checked = draft.ratingRejectOnUnknown, onCheckedChange = { onDraftChange(draft.copy(ratingRejectOnUnknown = it)) },
                    risk = Risk.REJECT_UNKNOWN, label = stringResource(R.string.afe_rating_reject_unknown),
                    modifier = Modifier.testTag("rating-reject-unknown"))
            }
        },
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.afe_rating_min), draft.minRating, "★", "0.1", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.copy(minRating = it)) }, testKey = "min-rating",
            modifier = Modifier.weight(1f), error = errors["minRating"], dimmed = dimmed, max = java.math.BigDecimal(5),
        )
    }
    ProConditionCard(
        title = stringResource(R.string.afe_waitsave_title),
        subtitle = null,
        enabled = draft.excludeWaitSave,
        testKey = "wait-save",
        onEnabledChange = { onDraftChange(draft.copy(excludeWaitSave = it)) },
    ) {
        Text(stringResource(R.string.afe_waitsave_sub), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 2)
    }
}

/**
 * The reference engine turbo: tap the saved point the instant an offer word appears, before reading it.
 * It fires only while no condition is switched on; with conditions, the point is used when the
 * accept control cannot be read. The point comes from the last confirmed tap or is typed.
 */
/** The reference engine's stealth gestures: a jittered, human-length tap (TapStyle); off by default. */
@Composable
internal fun StealthGesturesCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_stealth_title),
        subtitle = stringResource(R.string.afe_stealth_sub),
        enabled = draft.stealthGestures,
        testKey = "stealth",
        onEnabledChange = { onDraftChange(draft.copy(stealthGestures = it)) },
    ) { }
}

/**
 * A start measured from the driver's city (Gemini 279 #273, CityStarterPacks): offered only while no fare or time
 * condition is set, applied only by the driver's tap, and changed like any condition afterwards.
 */
@Composable
internal fun CityStarterCard(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    if (draft.priceEnabled || draft.timeEnabled) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val pack = androidx.compose.runtime.remember {
        app.sabbaq.core.engine.CityStarterPacks.forCity(runCatching { app.sabbaq.service.maps.MapPackStore.currentCity(context)?.id }.getOrNull())
    } ?: return
    val fare = "%.2f".format(java.util.Locale.ROOT, pack.minFare)
    ProConditionCard(
        title = stringResource(R.string.afe_city_start_title),
        subtitle = stringResource(R.string.afe_city_start_sub, fare, pack.maxPickupMinutes, pack.samples),
        enabled = false,
        testKey = "city_start",
        onEnabledChange = { on ->
            if (on) onDraftChange(draft.copy(priceEnabled = true, minPrice = pack.minFare.toString(),
                timeEnabled = true, maxTime = pack.maxPickupMinutes.toString()))
        },
    ) { }
}

/** After a confirmed ride, stops offers in the other ride app; the driver decides, and turns it back on. */
@Composable
internal fun TripModeCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_trip_mode_title),
        subtitle = stringResource(R.string.afe_trip_mode_sub),
        enabled = draft.tripMode,
        testKey = "trip_mode",
        onEnabledChange = { onDraftChange(draft.copy(tripMode = it)) },
        risk = Risk.TRIP_MODE,
    ) {
        // Back online after the trip (Gemini 279 #272): the driver's choice, off by default.
        if (draft.tripMode) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.afe_trip_rearm), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            RiskySwitch(checked = draft.tripRearm, onCheckedChange = { onDraftChange(draft.copy(tripRearm = it)) },
                risk = Risk.TRIP_REARM, label = stringResource(R.string.afe_trip_rearm), modifier = Modifier.testTag("trip-rearm"))
        }
    }
}

/** Opens Jeeny's offer screen from its notification while another app is in front (audit 31-05); off by default. */
@Composable
internal fun BringRideAppCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_bring_front_title),
        subtitle = stringResource(R.string.afe_bring_front_sub),
        enabled = draft.bringRideAppToFront,
        testKey = "bring_front",
        onEnabledChange = { onDraftChange(draft.copy(bringRideAppToFront = it)) },
    ) { }
}

/** Opens the map once a ride is confirmed; off by default. */
@Composable
internal fun AutoOpenMapsCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_auto_maps_title),
        subtitle = stringResource(R.string.afe_auto_maps_sub),
        enabled = draft.autoOpenMaps,
        testKey = "auto_maps",
        onEnabledChange = { onDraftChange(draft.copy(autoOpenMaps = it)) },
    ) { }
}

@Composable
internal fun TurboCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    // The switch alone (owner, 2026-12-05: «افصل كل واحد في بطاقة»); where to tap is the card after it, [AcceptPointCard].
    ProConditionCard(
        title = stringResource(R.string.afe_turbo_title),
        subtitle = stringResource(R.string.afe_turbo_sub),
        enabled = draft.turboEnabled,
        testKey = keyPrefix + "turbo",
        framed = framed,
        onEnabledChange = { onDraftChange(draft.copy(turboEnabled = it)) },
        risk = Risk.TURBO,
    ) { }
}

/**
 * «مكان زر القبول على الشاشة»: where the turbo tap lands, in its own card. Taken from the last accept Sabbaq confirmed,
 * or set by finger on the ride app itself; the raw X and Y stay folded for whoever wants to type them.
 */
@Composable
internal fun AcceptPointCard(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    var numbers by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(errors["clickX"] != null || errors["clickY"] != null) }
    val set = (draft.clickX.toIntOrNull() ?: 0) > 0 && (draft.clickY.toIntOrNull() ?: 0) > 0
    val body: @Composable () -> Unit = {
        Text(stringResource(if (set) R.string.afe_point_set else R.string.afe_point_unset),
            style = MaterialTheme.typography.bodyMedium,
            color = if (set) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(keyPrefix + "turbo-point-state"))
        val x = app.sabbaq.Settings.lastConfirmedTapX
        val y = app.sabbaq.Settings.lastConfirmedTapY
        val last = x > 0 && y > 0
        SabbaqButton(stringResource(R.string.afe_turbo_use_last), style = SabbaqButtonStyle.Secondary, enabled = last,
            onClick = { onDraftChange(draft.copy(clickX = x.toString(), clickY = y.toString())) },
            modifier = Modifier.heightIn(min = 48.dp).testTag(keyPrefix + "turbo-use-last"))
        Text(stringResource(if (last) R.string.afe_point_last_hint else R.string.afe_point_last_none),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TurboCalibration(keyPrefix)
        TextButton(onClick = { numbers = !numbers }, modifier = Modifier.heightIn(min = 48.dp).testTag(keyPrefix + "turbo-numbers")) {
            Text(stringResource(if (numbers) R.string.afe_point_numbers_hide else R.string.afe_point_numbers))
        }
        if (numbers) androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactStepperValue(
                stringResource(R.string.afe_point_x), draft.clickX, "px", "10", KeyboardType.Number,
                onValueChange = { onDraftChange(draft.copy(clickX = it)) }, testKey = keyPrefix + "turbo-x",
                modifier = Modifier.weight(1f), error = errors["clickX"], dimmed = false,
            )
            CompactStepperValue(
                stringResource(R.string.afe_point_y), draft.clickY, "px", "10", KeyboardType.Number,
                onValueChange = { onDraftChange(draft.copy(clickY = it)) }, testKey = keyPrefix + "turbo-y",
                modifier = Modifier.weight(1f), error = errors["clickY"], dimmed = false,
            )
        }
    }
    if (framed) SabbaqCard(title = stringResource(R.string.afe_point_title), subtitle = stringResource(R.string.afe_point_sub),
        modifier = Modifier.testTag(keyPrefix + "turbo-point")) { body() }
    else androidx.compose.foundation.layout.Column(Modifier.testTag(keyPrefix + "turbo-point")) {
        Text(stringResource(R.string.afe_point_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.afe_point_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        body()
    }
}

/** The reference engine's payment filter: all, cash only or card only, with its own reject-on-unknown. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaymentCondition(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_payment_title),
        subtitle = stringResource(R.string.afe_payment_sub),
        enabled = draft.paymentMode != PaymentMode.ALL,
        testKey = "payment",
        onEnabledChange = { onDraftChange(draft.copy(paymentMode = if (it) PaymentMode.CASH else PaymentMode.ALL)) },
        footer = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.afe_payment_reject_unknown), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                RiskySwitch(
                    checked = draft.paymentRejectOnUnknown,
                    onCheckedChange = { onDraftChange(draft.copy(paymentRejectOnUnknown = it)) },
                    risk = Risk.REJECT_UNKNOWN, label = stringResource(R.string.afe_payment_reject_unknown),
                    modifier = Modifier.testTag("payment-reject-unknown"),
                )
            }
        },
    ) { dimmed ->
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            SabbaqChip(
                selected = draft.paymentMode == PaymentMode.CASH,
                enabled = !dimmed,
                onClick = { onDraftChange(draft.copy(paymentMode = PaymentMode.CASH)) },
                label = { Text(stringResource(R.string.afe_payment_cash), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.height(32.dp).testTag("payment-cash"),
            )
            SabbaqChip(
                selected = draft.paymentMode == PaymentMode.CARD,
                enabled = !dimmed,
                onClick = { onDraftChange(draft.copy(paymentMode = PaymentMode.CARD)) },
                label = { Text(stringResource(R.string.afe_payment_card), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.height(32.dp).testTag("payment-card"),
            )
        }
    }
}

/** The reference engine's smart delay: wait a random time inside the range before tapping. */
@Composable
internal fun SmartDelayCondition(draft: FilterDraft, errors: Map<String, String>, onDraftChange: (FilterDraft) -> Unit) {
    ProConditionCard(
        title = stringResource(R.string.afe_delay_title),
        subtitle = stringResource(R.string.afe_delay_sub),
        enabled = draft.smartDelayEnabled,
        testKey = "smart-delay",
        onEnabledChange = { enabled ->
            onDraftChange(draft.copy(
                smartDelayEnabled = enabled,
                smartDelayMin = if (enabled) draft.smartDelayMin.ifBlank { "200" } else draft.smartDelayMin,
                smartDelayMax = if (enabled) draft.smartDelayMax.ifBlank { "800" } else draft.smartDelayMax,
            ))
        },
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.afe_delay_min), draft.smartDelayMin, stringResource(R.string.afe_unit_ms), "100", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.copy(smartDelayMin = it)) }, testKey = "smart-delay-min",
            modifier = Modifier.weight(1f), error = errors["smartDelayMin"], dimmed = dimmed,
        )
        CompactStepperValue(
            stringResource(R.string.afe_delay_max), draft.smartDelayMax, stringResource(R.string.afe_unit_ms), "100", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.copy(smartDelayMax = it)) }, testKey = "smart-delay-max",
            modifier = Modifier.weight(1f), error = errors["smartDelayMax"], dimmed = dimmed,
        )
    }
}

@Composable
private fun FilterGroup(
    title: String,
    subtitle: String,
    hasError: Boolean = false,
    filledCount: Int = 0,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(true) }
    LaunchedEffect(hasError) { if (hasError) expanded = true }
    val reduced = LocalReducedMotion.current
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) snap() else tween(SabbaqMotion.MEDIUM, easing = SabbaqMotion.Emphasized),
        label = "filter-group-chevron",
    )
    androidx.compose.material3.Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(value = expanded, role = Role.Button, onValueChange = { expanded = it })
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    Text(
                        if (expanded || filledCount == 0) subtitle else stringResource(R.string.afe_group_selected, ArabicCount.conditions(filledCount)),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) stringResource(R.string.afe_hide_options) else stringResource(R.string.afe_show_options),
                    modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = chevron },
                )
            }
            AnimatedVisibility(expanded) {
                Column(
                    Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { content() }
            }
        }
    }
}

@Composable
private fun DraftField(
    value: String,
    label: String,
    error: String?,
    keyboardType: KeyboardType,
    singleLine: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.take(1_000)) },
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { message -> { Text(message) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        singleLine = singleLine,
        // Several destination words start on one line and grow to three, never a tall empty box.
        maxLines = if (singleLine) 1 else 3,
        enabled = enabled,
        textStyle = MaterialTheme.typography.bodyMedium,
        modifier = modifier,
    )
}
