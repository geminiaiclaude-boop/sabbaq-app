package app.sabbaq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import app.sabbaq.ui.map.MapArea
import app.sabbaq.core.engine.zones.SharedZones
import kotlinx.serialization.json.JsonArray
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.sabbaq.R
import app.sabbaq.core.engine.zones.ZoneGeo
import app.sabbaq.core.engine.zones.ZoneLimit
import app.sabbaq.fleet.ZonePolicyRepository
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.zones.CityIndex
import app.sabbaq.core.engine.zones.ZoneCacheWarm
import app.sabbaq.core.engine.zones.CityPlace
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.service.zones.CityIndexStore
import app.sabbaq.ui.map.GeoPoint
import app.sabbaq.ui.map.MapPackLine
import app.sabbaq.ui.map.SabbaqMap
import app.sabbaq.ui.map.cityBox
import app.sabbaq.ui.map.rememberSabbaqMap
import app.sabbaq.service.zones.GeocodeWorker
import app.sabbaq.service.zones.ZoneStore
import app.sabbaq.service.zones.ZoneWarmer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Destination zones are green and avoided zones red, on the map, the cards and the dashboard. */
private val IncludeColor = Color(0xFF1E9E5A)
private val ExcludeColor = Color(0xFFD03030)

/** Which list a zone lives in and its place there; null index = a new zone. */
private data class ZoneRef(val exclude: Boolean, val index: Int?)

private val ZoneRefSaver = androidx.compose.runtime.saveable.Saver<ZoneRef?, IntArray>(
    save = { ref -> ref?.let { intArrayOf(if (it.exclude) 1 else 0, it.index ?: -1) } },
    restore = { a -> ZoneRef(a[0] == 1, a[1].takeIf { it >= 0 }) },
)

private val PointsSaver = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateList<GeoPoint>, DoubleArray>(
    save = { list -> DoubleArray(list.size * 2) { i -> if (i % 2 == 0) list[i / 2].latitude else list[i / 2].longitude } },
    restore = { a -> mutableStateListOf<GeoPoint>().apply { for (i in 0 until a.size / 2) add(GeoPoint(a[2 * i], a[2 * i + 1])) } },
)

internal fun FilterDraft.zones(exclude: Boolean): List<EditableZone> = ZoneJson.parse(if (exclude) excludeZonesJson else zonesJson)

private fun FilterDraft.withZones(exclude: Boolean, zones: List<EditableZone>): FilterDraft =
    if (exclude) copy(excludeZonesJson = ZoneJson.write(zones)) else copy(zonesJson = ZoneJson.write(zones))

/** Kilometres from the driver's last saved position to the zone's centre, or null when either is unknown. */
internal fun distanceKm(zone: EditableZone): Double? {
    val me = ZoneStore.driverLocation() ?: return null
    return ZoneGeo.centreKm(zone.points.map { doubleArrayOf(it.latitude, it.longitude) }, me[0], me[1])
}

/** The three zone pages opened from «شروط القيادة» (owner, 2026-11-09): where to go, what to avoid, government places. */
enum class ZoneKind { GO, AVOID, GOV }

/** An «add» button sets this just before its page opens, so the page opens straight on the drawing map. */
internal object ZonePageRequest {
    var addOnOpen by mutableStateOf(false)
}

/**
 * One zone page (owner, 2026-11-09, replacing the single «الأماكن والمناطق» page): what it is for, the map of its
 * zones, a card that opens the zones added to it, and the button that draws a new one. The government page shows the
 * administration's places in the driver's city and the switch that applies them, off by default.
 */
@Composable
internal fun ZoneKindPage(
    kind: ZoneKind,
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
    onBack: () -> Unit,
) {
    var editing by rememberSaveable(stateSaver = ZoneRefSaver) { mutableStateOf<ZoneRef?>(null) }
    var deleting by remember { mutableStateOf<ZoneRef?>(null) }
    var viewing by remember { mutableStateOf<EditableZone?>(null) }
    var naming by remember { mutableStateOf<ZoneRef?>(null) }
    var listOpen by rememberSaveable { mutableStateOf(false) }
    var warming by remember { mutableStateOf<List<GeoPoint>?>(null) }
    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val include = draft.zones(exclude = false)
    val exclude = draft.zones(exclude = true)
    val isExclude = kind == ZoneKind.AVOID
    val farLimit = draft.excludeProximityKm.toDoubleOrNull() ?: 60.0
    val policy by ZonePolicyRepository.policy.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The warming takes up to a minute; it must apply to the draft as it is then, not as it was.
    val latestDraft by rememberUpdatedState(draft)
    val latestChange by rememberUpdatedState(onDraftChange)
    val pack = remember { MapPackStore.currentCity(context) }
    val government = remember(policy.zonesJson, pack?.id) {
        SharedZones.listedFor(policy.zonesJson, pack?.id).map { o -> ZoneJson.parse(JsonArray(listOf(o)).toString()).first() }
    }

    LaunchedEffect(kind) {
        if (ZonePageRequest.addOnOpen) {
            ZonePageRequest.addOnOpen = false
            if (kind != ZoneKind.GOV) editing = ZoneRef(exclude = isExclude, index = null)
        }
    }

    fun limitText(): String = context.getString(R.string.zp_limit, policy.maxActiveZones)

    /** Switches a zone on or off; on only within the administration's limit. */
    fun setActive(isEx: Boolean, index: Int, on: Boolean) {
        val d = latestDraft
        val list = d.zones(isEx).toMutableList()
        val zone = list.getOrNull(index) ?: return
        if (on && !ZoneLimit.canActivate(ZoneLimit.activeCount(d.zonesJson, d.excludeZonesJson), policy.maxActiveZones)) {
            notice = limitText() to true
            return
        }
        list[index] = zone.copy(active = on)
        latestChange(d.withZones(isEx, list))
    }

    /** The reference's activation: the zone waits switched off while its streets and places are cached, then switches on. */
    fun warmThenActivate(isEx: Boolean, zone: EditableZone) {
        if (warming != null) return
        warming = zone.points
        notice = context.getString(R.string.zp_warming, zone.name) to false
        scope.launch {
            val result = ZoneWarmer.warmAsync(zone.corners()).await()
            warming = null
            val d = latestDraft
            val list = d.zones(isEx).toMutableList()
            val i = list.indexOfFirst { it.points == zone.points }
            if (i < 0) { notice = null; return@launch }
            // A zone that could not be prepared is switched on anyway (owner, 2026-10-31).
            val rest = ZoneJson.write(list.filterIndexed { k, _ -> k != i })
            val others = if (isEx) ZoneLimit.activeCount(d.zonesJson, rest) else ZoneLimit.activeCount(rest, d.excludeZonesJson)
            val allowed = ZoneLimit.canActivate(others, policy.maxActiveZones)
            list[i] = list[i].copy(pending = false, active = allowed)
            latestChange(d.withZones(isEx, list))
            notice = when {
                !allowed -> limitText() to true
                !result.ok -> context.getString(R.string.zp_warm_failed, zone.name) to false
                result.names > 0 -> context.getString(R.string.zp_warm_done, zone.name, result.names) to false
                else -> context.getString(R.string.zp_warm_empty, zone.name) to true
            }
        }
    }

    /** Caches a just-saved zone's street names in the background; the zone already works meanwhile. */
    fun warmNames(zone: EditableZone) {
        warming = zone.points
        ZoneWarmer.warmUntilDone(zone.corners()) { result ->
            scope.launch {
                if (warming == zone.points) warming = null
                notice = when {
                    !ZoneCacheWarm.warmDone(result.ok, result.complete) -> context.getString(R.string.zp_warm_failed, zone.name) to false
                    result.names > 0 -> context.getString(R.string.zp_warm_done, zone.name, result.names) to false
                    else -> context.getString(R.string.zp_warm_empty, zone.name) to true
                }
            }
        }
    }

    BackRow(onBack)
    val mine = if (isExclude) exclude else include
    val listOn = if (isExclude) draft.excludeZonesEnabled else draft.zonesEnabled
    SabbaqPageHeader(
        stringResource(when (kind) { ZoneKind.GO -> R.string.zone_include_title; ZoneKind.AVOID -> R.string.zone_exclude_title; ZoneKind.GOV -> R.string.zk_gov_title }),
        stringResource(when (kind) { ZoneKind.GO -> R.string.zk_go_intro; ZoneKind.AVOID -> R.string.zk_avoid_intro; ZoneKind.GOV -> R.string.zk_gov_intro }),
    ) {
        if (kind != ZoneKind.GOV) {
            val activeNow = ZoneLimit.activeCount(draft.zonesJson, draft.excludeZonesJson)
            val of = ZoneLimit.countOf(policy.maxActiveZones, include.size + exclude.size)
            Text(
                if (of != null) stringResource(R.string.zp_active_of, activeNow, of) else stringResource(R.string.zp_active_count, activeNow),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("zones-active-count"),
            )
        }
    }
    if (kind != ZoneKind.GOV) ZoneLocationNotice(draft)
    notice?.let { (text, warn) ->
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("zones-notice"),
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }
    val error = errors[if (isExclude) "excludeZones" else "zones"]
    if (kind != ZoneKind.GOV && error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

    // The map of this page's zones; a zone is opened from the card under it.
    val off = remember(draft.globalZonesOffJson) { SharedZones.parseOff(draft.globalZonesOffJson) }
    val areas = when (kind) {
        ZoneKind.GOV -> government.map { z ->
            val on = draft.governmentZones && SharedZones.key(z.city, z.name) !in off
            MapArea(z.points, if (on) "#2563eb" else "#787878", "#1d4ed8", if (on) 0.26 else 0.12)
        }
        else -> mine.map { z ->
            val on = z.active && listOn
            MapArea(z.points, if (!on) "#787878" else if (isExclude) "#dc2828" else "#1e9650", if (isExclude) "#c81e1e" else "#148246", if (on) 0.28 else 0.12)
        }
    }
    var mapOpen by remember { mutableStateOf(false) }
    ZonesOverviewMap(areas, Modifier.fillMaxWidth().height(260.dp).clip(MaterialTheme.shapes.medium).testTag("zones-overview-map")) { mapOpen = true }
    if (mapOpen) {
        val shown = when (kind) {
            ZoneKind.GO -> include.map { MapZone(it, false) }
            ZoneKind.AVOID -> exclude.map { MapZone(it, true) }
            ZoneKind.GOV -> government.map { MapZone(it, true) }
        }
        ZoneMapDialog(stringResource(when (kind) { ZoneKind.GO -> R.string.zone_include_title; ZoneKind.AVOID -> R.string.zone_exclude_title; ZoneKind.GOV -> R.string.zk_gov_title }),
            shown, null) { mapOpen = false }
    }

    if (kind == ZoneKind.GOV) {
        GovernmentZonesPanel(draft, onDraftChange, government, off, cityName = pack?.let { if (app.sabbaq.LocaleManager.isArabic()) it.name_ar else it.name_en },
            onOpenList = { listOpen = true })
    } else {
        AddedZonesCard(
            count = mine.size, activeCount = if (listOn) mine.count { it.active } else 0, exclude = isExclude,
            onOpen = { listOpen = true },
        )
        SabbaqButton(
            stringResource(if (isExclude) R.string.zp_add_exclude else R.string.zp_add_include),
            onClick = { editing = ZoneRef(exclude = isExclude, index = null) },
            icon = Icons.Outlined.Add,
            modifier = Modifier.testTag(if (isExclude) "zones-exclude-add" else "zones-include-add"),
        )
    }
    if (kind == ZoneKind.GO) SmartDestinationCondition(draft, errors, onDraftChange)
    Text(stringResource(R.string.zone_privacy_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    if (listOpen) {
        Dialog(onDismissRequest = { listOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize().testTag("zones-list-page"), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BackRow { listOpen = false }
                    if (kind == ZoneKind.GOV) {
                        SharedZonesCard(policy.zonesJson, draft, onDraftChange, startOpen = true) { viewing = it }
                    } else {
                        val list = mine
                        ZoneListCard(
                            exclude = isExclude, zones = list, listOn = listOn, farLimitKm = farLimit, error = error, warming = warming,
                            onListOn = { onDraftChange(if (isExclude) draft.copy(excludeZonesEnabled = it) else draft.copy(zonesEnabled = it)) },
                            onAdd = { listOpen = false; editing = ZoneRef(exclude = isExclude, index = null) },
                            onToggle = { i, on -> if (on && list[i].pending) warmThenActivate(isExclude, list[i]) else setActive(isExclude, i, on) },
                            onWarm = { warmThenActivate(isExclude, list[it]) },
                            onShowMap = { viewing = list[it] },
                            onNames = { naming = ZoneRef(isExclude, it) },
                            onEdit = { listOpen = false; editing = ZoneRef(isExclude, it) },
                            onDelete = { deleting = ZoneRef(isExclude, it) },
                        )
                    }
                }
            }
        }
    }

    editing?.let { ref ->
        val list = if (ref.exclude) exclude else include
        ZoneEditorDialog(
            initial = ref.index?.let { list.getOrNull(it) },
            initialExclude = ref.exclude,
            onDismiss = { editing = null },
            // Each page is one kind: no kind tabs in the editor (owner, 2026-11-09).
            kindChoice = false,
            onSave = { drawn, toExclude ->
                editing = null
                val before = ref.index?.let { list.getOrNull(it) }
                // A new or redrawn zone works at once; its street names are cached in the background.
                val redrawn = before == null || before.points != drawn.points || before.pending
                val zone = if (redrawn) drawn.copy(active = false, pending = false) else drawn
                var next = draft
                val from = list.toMutableList()
                if (ref.index != null && toExclude == ref.exclude) {
                    from[ref.index] = zone
                    next = next.withZones(ref.exclude, from)
                } else {
                    if (ref.index != null) { from.removeAt(ref.index); next = next.withZones(ref.exclude, from) }
                    next = next.withZones(toExclude, next.zones(toExclude) + zone)
                }
                // A first zone switches its list on: drawing it is the driver turning the condition on.
                if (toExclude && !next.excludeZonesEnabled && next.zones(true).size == 1) next = next.copy(excludeZonesEnabled = true)
                if (!toExclude && !next.zonesEnabled && next.zones(false).size == 1) next = next.copy(zonesEnabled = true)
                if (redrawn) {
                    val on = ZoneLimit.onSave(ZoneLimit.activeCount(next.zonesJson, next.excludeZonesJson), policy.maxActiveZones)
                    val l = next.zones(toExclude).toMutableList()
                    val k = l.indexOfFirst { it.points == zone.points }
                    if (on && k >= 0) { l[k] = l[k].copy(active = true); next = next.withZones(toExclude, l) }
                    notice = if (on) context.getString(R.string.zp_saved_on, zone.name) to false else limitText() to true
                }
                onDraftChange(next)
                if (redrawn) warmNames(zone)
            },
        )
    }
    deleting?.let { ref ->
        val list = if (ref.exclude) exclude else include
        val zone = ref.index?.let { list.getOrNull(it) }
        if (zone == null) { deleting = null; return@let }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.zone_delete)) },
            text = { Text(stringResource(R.string.zp_delete_q, zone.name.ifBlank { stringResource(R.string.zp_unnamed) })) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    // A deleted zone's names are no longer worth retrying.
                    ZoneStore.setNamesPending(ZoneCacheWarm.cornersKey(zone.corners()), false)
                    var next = draft.withZones(ref.exclude, list.toMutableList().also { it.removeAt(ref.index!!) })
                    // An empty list cannot stay on (it would fail validation and block every save).
                    if (ref.exclude && next.zones(true).isEmpty()) next = next.copy(excludeZonesEnabled = false)
                    if (!ref.exclude && next.zones(false).isEmpty()) next = next.copy(zonesEnabled = false)
                    onDraftChange(next)
                }, modifier = Modifier.testTag("zones-delete-confirm")) { Text(stringResource(R.string.zone_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.zone_cancel)) } },
        )
    }
    viewing?.let { zone ->
        val shared = ZoneJson.parse(policy.zonesJson).map { MapZone(it, true) }
        ZoneMapDialog(zone.name.ifBlank { stringResource(R.string.zp_unnamed) },
            include.map { MapZone(it, false) } + exclude.map { MapZone(it, true) } + shared, zone) { viewing = null }
    }
    naming?.let { ref ->
        val zone = (if (ref.exclude) exclude else include).getOrNull(ref.index ?: -1)
        if (zone == null) { naming = null; return@let }
        ZoneNamesDialog(zone, ref.exclude, draft, onDraftChange) { naming = null }
    }
}

/**
 * A map that only shows: the page's zones, fitted, over the driver's city. It does not move under the finger inside the
 * scrolling page (UX review 2026-11-09); a tap opens it full screen.
 */
@Composable
private fun ZonesOverviewMap(areas: List<MapArea>, modifier: Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()
    remember {
        map.editable = false
        map.moveTo(ZoneStore.driverLocation()?.let { GeoPoint(it[0], it[1]) } ?: GeoPoint(24.7136, 46.6753), 11.0, animate = false)
        true
    }
    LaunchedEffect(Unit) { MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }
    LaunchedEffect(areas) {
        map.setAreas(areas)
        val all = areas.flatMap { it.points }
        if (all.size >= 3) map.fit(all, animate = false)
    }
    Box(modifier) {
        SabbaqMap(map, Modifier.fillMaxSize())
        // Takes every touch, so a scroll over the map scrolls the page and a tap opens the full map.
        Box(Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.zk_map_open), onClick = onOpen))
        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.zk_map_open), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** The card under the map that opens the zones added to this page. */
@Composable
private fun AddedZonesCard(count: Int, activeCount: Int, exclude: Boolean, onOpen: () -> Unit) {
    val accent = if (exclude) ExcludeColor else IncludeColor
    Surface(
        shape = MaterialTheme.shapes.medium, color = accent.copy(alpha = 0.08f),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .clickable(onClickLabel = stringResource(R.string.zk_added_open), onClick = onOpen).testTag("zones-added-card"),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (exclude) Icons.Outlined.Block else Icons.Outlined.Place, contentDescription = null, tint = accent)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.zk_added_title), style = MaterialTheme.typography.titleSmall)
                Text(if (count == 0) stringResource(R.string.zk_added_none) else stringResource(R.string.zk_added_counts, count, activeCount),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.graphicsLayer { rotationZ = 180f })
        }
    }
}

/** The government page's switch (off by default) and the card that opens its places. */
@Composable
private fun GovernmentZonesPanel(
    draft: FilterDraft,
    onDraftChange: (FilterDraft) -> Unit,
    places: List<EditableZone>,
    off: Set<String>,
    cityName: String?,
    onOpenList: () -> Unit,
) {
    SabbaqCard(title = stringResource(R.string.zk_gov_switch), subtitle = stringResource(R.string.zk_gov_switch_sub), modifier = Modifier.testTag("zones-gov-card")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (draft.governmentZones) R.string.zk_gov_on else R.string.zk_gov_off), style = MaterialTheme.typography.titleSmall,
                color = if (draft.governmentZones) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            RiskySwitch(checked = draft.governmentZones, risk = Risk.READY_ZONES, label = stringResource(R.string.zk_gov_title),
                modifier = Modifier.testTag("zones-gov-switch"),
                onCheckedChange = { onDraftChange(draft.copy(governmentZones = it, globalZonesOptOut = false)) })
        }
    }
    val onCount = if (draft.governmentZones) places.count { SharedZones.key(it.city, it.name) !in off } else 0
    Surface(
        shape = MaterialTheme.shapes.medium, color = Color(0xFF2563EB).copy(alpha = 0.08f),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2563EB).copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .clickable(onClickLabel = stringResource(R.string.zk_added_open), onClick = onOpenList).testTag("zones-gov-places"),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Map, contentDescription = null, tint = Color(0xFF2563EB))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.zk_gov_places, cityName ?: stringResource(R.string.zk_gov_no_city)), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.zk_added_counts, places.size, onCount), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.graphicsLayer { rotationZ = 180f })
        }
    }
}

/**
 * «خيارات المناطق المتقدمة» on «طلبات تناسبك» (owner, 2026-11-09, moved from the old zones page): what an order
 * with an unknown destination does for each list, the fine settings, the limit, and the zones diagnosis.
 */
@Composable
internal fun ZoneAdvancedCard(draft: FilterDraft, errors: Map<String, String>, onDraftChange: (FilterDraft) -> Unit) {
    val policy by ZonePolicyRepository.policy.collectAsState()
    var diagnosing by remember { mutableStateOf(false) }
    var moreOpen by rememberSaveable { mutableStateOf(errors.keys.any { it in ZONE_ADVANCED_KEYS }) }
    SabbaqCard(style = SabbaqCardStyle.Muted, 
        title = stringResource(R.string.zp_more_title),
        subtitle = stringResource(R.string.zp_more_sub),
        icon = Icons.Outlined.Tune,
        modifier = Modifier.testTag("zones-settings"),
    ) {
        TextButton(onClick = { moreOpen = !moreOpen }, modifier = Modifier.testTag("zones-more-toggle")) {
            Text(stringResource(if (moreOpen) R.string.zone_adv_hide else R.string.zone_adv_show))
        }
        if (moreOpen) {
            if (draft.zonesEnabled) {
                UnknownDestinationChoice(
                    title = stringResource(R.string.zp_unknown_include_title),
                    reject = draft.zonesRejectOnUnknown,
                    acceptLabel = stringResource(R.string.zp_unknown_accept),
                    explanation = stringResource(if (draft.zonesRejectOnUnknown) R.string.zp_unknown_reject_b else R.string.zp_unknown_accept_b),
                    tag = "zones-unknown",
                ) { onDraftChange(draft.copy(zonesRejectOnUnknown = it)) }
                SwitchLine(stringResource(R.string.zone_on_the_way), draft.zonesOnTheWay, "zones-on-the-way") { onDraftChange(draft.copy(zonesOnTheWay = it)) }
            }
            if (draft.excludeZonesEnabled) {
                UnknownDestinationChoice(
                    title = stringResource(R.string.zp_unknown_exclude_title),
                    reject = draft.excludeZonesRejectOnUnknown,
                    acceptLabel = stringResource(R.string.zp_unknown_accept_alert),
                    explanation = stringResource(if (draft.excludeZonesRejectOnUnknown) R.string.zone_exclude_reject_unknown else R.string.zp_unknown_accept_alert_b),
                    tag = "zones-exclude-unknown",
                ) { onDraftChange(draft.copy(excludeZonesRejectOnUnknown = it)) }
            }
            ZoneFineSettings(draft, errors, onDraftChange)
            if (policy.maxActiveZones > 0) {
                Text(stringResource(R.string.zp_limit_note, policy.maxActiveZones), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SabbaqButton(
                stringResource(R.string.zp_diag_open),
                onClick = { diagnosing = true },
                style = SabbaqButtonStyle.Secondary,
                modifier = Modifier.testTag("zones-diagnose"),
            )
        }
    }
    if (diagnosing) ZoneDiagnosisDialog(draft) { diagnosing = false }
}

@Composable
private fun BackRow(onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = stringResource(R.string.zp_back), onClick = onBack)
            .heightIn(min = 48.dp)
            .testTag("zones-back"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Auto-mirrored: points left in English, right in Arabic (the way back in each).
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null)
        Text(stringResource(R.string.zp_back), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** What the engine does with an order whose destination cannot be placed, for one list. */
@Composable
private fun UnknownDestinationChoice(
    title: String,
    reject: Boolean,
    acceptLabel: String,
    explanation: String,
    tag: String,
    onReject: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SabbaqChip(selected = reject, onClick = { onReject(true) }, label = { Text(stringResource(R.string.zp_unknown_reject)) },
                modifier = Modifier.weight(1f).testTag("$tag-reject"))
            SabbaqChip(selected = !reject, onClick = { onReject(false) }, label = { Text(acceptLabel) },
                modifier = Modifier.weight(1f).testTag("$tag-accept"))
        }
        Text(explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One list of zones as a card: green for the places the driver wants orders to end in, red for
 * the places to avoid. Its switch makes the list a condition; every zone is one row.
 */
@Composable
private fun ZoneListCard(
    exclude: Boolean,
    zones: List<EditableZone>,
    listOn: Boolean,
    farLimitKm: Double,
    error: String?,
    warming: List<GeoPoint>?,
    onListOn: (Boolean) -> Unit,
    onAdd: () -> Unit,
    onToggle: (Int, Boolean) -> Unit,
    onWarm: (Int) -> Unit,
    onShowMap: (Int) -> Unit,
    onNames: (Int) -> Unit,
    onEdit: (Int) -> Unit,
    onDelete: (Int) -> Unit,
) {
    val accent = if (exclude) ExcludeColor else IncludeColor
    val listTag = if (exclude) "zones-exclude" else "zones-include"
    SabbaqCard(
        title = stringResource(if (exclude) R.string.zone_exclude_title else R.string.zone_include_title),
        subtitle = stringResource(if (exclude) R.string.zone_exclude_sub else R.string.zone_include_sub),
        icon = if (exclude) Icons.Outlined.Block else Icons.Outlined.Place,
        modifier = Modifier.testTag("$listTag-card"),
    ) {
        if (zones.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (listOn) accent else MaterialTheme.colorScheme.outline))
                Text(stringResource(if (listOn) R.string.zp_list_on else R.string.zp_list_off), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f))
                Switch(checked = listOn, onCheckedChange = onListOn, modifier = Modifier.testTag("$listTag-switch"))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (zones.isEmpty()) {
            Text(stringResource(if (exclude) R.string.zp_empty_exclude else R.string.zp_empty_include),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        zones.forEachIndexed { i, zone ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val km = distanceKm(zone)
            ZoneRow(zone, accent, listOn, km?.takeIf { it > farLimitKm }, km, warming == zone.points,
                { onToggle(i, it) }, { onWarm(i) }, { onShowMap(i) }, { onNames(i) }, { onEdit(i) }, { onDelete(i) },
                tag = (if (exclude) "zone-exclude-" else "zone-include-") + i)
        }
        SabbaqButton(
            stringResource(if (exclude) R.string.zp_add_exclude else R.string.zp_add_include),
            onClick = onAdd,
            style = SabbaqButtonStyle.Secondary,
            icon = Icons.Outlined.Add,
            modifier = Modifier.testTag("$listTag-add"),
        )
    }
}

/** One zone: its colour, name and state, its switch, and its other actions in one menu. */
@Composable
private fun ZoneRow(
    zone: EditableZone,
    accent: Color,
    listOn: Boolean,
    farKm: Double?,
    km: Double?,
    warmingNow: Boolean,
    onToggle: (Boolean) -> Unit,
    onWarm: () -> Unit,
    onShowMap: () -> Unit,
    onNames: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    tag: String,
) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.heightIn(min = 52.dp)) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(if (zone.active && listOn) accent else MaterialTheme.colorScheme.outline))
            Column(Modifier.weight(1f)) {
                Text(zone.name.ifBlank { stringResource(R.string.zp_unnamed) }, style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val state = when {
                    warmingNow -> stringResource(R.string.zp_state_preparing)
                    zone.pending -> stringResource(R.string.zp_pending)
                    farKm != null -> stringResource(R.string.zp_far, farKm.toInt())
                    zone.active -> stringResource(R.string.zp_state_on)
                    else -> stringResource(R.string.zp_state_off)
                }
                Text(if (km != null && farKm == null) stringResource(R.string.zp_state_corners_km, state, zone.points.size, Math.round(km).toInt())
                    else stringResource(R.string.zp_state_corners, state, zone.points.size), style = MaterialTheme.typography.bodySmall,
                    color = if (zone.pending || farKm != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = if (zone.pending) Modifier.testTag("$tag-pending") else Modifier)
            }
            Switch(checked = zone.active, onCheckedChange = onToggle, enabled = !(warmingNow && zone.pending), modifier = Modifier.testTag("$tag-switch"))
            // The reference keeps «edit» on the row itself; the rarer actions stay in the menu.
            IconButton(onClick = onEdit, modifier = Modifier.testTag("$tag-quick-edit")) {
                Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.zp_edit))
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("$tag-menu")) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.zp_zone_actions))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.zp_show_map)) },
                        leadingIcon = { Icon(Icons.Outlined.Map, contentDescription = null) },
                        onClick = { menu = false; onShowMap() }, modifier = Modifier.testTag("$tag-map"))
                    DropdownMenuItem(text = { Text(stringResource(R.string.zp_edit)) },
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        onClick = { menu = false; onEdit() }, modifier = Modifier.testTag("$tag-edit"))
                    DropdownMenuItem(text = { Text(stringResource(R.string.zp_suggest_words)) },
                        leadingIcon = { Icon(Icons.Outlined.TextFields, contentDescription = null) },
                        onClick = { menu = false; onNames() }, modifier = Modifier.testTag("$tag-names"))
                    DropdownMenuItem(text = { Text(stringResource(R.string.zone_delete), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() }, modifier = Modifier.testTag("$tag-delete"))
                }
            }
        }
        if (zone.pending && !warmingNow) {
            TextButton(onClick = onWarm, modifier = Modifier.align(Alignment.End).testTag("$tag-warm")) {
                Text(stringResource(R.string.zp_warm_now))
            }
        }
    }
}

/**
 * The reference's zone editor: the zone's name (or one suggested from the map), its kind, a place
 * search, and the map. A tap adds a corner, a corner can be dragged, and a tap on a corner
 * removes it; undo, clear and «موقعي» sit above the map. Saved with at least three corners.
 */
@Composable
internal fun ZoneEditorDialog(
    initial: EditableZone?,
    initialExclude: Boolean,
    onDismiss: () -> Unit,
    onSave: (EditableZone, exclude: Boolean) -> Unit,
    initialQuery: String = "",
    /** The administration's shared zones are always exclusions: no kind to choose. */
    kindChoice: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var aliasText by rememberSaveable { mutableStateOf(initial?.aliases.orEmpty().joinToString("، ")) }
    val aliases = { app.sabbaq.core.engine.zones.ZoneAliases.clean(aliasText.split(',', '،', '\n')) }
    var exclude by rememberSaveable { mutableStateOf(initialExclude) }
    val points = rememberSaveable(saver = PointsSaver) { mutableStateListOf<GeoPoint>().apply { initial?.points?.let(::addAll) } }
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var suggestions by remember { mutableStateOf<List<CityPlace>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    // The last finished search found nothing: said under the field, never an empty silence.
    var nothingFound by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<CityPlace?>(null) }
    var here by remember { mutableStateOf<GeoPoint?>(null) }
    var busy by remember { mutableStateOf(false) }
    val city by CityIndexStore.city.collectAsState()
    // A zone outside the stored city opens on the whole map; otherwise the map stays on the city.
    var wholeMap by remember {
        mutableStateOf(initial?.points?.let { p ->
            val c = MapPackStore.cityBox(context) ?: CityIndexStore.city.value?.box
            c != null && !c.contains(p.sumOf { it.latitude } / p.size, p.sumOf { it.longitude } / p.size)
        } ?: false)
    }
    val unnamed = stringResource(R.string.zp_unnamed)
    val pointsNeeded = stringResource(R.string.zp_points_needed)
    val notFound = stringResource(R.string.zp_search_none)
    val noOutline = stringResource(R.string.zp_no_outline)
    val squareDrawn = stringResource(R.string.zp_square_drawn)
    val noFix = stringResource(R.string.zp_no_fix)

    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()

    fun redraw() {
        map.setDraft(points.toList(), if (exclude) "#dc2828" else "#1e9650", if (exclude) "#c81e1e" else "#148246")
        map.setPins(listOfNotNull(here?.let { it to "#1a73e8" }, picked?.points?.firstOrNull()?.let { GeoPoint(it[0], it[1]) to "#f29900" }))
    }

    remember {
        map.editable = true
        map.onTap = { p -> points += p; error = null; redraw() }
        map.onCornerMoved = { i, p -> if (i < points.size) points[i] = p; redraw() }
        map.onCornerRemoved = { i -> if (i < points.size) points.removeAt(i); redraw() }
        val start = initial?.points?.takeIf { it.isNotEmpty() }
        if (start != null) map.fit(start, animate = false)
        else map.moveTo(ZoneStore.driverLocation()?.let { GeoPoint(it[0], it[1]) } ?: GeoPoint(24.7136, 46.6753), 13.0, animate = false)
        redraw()
        true
    }

    LaunchedEffect(Unit) { CityIndexStore.ensure(context); MapPackStore.ensure(context) }
    // A finished download switches the map to the offline city.
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }
    // The map stays on the driver's city (the offline map's box, else the names index's) unless
    // «كل الخريطة» is on.
    LaunchedEffect(city, wholeMap, packStatus) {
        val box = MapPackStore.cityBox(context) ?: city?.box
        if (box != null && !wholeMap) {
            map.restrictTo(box)
            map.center()?.let { c ->
                if (!box.contains(c.latitude, c.longitude)) map.moveTo(GeoPoint((box.north + box.south) / 2, (box.east + box.west) / 2), 11.0, animate = false)
            }
        } else {
            map.restrictTo(null)
        }
    }
    // Type-ahead: the downloaded city answers at once; Photon is asked after a short pause.
    LaunchedEffect(query) {
        nothingFound = false
        val q = query.trim()
        if (q.length < 2 || q == picked?.name) { suggestions = emptyList(); searching = false; return@LaunchedEffect }
        val local = CityIndexStore.suggestLocal(q)
        suggestions = local
        if (local.size < 5) {
            delay(450L)
            searching = true
            try {
                val remote = CityIndexStore.suggestRemote(q)
                suggestions = (local + remote).distinctBy { DecisionEngine.fold(it.names.last()) }.take(8)
                nothingFound = suggestions.isEmpty()
            } finally {
                searching = false
            }
        }
    }

    fun fill(zoneName: String, corners: List<DoubleArray>) {
        points.clear()
        corners.forEach { points += GeoPoint(it[0], it[1]) }
        if (name.isBlank()) name = zoneName.substringBefore('،').trim().take(60)
        error = null
        redraw()
        if (points.size >= 3) map.fit(points.toList())
    }

    /**
     * The place picked from the search becomes the zone at once, ready to save: its name, and its
     * boundary (the stored district outline, else the map services), or a square around it the
     * driver can adjust when no boundary is mapped (owner, 2026-10-31: picking a place and then
     * being asked for a name and corners).
     */
    fun pick(p: CityPlace) {
        picked = p
        suggestions = emptyList()
        query = p.name
        if (name.isBlank()) name = p.name.substringBefore('،').trim().take(60)
        error = null
        val at = p.points.first()
        map.moveTo(GeoPoint(at[0], at[1]), if (p.kind == CityIndex.DISTRICT) 14.0 else 16.0)
        redraw()
        if (points.isNotEmpty()) return
        busy = true
        scope.launch {
            val label = p.name.substringBefore('،').trim()
            val found = when {
                p.kind != CityIndex.DISTRICT -> CityIndexStore.Outline.NotMapped
                p.osm != null -> CityIndexStore.outlineOf(context, p.osm!!, label, at[0], at[1])
                else -> CityIndexStore.localDistrict(context, at[0], at[1])?.let { CityIndexStore.Outline.Found(it.ring) }
                    ?: CityIndexStore.Outline.NotMapped
            }
            busy = false
            if (picked !== p || points.isNotEmpty()) return@launch
            if (found is CityIndexStore.Outline.Found) {
                fill(p.name, found.corners)
            } else {
                fill(p.name, ZoneCacheWarm.box(at[0], at[1], if (p.kind == CityIndex.DISTRICT) 0.8 else 0.3))
                error = squareDrawn.format(label)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (initial == null) R.string.zp_new_zone else R.string.zp_edit_zone),
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.zone_cancel)) }
                }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (kindChoice) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SabbaqChip(selected = !exclude, onClick = { exclude = false; redraw() }, label = { Text(stringResource(R.string.zp_kind_include)) },
                            modifier = Modifier.weight(1f).testTag("zone-kind-include"))
                        SabbaqChip(selected = exclude, onClick = { exclude = true; redraw() }, label = { Text(stringResource(R.string.zp_kind_exclude)) },
                            modifier = Modifier.weight(1f).testTag("zone-kind-exclude"))
                    }
                    OutlinedTextField(
                        value = query, onValueChange = { query = it.take(80); picked = null; error = null },
                        placeholder = { Text(stringResource(R.string.zp_search)) }, singleLine = true,
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = ""; picked = null; suggestions = emptyList(); redraw() }) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.zp_clear))
                            }
                        },
                        // Always present, so the field (and the map under it) never changes height mid-search.
                        supportingText = {
                            when {
                                searching -> Text(stringResource(R.string.zp_searching))
                                nothingFound -> Text(stringResource(R.string.zp_search_none), modifier = Modifier.testTag("zone-search-none"))
                                else -> Text("")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            suggestions.firstOrNull()?.let { pick(it); return@KeyboardActions }
                            if (query.isBlank() || searching) return@KeyboardActions
                            searching = true
                            scope.launch {
                                val found = GeocodeWorker.searchPlaces(context, query.trim())
                                searching = false
                                found.firstOrNull()?.let { (label, p) -> pick(CityPlace(listOf(label), CityIndex.LANDMARK, listOf(p))) }
                                    ?: run { error = notFound }
                            }
                        }),
                        modifier = Modifier.fillMaxWidth().testTag("zone-search"),
                    )
                    suggestions.forEach { p ->
                        Row(Modifier.fillMaxWidth().clickable { pick(p) }.padding(vertical = 6.dp).testTag("zone-suggestion"),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(if (p.kind == CityIndex.LANDMARK) Icons.Outlined.Place else Icons.Outlined.Search, contentDescription = null,
                                modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(stringResource(when (p.kind) { CityIndex.DISTRICT -> R.string.zp_kind_district; CityIndex.ROAD -> R.string.zp_kind_road; else -> R.string.zp_kind_landmark }),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    MapPackLine(packStatus)
                    city?.let { c ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SabbaqChip(selected = !wholeMap, onClick = { wholeMap = false }, label = { Text(stringResource(R.string.zp_city_map, c.name)) },
                                modifier = Modifier.testTag("zone-city-map"))
                            SabbaqChip(selected = wholeMap, onClick = { wholeMap = true }, label = { Text(stringResource(R.string.zp_whole_map)) },
                                modifier = Modifier.testTag("zone-whole-map"))
                        }
                    }
                }
                // The hint on its own line: beside four buttons it wrapped into a narrow column on a 360 dp phone.
                Text(stringResource(R.string.zp_tap_hint, points.size), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { if (points.isNotEmpty()) points.removeAt(points.lastIndex); redraw() }, enabled = points.isNotEmpty(),
                        modifier = Modifier.testTag("zone-undo")) { Text(stringResource(R.string.zone_undo)) }
                    TextButton(onClick = { points.clear(); redraw() }, enabled = points.isNotEmpty(),
                        modifier = Modifier.testTag("zone-clear")) { Text(stringResource(R.string.zp_clear)) }
                    TextButton(enabled = !busy, modifier = Modifier.testTag("zone-my-district"), onClick = {
                        busy = true
                        scope.launch {
                            val f = CityIndexStore.freshLocation(context)
                            val district = f?.let { fix ->
                                CityIndexStore.localDistrict(context, fix[0], fix[1])?.let { it.name to it.ring }
                                    ?: CityIndexStore.districtAt(fix[0], fix[1])
                            }
                            busy = false
                            when {
                                f == null -> error = noFix
                                district == null || district.second.size < 3 -> {
                                    here = GeoPoint(f[0], f[1]); map.moveTo(GeoPoint(f[0], f[1]), 15.0); redraw()
                                    error = noOutline
                                }
                                else -> { here = GeoPoint(f[0], f[1]); fill(district.first, district.second) }
                            }
                        }
                    }) { Text(stringResource(R.string.zp_my_district)) }
                    IconButton(enabled = !busy, modifier = Modifier.testTag("zone-my-location"), onClick = {
                        busy = true
                        scope.launch {
                            val f = CityIndexStore.freshLocation(context)
                            busy = false
                            if (f == null) error = noFix
                            else { here = GeoPoint(f[0], f[1]); map.moveTo(GeoPoint(f[0], f[1]), 15.0); redraw() }
                        }
                    }) { Icon(Icons.Outlined.MyLocation, contentDescription = stringResource(R.string.zp_my_location)) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SabbaqMap(map, Modifier.fillMaxSize().testTag("zone-map"))
                    if (map.loadFailed) {
                        Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.align(Alignment.Center).padding(24.dp)) {
                            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.zp_map_failed), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = { map.loadStyle(context) }) { Text(stringResource(R.string.zp_map_retry)) }
                            }
                        }
                    }
                }
                // The administration's shared zones go through the server's own zone rules, which do not know aliases.
                if (kindChoice) OutlinedTextField(
                    value = aliasText, onValueChange = { aliasText = it.take(400) },
                    label = { Text(stringResource(R.string.zp_aliases)) },
                    supportingText = { Text(stringResource(R.string.zp_aliases_help)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("zone-aliases"),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.zone_cancel)) }
                    Button(enabled = !busy, onClick = {
                        when {
                            points.size < 3 -> error = pointsNeeded
                            name.isNotBlank() -> onSave(EditableZone(name.trim(), initial?.active ?: true, points.toList(), aliases = aliases()), exclude)
                            // No name typed: the place it was drawn from, else the place at its centre.
                            else -> {
                                busy = true
                                scope.launch {
                                    val c = GeoPoint(points.sumOf { it.latitude } / points.size, points.sumOf { it.longitude } / points.size)
                                    val derived = picked?.name?.substringBefore('،')?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: GeocodeWorker.placeName(context, c.latitude, c.longitude)?.trim()?.takeIf { it.isNotEmpty() }
                                    busy = false
                                    // Never refused for a name: the field is gone (owner, 2026-10-31), so a zone
                                    // with no place name around it still saves under a plain one.
                                    name = (derived ?: unnamed).take(60)
                                    onSave(EditableZone(name, initial?.active ?: true, points.toList(), aliases = aliases()), exclude)
                                }
                            }
                        }
                    }, modifier = Modifier.testTag("zone-save")) { Text(stringResource(R.string.zp_save_zone)) }
                }
            }
        }
    }
}
