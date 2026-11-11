package app.sabbaq.ui

import app.sabbaq.service.maps.MapPackStore
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Map
import app.sabbaq.ui.map.GeoPoint
import app.sabbaq.ui.map.MapArea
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import kotlinx.serialization.json.jsonPrimitive

/**
 * One zone being edited: the reference engine's `{"name","active","points":[[lat,lng],…]}`, plus
 * `"pending"` while it waits for its streets and places to be cached before it is switched on.
 */
internal data class EditableZone(
    val name: String, val active: Boolean, val points: List<GeoPoint>, val pending: Boolean = false,
    /** The administration's default zones only: the city map pack id (blank = the whole country) and the category. */
    val city: String = "", val category: String = "",
    /** Other names of this place, as a ride app may write it (ZoneAliases). */
    val aliases: List<String> = emptyList(),
)

internal enum class ZoneMapMode { INCLUDE, EXCLUDE, HOME }

internal object ZoneJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): List<EditableZone> = runCatching {
        json.parseToJsonElement(text).jsonArray.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val pts = (o["points"] as? JsonArray)?.mapNotNull { p ->
                val a = p as? JsonArray ?: return@mapNotNull null
                val lat = a.getOrNull(0)?.jsonPrimitive?.doubleOrNull
                val lng = a.getOrNull(1)?.jsonPrimitive?.doubleOrNull
                if (lat == null || lng == null) null else GeoPoint(lat, lng)
            }.orEmpty()
            if (pts.size < 3) null
            else EditableZone((o["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["active"] as? JsonPrimitive)?.booleanOrNull ?: true, pts,
                (o["pending"] as? JsonPrimitive)?.booleanOrNull ?: false,
                (o["city"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["category"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (o["aliases"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty())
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
        })
    }).toString()

    fun activeCount(text: String): Int = parse(text).count { it.active }
}

/** Location permission state plus a request that refreshes it and restarts tracking once granted. */
private class LocationAccess(val granted: Boolean, val request: () -> Unit)

@Composable
private fun rememberLocationAccess(): LocationAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(DriverLocationTracker.hasPermission(context)) }
    // Hosts without an activity result registry (screen tests, previews) get the app's settings
    // page instead of the permission dialog; a missing registry must never crash the page.
    val launcher = if (androidx.activity.compose.LocalActivityResultRegistryOwner.current != null) {
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            granted = DriverLocationTracker.hasPermission(context)
            if (granted) app.sabbaq.service.SabbaqA11yService.instance?.onConfigSaved()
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

/** Location permission and freshness for the zone rules; shown wherever zones are edited. */
/** A little lighter than the error red (#B42318); white text on it stays above 4.5:1. */
private val LocationStripRed = Color(0xFFD92D20)

@Composable
internal fun ZoneLocationNotice(draft: FilterDraft) {
    val location = rememberLocationAccess()
    val requestLocation = location.request
    val needsLocation = draft.zonesEnabled || draft.excludeZonesEnabled || draft.smartDestActive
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

    val fixAge = ZoneStore.fixAgeMs()
    if (needsLocation && location.granted && (fixAge == null || fixAge > 30 * 60_000L)) {
        Text(
            if (fixAge == null) stringResource(R.string.zone_location_none) else stringResource(R.string.zone_location_old, (fixAge / 60_000L).toInt()),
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
    onDraftChange: (FilterDraft) -> Unit,
    onOpenZone: (ZoneKind) -> Unit,
    framed: Boolean = true,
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
 * «الوجهة الذكية» (orders heading towards home): on «مناطق أذهب إليها» since the UX review (owner, 2026-11-09), the
 * same idea as the places the driver wants to end in.
 */
@Composable
internal fun SmartDestinationCondition(
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    framed: Boolean = true,
) {
    val requestLocation = rememberLocationAccess().request
    var mapMode by rememberSaveable { mutableStateOf<ZoneMapMode?>(null) }
    ProConditionCard(
        title = stringResource(R.string.zone_home_title),
        subtitle = stringResource(R.string.zone_home_sub),
        enabled = draft.smartDestActive,
        testKey = "smart-dest",
        framed = framed,
        onEnabledChange = { onDraftChange(draft.copy(smartDestActive = it)); if (it) requestLocation() },
        footer = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (draft.homeSet) stringResource(R.string.zone_home_set) else stringResource(R.string.zone_home_not_set),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (errors["smartDest"] != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { mapMode = ZoneMapMode.HOME }, modifier = Modifier.testTag("smart-dest-map")) {
                    Text(stringResource(R.string.zone_open_map))
                }
            }
        },
    ) { dimmed ->
        CompactStepperValue(
            stringResource(R.string.zone_home_angle), draft.smartDestAngle, "°", "5", KeyboardType.Number,
            onValueChange = { onDraftChange(draft.copy(smartDestAngle = it)) }, testKey = "smart-dest-angle",
            modifier = Modifier.weight(1f), error = errors["smartDestAngle"], dimmed = dimmed,
        )
    }

    mapMode?.let { mode ->
        ZoneMapDialog(
            mode = mode,
            zonesJson = when (mode) { ZoneMapMode.INCLUDE -> draft.zonesJson; ZoneMapMode.EXCLUDE -> draft.excludeZonesJson; ZoneMapMode.HOME -> "[]" },
            home = if (draft.homeSet) GeoPoint(draft.smartDestLat, draft.smartDestLng) else null,
            onDismiss = { mapMode = null },
            onSave = { zones, home ->
                mapMode = null
                onDraftChange(when (mode) {
                    ZoneMapMode.INCLUDE -> draft.copy(zonesJson = zones)
                    ZoneMapMode.EXCLUDE -> draft.copy(excludeZonesJson = zones)
                    ZoneMapMode.HOME -> draft.copy(smartDestLat = home?.latitude ?: 0.0, smartDestLng = home?.longitude ?: 0.0)
                })
            },
        )
    }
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
                onValueChange = { onDraftChange(draft.copy(zonesBearingMargin = it)) }, testKey = "zone-adv-bearing-margin",
                modifier = Modifier.weight(1f), error = errors["zonesBearingMargin"], dimmed = !draft.zonesBearingEnabled)
            CompactStepperValue(stringResource(R.string.zone_adv_search_radius), draft.excludeProximityKm, "km", "5", KeyboardType.Number,
                onValueChange = { onDraftChange(draft.copy(excludeProximityKm = it)) }, testKey = "zone-adv-search-radius",
                modifier = Modifier.weight(1f), error = errors["excludeProximityKm"])
        }
        if (draft.zonesOnTheWay) {
            Text(stringResource(R.string.zone_adv_on_the_way), style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactStepperValue(stringResource(R.string.zone_adv_angle), draft.travelAngleTol, "°", "5", KeyboardType.Number,
                    onValueChange = { onDraftChange(draft.copy(travelAngleTol = it)) }, testKey = "zone-adv-angle",
                    modifier = Modifier.weight(1f), error = errors["travelAngleTol"])
                CompactStepperValue(stringResource(R.string.zone_adv_overshoot), draft.travelOvershootKm, "km", "0.5", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(travelOvershootKm = it)) }, testKey = "zone-adv-overshoot",
                    modifier = Modifier.weight(1f), error = errors["travelOvershootKm"])
                CompactStepperValue(stringResource(R.string.zone_adv_corridor), draft.corridorHalfWidthKm, "km", "0.5", KeyboardType.Decimal,
                    onValueChange = { onDraftChange(draft.copy(corridorHalfWidthKm = it)) }, testKey = "zone-adv-corridor",
                    modifier = Modifier.weight(1f), error = errors["corridorHalfWidthKm"])
            }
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

/** Full-screen map: tap to add corners, finish a zone with 3+ corners; in home mode a tap sets the point. */
@Composable
internal fun ZoneMapDialog(
    mode: ZoneMapMode,
    zonesJson: String,
    home: GeoPoint?,
    onDismiss: () -> Unit,
    onSave: (zonesJson: String, home: GeoPoint?) -> Unit,
) {
    val context = LocalContext.current
    val zones = remember { mutableStateListOf<EditableZone>().apply { addAll(ZoneJson.parse(zonesJson)) } }
    val drawing = remember { mutableStateListOf<GeoPoint>() }
    var homePoint by remember { mutableStateOf(home) }
    val zoneWord = stringResource(R.string.zone_default_name)
    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()
    val exclude = mode == ZoneMapMode.EXCLUDE

    fun redraw() {
        map.setAreas(zones.map { z ->
            MapArea(z.points, if (!z.active) "#787878" else if (exclude) "#dc2828" else "#1e9650", if (exclude) "#c81e1e" else "#148246",
                if (z.active) 0.28 else 0.12)
        })
        map.setDraft(drawing.toList(), "#1e5ac8", "#1e5ac8")
        map.setPins(listOfNotNull(homePoint?.let { it to "#f29900" }))
    }

    remember {
        map.onTap = { p -> if (mode == ZoneMapMode.HOME) homePoint = p else drawing += p; redraw() }
        val center = home ?: zones.firstOrNull()?.points?.firstOrNull()
            ?: ZoneStore.driverLocation()?.let { GeoPoint(it[0], it[1]) } ?: GeoPoint(24.7136, 46.6753)
        map.moveTo(center, 12.0, animate = false)
        redraw()
        true
    }
    LaunchedEffect(Unit) { MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Text(
                    stringResource(if (mode == ZoneMapMode.HOME) R.string.zone_map_hint_home else R.string.zone_map_hint),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SabbaqMap(map, Modifier.fillMaxSize().testTag("zone-map"))
                }
                if (mode != ZoneMapMode.HOME) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { if (drawing.isNotEmpty()) drawing.removeAt(drawing.lastIndex); redraw() },
                            enabled = drawing.isNotEmpty(), modifier = Modifier.testTag("zone-undo")) { Text(stringResource(R.string.zone_undo)) }
                        Button(onClick = {
                            zones += EditableZone("$zoneWord ${zones.size + 1}", true, drawing.toList())
                            drawing.clear(); redraw()
                        }, enabled = drawing.size >= 3, modifier = Modifier.testTag("zone-finish")) { Text(stringResource(R.string.zone_finish)) }
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 160.dp).padding(horizontal = 8.dp)) {
                        itemsIndexed(zones) { i, z ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(z.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Switch(checked = z.active, onCheckedChange = { zones[i] = z.copy(active = it); redraw() })
                                IconButton(onClick = { zones.removeAt(i); redraw() }, modifier = Modifier.testTag("zone-delete-$i")) {
                                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.zone_delete))
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.zone_cancel)) }
                    Button(onClick = { onSave(ZoneJson.write(zones), homePoint) }, modifier = Modifier.testTag("zone-save")) {
                        Text(stringResource(R.string.zone_save))
                    }
                }
            }
        }
    }
}
