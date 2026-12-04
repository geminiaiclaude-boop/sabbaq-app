package app.sabbaq.ui

import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.heightIn
import app.sabbaq.service.maps.MapPackStore
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Map
import app.sabbaq.ui.map.MapFailedNotice
import app.sabbaq.ui.map.GeoPoint
import kotlinx.coroutines.launch
import app.sabbaq.ui.map.SabbaqMap
import app.sabbaq.ui.map.rememberSabbaqMap
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.sabbaq.R
import app.sabbaq.service.zones.DriverLocationTracker
import app.sabbaq.service.zones.ZoneStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray

/**
 * One zone being edited: the reference engine's `{"name","active","points":[[lat,lng],…]}`, plus
 * `"pending"` while it waits for its streets and places to be cached before it is switched on.
 */
data class EditableZone(
    val name: String, val active: Boolean, val points: List<GeoPoint>, val pending: Boolean = false,
    /** The administration's default zones only: the city map pack id (blank = the whole country) and the category. */
    val city: String = "", val category: String = "",
    /** Other names of this place, as a ride app may write it (ZoneAliases). */
    val aliases: List<String> = emptyList(),
    /** The administration's default zones only: the lasting id the drivers' switches keep (SharedZones.idOf). */
    val id: String = "",
)


object ZoneJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): List<EditableZone> = runCatching {
        json.parseToJsonElement(text).jsonArray.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val pts = (o["points"] as? JsonArray)?.mapNotNull { p ->
                val a = p as? JsonArray ?: return@mapNotNull null
                // A point that is not two numbers is skipped, never the whole list (audit 28 F-06).
                val lat = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
                val lng = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
                if (lat == null || lng == null) null else GeoPoint(lat, lng)
            }.orEmpty()
            if (pts.size < 3) null
            else EditableZone((o["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["active"] as? JsonPrimitive)?.booleanOrNull ?: true, pts,
                (o["pending"] as? JsonPrimitive)?.booleanOrNull ?: false,
                (o["city"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["category"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (o["aliases"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                (o["id"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
    }.getOrDefault(emptyList())

    fun write(zones: List<EditableZone>): String = JsonArray(zones.map { z ->
        JsonObject(buildMap {
            put("name", JsonPrimitive(z.name))
            put("active", JsonPrimitive(z.active))
            put("points", JsonArray(z.points.map { JsonArray(listOf(JsonPrimitive(it.latitude), JsonPrimitive(it.longitude))) }))
            if (z.pending) put("pending", JsonPrimitive(true))
            if (z.city.isNotBlank()) put("city", JsonPrimitive(z.city))
            if (z.category.isNotBlank()) put("category", JsonPrimitive(z.category))
            if (z.aliases.isNotEmpty()) put("aliases", JsonArray(z.aliases.map { JsonPrimitive(it) }))
            if (z.id.isNotBlank()) put("id", JsonPrimitive(z.id))
        })
    }).toString()

}

/** Location permission state plus a request that refreshes it and restarts tracking once granted. */
private class LocationAccess(val granted: Boolean, val request: () -> Unit)

@Composable
private fun rememberLocationAccess(): LocationAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(DriverLocationTracker.hasPermission(context)) }
    // After «don't ask again» the driver grants location in the system settings; back on the page it is read again.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        val now = DriverLocationTracker.hasPermission(context)
        // Granted in the system settings: the engine's tracker registers now, not at the next settings save (audit 28 H-04).
        if (now && !granted) app.sabbaq.service.SabbaqA11yService.instance?.onConfigSaved()
        granted = now
    }
    // Hosts without an activity result registry (screen tests, previews) get the app's settings
    // page instead of the permission dialog; a missing registry must never crash the page.
    val launcher = if (androidx.activity.compose.LocalActivityResultRegistryOwner.current != null) {
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            granted = DriverLocationTracker.hasPermission(context)
            if (granted) app.sabbaq.service.SabbaqA11yService.instance?.onConfigSaved()
            // Refused for good: no dialog comes back, so the settings page opens (audit 20 H-02); read again on return.
            else if (LocationPermission.permanentlyDenied(context)) LocationPermission.openSettings(context)
        }
    } else null
    return LocationAccess(granted) {
        if (!DriverLocationTracker.hasPermission(context)) {
            if (launcher != null) {
                launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            } else {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", context.packageName, null)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }
}

internal const val LOCATION_AGE_TICK_MS = 60_000L

/** A little lighter than the error red (#B42318); white text on it stays above 4.5:1. */
private val LocationStripRed = Color(0xFFD92D20)

/** Location permission and freshness for the zone rules; shown wherever zones are edited. */
@Composable
internal fun ZoneLocationNotice(draft: FilterDraft, forCity: Boolean = false) {
    val location = rememberLocationAccess()
    val requestLocation = location.request
    // A ready place switched on needs the driver's city, so location too (audit 28 H-09).
    // The ready places page lists the driver's city's places, so it needs the city before any place is on (H-09).
    val needsLocation = forCity || draft.zonesEnabled || draft.excludeZonesEnabled || draft.smartDestActive ||
        app.sabbaq.core.engine.zones.SharedZones.parseOff(draft.globalZonesOnJson).isNotEmpty()
    // On the zone pages only (owner, 2026-11-11): just the red strip, a little lighter than the error red, and the
    // whole strip asks for the location when tapped.
    if (needsLocation && !location.granted) {
        val allow = stringResource(R.string.zone_location_allow_button)
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = LocationStripRed,
            contentColor = Color.White,
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                .clickable(onClickLabel = allow, role = androidx.compose.ui.semantics.Role.Button, onClick = requestLocation)
                .testTag("zone-location-allow"),
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.zone_location_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(allow, style = MaterialTheme.typography.labelLarge)
            }
        }
    }

    // «آخر موقع قبل N دقيقة» was read once and went stale while the page stayed open; it follows the clock now.
    var fixAge by remember { mutableStateOf(ZoneStore.fixAgeMs()) }
    // Ticking only while a zone condition needs the position and it can be had (F-07).
    LaunchedEffect(needsLocation, location.granted) {
        if (!needsLocation || !location.granted) return@LaunchedEffect
        fixAge = ZoneStore.fixAgeMs()
        while (true) {
            kotlinx.coroutines.delay(LOCATION_AGE_TICK_MS)
            fixAge = ZoneStore.fixAgeMs()
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { fixAge = ZoneStore.fixAgeMs() }
    val age = fixAge
    // An age below zero (the clock set back) is no fresh fix (audit 28 F-07).
    if (needsLocation && location.granted && (age == null || age !in 0L..30 * 60_000L)) {
        Text(
            if (age == null || age < 0L) stringResource(R.string.zone_location_none) else stringResource(R.string.zone_location_old, (age / 60_000L).toInt()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("zone-location-age"),
        )
    }
}

/**
 * The three zone cards inside «شروط القيادة» (owner, 2026-11-09): where I go, what I avoid, and Sabbaq's ready
 * zones. Each says in a line what it does and how many zones are on; the card and its «عرض» open its own page, and the
 * drawing map opens only from that page (owner, 2026-11-11).
 */
@Composable
private fun ZoneKindCard(kind: ZoneKind, draft: FilterDraft, onOpen: (ZoneKind) -> Unit) {
    val brand = app.sabbaq.ui.theme.LocalSabbaqBrand.current
    val colors = MaterialTheme.colorScheme
    val tone = when (kind) { ZoneKind.GO -> brand.success; ZoneKind.AVOID -> colors.error; ZoneKind.GOV -> androidx.compose.ui.graphics.Color(0xFF2563EB) }
    val title = stringResource(when (kind) { ZoneKind.GO -> R.string.zone_include_title; ZoneKind.AVOID -> R.string.zone_exclude_title; ZoneKind.GOV -> R.string.zk_gov_title })
    val body = stringResource(when (kind) { ZoneKind.GO -> R.string.zk_card_go; ZoneKind.AVOID -> R.string.zk_card_avoid; ZoneKind.GOV -> R.string.zk_card_gov })
    // No «N مفعّلة من M» on the cards (owner, 2026-11-11); the ready zones keep their on/off word.
    val state = if (kind == ZoneKind.GOV) stringResource(if (draft.governmentZones) R.string.zk_gov_on else R.string.zk_gov_off) else null
    androidx.compose.material3.Surface(
        shape = MaterialTheme.shapes.medium,
        color = tone.copy(alpha = 0.06f),
        border = androidx.compose.foundation.BorderStroke(1.dp, tone.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .clickable(onClickLabel = title) { onOpen(kind) }.testTag("zone-card-${kind.name.lowercase()}"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(when (kind) { ZoneKind.GO -> Icons.Outlined.Place; ZoneKind.AVOID -> Icons.Outlined.Block; ZoneKind.GOV -> Icons.Outlined.Map },
                    contentDescription = null, tint = tone)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() })
                    Text(body, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state != null) ZoneCountPill(state, tone, Modifier.weight(1f))
                else androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                // Every zone card opens its own page; the drawing map opens only from that page's add button (owner, 2026-11-11).
                SabbaqButton(stringResource(R.string.zk_open), onClick = { onOpen(kind) }, fillWidth = false,
                    style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("zone-card-${kind.name.lowercase()}-open"))
            }
        }
    }
}

@Composable
private fun ZoneCountPill(text: String, tone: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(50), color = tone.copy(alpha = 0.12f), modifier = modifier) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.foundation.layout.Box(Modifier.size(8.dp).background(tone, androidx.compose.foundation.shape.CircleShape))
            Text(text, style = MaterialTheme.typography.labelLarge, color = tone, maxLines = 1)
        }
    }
}

/**
 * «الأماكن والمناطق» inside «شروط القيادة» on the dashboard, below «قنص الطلبات بدون وجهة» and
 * without a frame of its own (owner, 2026-10-31): how many zones are on, the button to the zones
 * page, then the smart destination.
 */
@Composable
internal fun ZoneConditions(
    draft: FilterDraft,
    errors: Map<String, String>,
    onOpenZone: (ZoneKind) -> Unit,
) {
    // The location card lives on the zone pages, not on «شروط القيادة» (owner, 2026-11-11).
    // A zone or smart-destination error stays visible here, where the save was refused.
    (errors["zones"] ?: errors["excludeZones"] ?: errors["smartDest"] ?: errors["smartDestAngle"])?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    // Three cards, each opening its own page (owner, 2026-11-09).
    ZoneKind.entries.forEach { ZoneKindCard(it, draft, onOpenZone) }
}

/**
 * «أقصى بُعد للوجهة»: a destination farther than the limit is refused before the tap, unless the fare reaches the
 * driver's exception. Its place comes from the same lookup as the zones; an unknown place never refuses (rule 1.5).
 */
@Composable
internal fun DestinationDistanceCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    keyPrefix: String = "",
    framed: Boolean = true,
) {
    val access = rememberLocationAccess()
    ProConditionCard(
        title = stringResource(R.string.dest_km_title),
        subtitle = stringResource(R.string.dest_km_sub),
        enabled = draft.destMaxKmEnabled,
        testKey = keyPrefix + "dest-max-km",
        framed = framed,
        onEnabledChange = { onDraftChange(draft.copy(destMaxKmEnabled = it)); if (it) access.request() },
        // Without the location it measures nothing (no distance from an unknown place): said, with the way to allow it.
        footer = if (draft.destMaxKmEnabled && !access.granted) ({
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.dest_km_needs_location), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = access.request, modifier = Modifier.testTag(keyPrefix + "dest-max-km-allow")) {
                    Text(stringResource(R.string.dest_km_allow))
                }
            }
        }) else null,
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.dest_km_limit), draft.destMaxKm, stringResource(R.string.unit_km), "1", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.copy(destMaxKm = it, destMaxKmEnabled = draft.destMaxKmEnabled || it.isNotBlank())) },
            testKey = keyPrefix + "dest-max-km-value", modifier = Modifier.weight(1f), error = errors["destMaxKm"], dimmed = dimmed,
        )
        CompactStepperValue(
            stringResource(R.string.dest_km_fare), draft.destMaxKmFare, stringResource(R.string.dest_km_fare_unit), "1", KeyboardType.Decimal,
            onValueChange = { onDraftChange(draft.copy(destMaxKmFare = it)) },
            testKey = keyPrefix + "dest-max-km-fare", modifier = Modifier.weight(1f), error = errors["destMaxKmFare"], dimmed = dimmed,
        )
    }
}

/**
 * «الوجهة الذكية» (orders heading towards home): on «مناطق أذهب إليها» since the UX review (owner, 2026-11-09), the
 * same idea as the places the driver wants to end in.
 */
@Composable
internal fun SmartDestinationCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
) {
    val requestLocation = rememberLocationAccess().request
    var homeMapOpen by rememberSaveable { mutableStateOf(false) }
    ProConditionCard(
        title = stringResource(R.string.zone_home_title),
        subtitle = stringResource(R.string.zone_home_sub),
        enabled = draft.smartDestActive,
        testKey = "smart-dest",
        framed = true,
        onEnabledChange = { onDraftChange(draft.copy(smartDestActive = it)); if (it) requestLocation() },
        footer = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (draft.homeSet) stringResource(R.string.zone_home_set) else stringResource(R.string.zone_home_not_set),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (errors["smartDest"] != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { homeMapOpen = true }, modifier = Modifier.testTag("smart-dest-map")) {
                    Text(stringResource(R.string.zone_open_map))
                }
            }
        },
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.zone_home_angle), draft.smartDestAngle, "°", "5", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.copy(smartDestAngle = it)) }, testKey = "smart-dest-angle",
            modifier = Modifier.weight(1f), error = errors["smartDestAngle"], dimmed = dimmed,
            // The angle the draft takes, 1..180 (FilterDraft): «−» never reaches a refused 0 (audit 04 5.5).
            min = java.math.BigDecimal.ONE, max = java.math.BigDecimal(180),
        )
    }

    if (homeMapOpen) HomePointDialog(
        home = if (draft.homeSet) GeoPoint(draft.smartDestLat, draft.smartDestLng) else null,
        angle = draft.smartDestAngle.toDoubleOrNull() ?: 45.0,
        onDismiss = { homeMapOpen = false },
        onSave = { home, angle ->
            homeMapOpen = false
            onDraftChange(draft.copy(smartDestLat = home?.latitude ?: 0.0, smartDestLng = home?.longitude ?: 0.0,
                smartDestAngle = angle.toInt().toString()))
        },
    )
}

/**
 * The engine's fine zone settings: how far a destination may lie off the map's direction, what
 * counts as "on the way", and how far an address may be matched. Shown inside the zones page's
 * folded «خيارات متقدمة».
 */
@Composable
internal fun ZoneFineSettings(draft: FilterDraft, errors: Map<String, String>, onDraftChange: (FilterDraft) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("zone-advanced")) {
        SwitchLine(stringResource(R.string.zone_adv_bearing), draft.zonesBearingEnabled, "zone-adv-bearing") {
            onDraftChange(draft.copy(zonesBearingEnabled = it))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactStepperValue(stringResource(R.string.zone_adv_bearing_margin), draft.zonesBearingMargin, "°", "5", KeyboardType.Number,
                onValueChange = { onDraftChange(draft.copy(zonesBearingMargin = it)) }, testKey = "zone-adv-bearing-margin", min = java.math.BigDecimal("5"),
                modifier = Modifier.weight(1f), error = errors["zonesBearingMargin"], dimmed = !draft.zonesBearingEnabled)
            CompactStepperValue(stringResource(R.string.zone_adv_search_radius), draft.excludeProximityKm, stringResource(R.string.unit_km), "5", KeyboardType.Number,
                onValueChange = { onDraftChange(draft.copy(excludeProximityKm = it)) }, testKey = "zone-adv-search-radius", min = java.math.BigDecimal("5"),
                modifier = Modifier.weight(1f), error = errors["excludeProximityKm"])
        }
        if (draft.zonesOnTheWay) {
            Text(stringResource(R.string.zone_adv_on_the_way), style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactStepperValue(stringResource(R.string.zone_adv_angle), draft.travelAngleTol, "°", "5", KeyboardType.Number,
                    onValueChange = { onDraftChange(draft.copy(travelAngleTol = it)) }, testKey = "zone-adv-angle", min = java.math.BigDecimal("5"),
                    modifier = Modifier.weight(1f), error = errors["travelAngleTol"])
                CompactStepperValue(stringResource(R.string.zone_adv_overshoot), draft.travelOvershootKm, stringResource(R.string.unit_km), "0.5", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(travelOvershootKm = it)) }, testKey = "zone-adv-overshoot", min = java.math.BigDecimal("0.5"),
                    modifier = Modifier.weight(1f), error = errors["travelOvershootKm"])
                CompactStepperValue(stringResource(R.string.zone_adv_corridor), draft.corridorHalfWidthKm, stringResource(R.string.unit_km), "0.5", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(corridorHalfWidthKm = it)) }, testKey = "zone-adv-corridor", min = java.math.BigDecimal("0.2"),
                    modifier = Modifier.weight(1f), error = errors["corridorHalfWidthKm"])
            }
            var preview by remember { mutableStateOf(false) }
            androidx.compose.material3.OutlinedButton(onClick = { preview = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("zone-corridor-preview")) {
                Text(stringResource(R.string.zone_corridor_preview))
            }
            if (preview) CorridorPreviewDialog(draft, onDraftChange, onDismiss = { preview = false })
        }
        TextButton(onClick = {
            onDraftChange(draft.copy(zonesBearingEnabled = true, zonesBearingMargin = "25", travelAngleTol = "20",
                travelOvershootKm = "2", corridorHalfWidthKm = "1.5", excludeProximityKm = "60"))
        }, modifier = Modifier.testTag("zone-adv-reset")) { Text(stringResource(R.string.zone_adv_reset)) }
    }
}

internal val ZONE_ADVANCED_KEYS = setOf("zonesBearingMargin", "travelAngleTol", "travelOvershootKm", "corridorHalfWidthKm", "excludeProximityKm")

@Composable
internal fun SwitchLine(label: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}

/**
 * Full-screen map where a tap sets the smart destination's point. Only this use was ever reached; the zone-drawing
 * branches (and the name shared with ZoneTools' read-only ZoneMapDialog) are gone.
 */
/**
 * «معاينة الممر» (audit 31-07): the destination zones and, from the driver's position now, the areas a destination may lie
 * in to count as on the way (ZoneGeo.corridorAreas, the engine's own rule), with the corridor's half width on a slider
 * within the range the settings accept (0.2–10 km).
 */
@Composable
internal fun CorridorPreviewDialog(draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val map = rememberSabbaqMap()
    var width by remember { mutableStateOf(draft.corridorHalfWidthKm.toDoubleOrNull()?.coerceIn(0.2, 10.0) ?: 1.5) }
    val overshoot = draft.travelOvershootKm.toDoubleOrNull() ?: 2.0
    val here by androidx.compose.runtime.produceState<DoubleArray?>(null) {
        value = app.sabbaq.service.zones.ZoneStore.driverLocation()
    }
    val zones = app.sabbaq.core.engine.zones.ZoneGeo.polygons(draft.zonesJson)
    LaunchedEffect(here, width) {
        val z = zones.map { p -> app.sabbaq.ui.map.MapArea(p.lats.indices.map { GeoPoint(p.lats[it], p.lngs[it]) }, "#1B8354", "#1B8354") }
        val c = here?.let { h ->
            app.sabbaq.core.engine.zones.ZoneGeo.corridorAreas(h[0], h[1], draft.zonesJson, width, overshoot)
                .map { a -> app.sabbaq.ui.map.MapArea(a.map { GeoPoint(it[0], it[1]) }, "#2F6FED", "#2F6FED", opacity = 0.18) }
        }.orEmpty()
        map.setAreas(c + z)
        map.setPins(listOfNotNull(here?.let { GeoPoint(it[0], it[1]) to "#1F2A37" }))
        (here?.let { GeoPoint(it[0], it[1]) } ?: zones.firstOrNull()?.let { GeoPoint(it.centre.first, it.centre.second) })
            ?.let { map.moveTo(it, 11.0, animate = false) }
    }
    // As the home-point map: the city's offline map when it is stored, OpenStreetMap online until then.
    val packStatus by MapPackStore.status.collectAsState()
    remember { map.offlineFor(context, emptyList()); true }
    LaunchedEffect(Unit) { MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Text(stringResource(if (here == null) R.string.zone_corridor_no_location else R.string.zone_corridor_hint),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SabbaqMap(map, Modifier.fillMaxSize().testTag("corridor-map"))
                    MapFailedNotice(map)
                }
                Column(Modifier.padding(horizontal = 12.dp)) {
                    Text(stringResource(R.string.zone_corridor_width, corridorText(width)), style = MaterialTheme.typography.labelLarge)
                    androidx.compose.material3.Slider(value = width.toFloat(), onValueChange = { width = (Math.round(it * 10.0) / 10.0).coerceIn(0.2, 10.0) },
                        valueRange = 0.2f..10f, modifier = Modifier.testTag("corridor-width"))
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.zone_cancel)) }
                    Button(onClick = { onDraftChange(draft.copy(corridorHalfWidthKm = corridorText(width))); onDismiss() },
                        modifier = Modifier.testTag("corridor-save")) { Text(stringResource(R.string.zone_save)) }
                }
            }
        }
    }
}

private fun corridorText(km: Double): String = java.math.BigDecimal(km).setScale(1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

/** A nullable point in a saved state bundle: two doubles, or none. */
private val GeoPointSaver = androidx.compose.runtime.saveable.Saver<GeoPoint?, DoubleArray>(
    save = { p -> p?.let { doubleArrayOf(it.latitude, it.longitude) } ?: DoubleArray(0) },
    restore = { a -> if (a.size == 2) GeoPoint(a[0], a[1]) else null },
)

@Composable
internal fun HomePointDialog(
    home: GeoPoint?,
    angle: Double,
    onDismiss: () -> Unit,
    onSave: (home: GeoPoint?, angle: Double) -> Unit,
) {
    val context = LocalContext.current
    // Kept across a rotation (audit 04 7.10): turning the phone lost the point just placed.
    var homePoint by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = GeoPointSaver) { mutableStateOf(home) }
    // The angle the cone shows and the draft takes, 1..180 as the draft accepts (Gemini 279 #245).
    var angleDeg by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(angle.coerceIn(1.0, 180.0)) }
    val here by androidx.compose.runtime.produceState<DoubleArray?>(null) { value = app.sabbaq.service.zones.ZoneStore.driverLocation() }
    val districts = remember { app.sabbaq.service.zones.CityIndexStore.loadedDistricts() }
    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()

    // The home point, the driver, and from the driver the cone of destinations that count as on the way home (the
    // engine's rule, ZoneGeo.directionCone), drawn a few kilometres past the home point.
    fun redraw() {
        val h = here
        val p = homePoint
        map.setPins(listOfNotNull(p?.let { it to "#f29900" }, h?.let { GeoPoint(it[0], it[1]) to "#1F2A37" }))
        val cone = if (h != null && p != null) app.sabbaq.core.engine.zones.ZoneGeo.directionCone(h[0], h[1], p.latitude, p.longitude, angleDeg,
            (app.sabbaq.core.engine.zones.ZoneGeo.haversineKm(h[0], h[1], p.latitude, p.longitude) + 5.0).coerceAtMost(60.0)) else emptyList()
        map.setAreas(if (cone.size >= 3) listOf(app.sabbaq.ui.map.MapArea(cone.map { GeoPoint(it[0], it[1]) }, "#2F6FED", "#2F6FED", opacity = 0.18))
            else emptyList())
    }
    LaunchedEffect(here, angleDeg) { redraw() }
    val onTheWay = remember(here, homePoint, angleDeg, districts) {
        val h = here
        val p = homePoint
        if (h == null || p == null || districts.isEmpty()) null
        else app.sabbaq.core.engine.zones.ZoneGeo.onTheWayCount(h[0], h[1], p.latitude, p.longitude, angleDeg, districts.map { it.ring })
    }

    remember {
        map.onTap = { p -> homePoint = p; redraw() }
        map.moveTo(home ?: MapStart.initial(context), 12.0, animate = false)
        map.offlineFor(context, listOfNotNull(home))
        redraw()
        true
    }
    LaunchedEffect(Unit) { MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            // Clear of the system bars and the keyboard (audit A5-07).
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Text(
                    stringResource(R.string.zone_map_hint_home),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
                // A district or place found by name, as in the zone editor (audit 31-07): the map goes there and the point
                // is set at its centre, to move with a tap.
                var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
                var found by remember { mutableStateOf<List<app.sabbaq.core.engine.zones.CityPlace>>(emptyList()) }
                LaunchedEffect(query) {
                    val q = query.trim()
                    if (q.length < 2) { found = emptyList(); return@LaunchedEffect }
                    val local = app.sabbaq.service.zones.CityIndexStore.suggestLocal(q)
                    found = local
                    if (local.size < 5) {
                        kotlinx.coroutines.delay(450L)
                        found = (local + app.sabbaq.service.zones.CityIndexStore.suggestRemoteAnswer(q).places)
                            .distinctBy { app.sabbaq.core.engine.DecisionEngine.fold(it.names.last()) }.take(6)
                    }
                }
                androidx.compose.material3.OutlinedTextField(value = query, onValueChange = { query = it.take(80) }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.zp_search)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("home-search"))
                found.forEach { place ->
                    Text(place.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        modifier = Modifier.fillMaxWidth().clickable {
                            val lat = place.points.sumOf { it[0] } / place.points.size
                            val lng = place.points.sumOf { it[1] } / place.points.size
                            homePoint = GeoPoint(lat, lng)
                            map.moveTo(GeoPoint(lat, lng), 15.0)
                            redraw()
                            query = ""
                        }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp).testTag("home-search-result"))
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SabbaqMap(map, Modifier.fillMaxSize().testTag("zone-map"))
                    MapFailedNotice(map)
                }
                // As the zone editor has (audit 28 M-13): the city map's state, the driver's own position, and a way to
                // clear the point once set.
                Column(Modifier.padding(horizontal = 12.dp)) {
                    app.sabbaq.ui.map.MapPackLine(packStatus)
                    Text(stringResource(R.string.zone_home_angle_value, angleDeg.toInt()), style = MaterialTheme.typography.labelLarge)
                    androidx.compose.material3.Slider(value = angleDeg.toFloat(), onValueChange = { angleDeg = Math.round(it).toDouble().coerceIn(1.0, 180.0) },
                        valueRange = 1f..180f, modifier = Modifier.testTag("home-angle"))
                    Text(when {
                        here == null -> stringResource(R.string.zone_home_cone_no_location)
                        onTheWay != null -> stringResource(R.string.zone_home_cone_districts, onTheWay, districts.size)
                        else -> stringResource(R.string.zone_home_cone_hint)
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val location = rememberLocationAccess()
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = {
                        if (!location.granted) location.request()
                        else scope.launch {
                            val here = app.sabbaq.service.zones.CityIndexStore.freshLocation(context) ?: return@launch
                            homePoint = GeoPoint(here[0], here[1])
                            map.moveTo(homePoint!!, 15.0, animate = true)
                            redraw()
                        }
                    }, modifier = Modifier.testTag("zone-home-here")) { Text(stringResource(R.string.zp_my_location)) }
                    if (homePoint != null) TextButton(onClick = { homePoint = null; redraw() }, modifier = Modifier.testTag("zone-home-clear")) {
                        Text(stringResource(R.string.zone_home_clear), color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.zone_cancel)) }
                    Button(onClick = { onSave(homePoint, angleDeg) }, modifier = Modifier.testTag("zone-save")) {
                        Text(stringResource(R.string.zone_save))
                    }
                }
            }
        }
    }
}
