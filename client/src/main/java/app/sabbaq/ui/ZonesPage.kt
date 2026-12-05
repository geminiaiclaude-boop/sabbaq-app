package app.sabbaq.ui

import app.sabbaq.Settings
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import app.sabbaq.ui.map.MapFailedNotice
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import app.sabbaq.ui.map.hereBox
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

/** Whether the zone editor holds something the driver would lose by closing it: drawn corners, a name or other names. */
internal object ZoneEditorDraft {
    fun changed(initial: EditableZone?, name: String, points: List<GeoPoint>, aliases: List<String>): Boolean =
        if (initial == null) points.isNotEmpty() || name.isNotBlank() || aliases.isNotEmpty()
        else name.trim() != initial.name.trim() || points != initial.points || aliases != initial.aliases
}

/** The zone search's empty answer: «nothing found» only when the phone could ask; offline it is «unreachable». */
internal object SearchOutcome {
    /** Nothing to show and the phone is offline, or online but the search server gave no answer (ui review #22). */
    fun unreachable(empty: Boolean, online: Boolean, reached: Boolean = true): Boolean = empty && (!online || !reached)
}

internal fun FilterDraft.zones(exclude: Boolean): List<EditableZone> = ZoneJson.parse(if (exclude) excludeZonesJson else zonesJson)

internal fun FilterDraft.withZones(exclude: Boolean, zones: List<EditableZone>): FilterDraft =
    if (exclude) copy(excludeZonesJson = ZoneJson.write(zones)) else copy(zonesJson = ZoneJson.write(zones))

/** Kilometres from the driver's last saved position to the zone's centre, or null when either is unknown. */
internal fun distanceKm(zone: EditableZone): Double? {
    val me = ZoneStore.driverLocation() ?: return null
    return ZoneGeo.centreKm(zone.points.map { doubleArrayOf(it.latitude, it.longitude) }, me[0], me[1])
}

/** The three zone pages opened from «شروط القيادة» (owner, 2026-11-09): where to go, what to avoid, government places. */
enum class ZoneKind { GO, AVOID, GOV }

/**
 * One zone page (owner, 2026-11-09, replacing the single «الأماكن والمناطق» page). «أذهب إليها» and «أتجنبها» are
 * what the list is for and its content on the page (owner, 2026-11-10): the switch, the zones and the add button;
 * the drawing map opens from «أضف». The ready-zones page is the list of the administration's places in the driver's
 * city itself, each with its switch (off by default) and its map (owner, 2026-11-19).
 */
@Composable
internal fun ZoneKindPage(
    kind: ZoneKind,
    draft: FilterDraft,
    errors: Map<String, String>,
    onDraftChange: (FilterDraft) -> Unit,
) {
    var editing by rememberSaveable(stateSaver = ZoneRefSaver) { mutableStateOf<ZoneRef?>(null) }
    var deleting by remember { mutableStateOf<ZoneRef?>(null) }
    var viewing by remember { mutableStateOf<EditableZone?>(null) }
    var naming by remember { mutableStateOf<ZoneRef?>(null) }
    var askUnknown by remember { mutableStateOf<Boolean?>(null) }
    var warming by remember { mutableStateOf<List<GeoPoint>?>(null) }
    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val activating by ZoneActivation.warming.collectAsState()
    val activationNotice by ZoneActivation.notice.collectAsState()
    // A finished activation (applied by the driver panel) says its result here, even after the driver came back.
    LaunchedEffect(activationNotice) { activationNotice?.let { notice = it; ZoneActivation.notice.value = null } }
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

    /**
     * The reference's activation: the zone waits switched off while its streets and places are cached, then switches on.
     * It runs outside the page (ZoneActivation), so leaving the page no longer leaves the zone off.
     */
    fun warmThenActivate(isEx: Boolean, zone: EditableZone) {
        if (warming != null || activating != null) return
        if (ZoneActivation.start(isEx, zone)) notice = context.getString(R.string.zp_warming, zone.name) to false
    }

    /** Caches a just-saved zone's street names in the background; the zone already works meanwhile. */
    fun warmNames(zone: EditableZone) {
        warming = zone.points
        ZoneWarmer.warmUntilDone(zone.corners()) { result ->
            scope.launch {
                if (warming == zone.points) warming = null
                // The fetch retries by itself (ZoneWarmer.warmUntilDone); no failure message for the driver (owner,
                // 2026-11-11), and the «saved and on» line stays (F-05: a first attempt still retrying wiped it at once).
                if (!ZoneCacheWarm.warmDone(result.ok, result.complete)) return@launch
                notice = if (result.names > 0) context.getString(R.string.zp_warm_done, zone.name, result.names) to false
                    else context.getString(R.string.zp_warm_empty, zone.name) to true
            }
        }
    }

    val mine = if (isExclude) exclude else include
    val listOn = if (isExclude) draft.excludeZonesEnabled else draft.zonesEnabled
    SabbaqPageHeader(
        stringResource(when (kind) { ZoneKind.GO -> R.string.zone_include_title; ZoneKind.AVOID -> R.string.zone_exclude_title; ZoneKind.GOV -> R.string.zk_gov_title }),
        stringResource(when (kind) { ZoneKind.GO -> R.string.zk_go_intro; ZoneKind.AVOID -> R.string.zk_avoid_intro; ZoneKind.GOV -> R.string.zk_gov_intro }),
    )
    // The ready places are the driver's city's: without location there is no city, so the notice is shown here too (H-09).
    ZoneLocationNotice(draft, forCity = kind == ZoneKind.GOV)
    notice?.let { (text, warn) ->
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("zones-notice"),
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }
    val error = errors[if (isExclude) "excludeZones" else "zones"]
    if (kind != ZoneKind.GOV && error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    // A list that can no longer be read accepts offers as if it were off (audit 32-07); the driver is told to draw it again.
    if (kind != ZoneKind.GOV) {
        val integrity = app.sabbaq.core.engine.zones.ZoneIntegrity.of(if (isExclude) draft.excludeZonesJson else draft.zonesJson)
        if (integrity == app.sabbaq.core.engine.zones.ZoneIntegrity.CORRUPT || integrity == app.sabbaq.core.engine.zones.ZoneIntegrity.PARTIAL) {
            Text(stringResource(if (integrity == app.sabbaq.core.engine.zones.ZoneIntegrity.CORRUPT) R.string.zp_list_broken else R.string.zp_list_partly_broken),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("zones-broken"))
        }
    }

    // «أذهب إليها» and «أتجنبها» are information and content (owner, 2026-11-10): no map on the page; the map opens only
    // from the add button (the drawing editor) or a zone's «عرض على الخريطة», and saving comes back here. «المناطق الجاهزة»
    // is its city's places list itself (owner, 2026-11-19: the overview page before it served nothing): each place
    // has its switch and its own map.

    if (kind == ZoneKind.GOV) {
        SharedZonesCard(policy.zonesJson, draft, onDraftChange, categoriesJson = policy.categoriesJson) { viewing = it }
    } else {
        // The zones themselves on the page, with the list's switch and the add button.
        val list = mine
        ZoneListCard(
            exclude = isExclude, zones = list, listOn = listOn, farLimitKm = farLimit, error = error, warming = warming ?: activating,
            onListOn = {
                onDraftChange(if (isExclude) draft.copy(excludeZonesEnabled = it) else draft.copy(zonesEnabled = it))
                // The first time a list goes on, the choice for a destination Sabbaq cannot place is asked there and then
                // (audit 31-08), instead of waiting folded under «more options».
                if (it && !Settings.unknownPolicyAsked(isExclude)) askUnknown = isExclude
            },
            onAdd = { editing = ZoneRef(exclude = isExclude, index = null) },
            onToggle = { i, on -> if (on && list[i].pending) warmThenActivate(isExclude, list[i]) else setActive(isExclude, i, on) },
            onWarm = { warmThenActivate(isExclude, list[it]) },
            onShowMap = { viewing = list[it] },
            onNames = { naming = ZoneRef(isExclude, it) },
            onEdit = { editing = ZoneRef(isExclude, it) },
            onDelete = { deleting = ZoneRef(isExclude, it) },
        )
    }
    askUnknown?.let { exclude ->
        val close = { Settings.markUnknownPolicyAsked(exclude); askUnknown = null }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.zp_unknown_ask_title)) },
            text = {
                if (exclude) UnknownDestinationChoice(
                    title = stringResource(R.string.zp_unknown_exclude_title), reject = draft.excludeZonesRejectOnUnknown,
                    acceptLabel = stringResource(R.string.zp_unknown_accept_alert),
                    explanation = stringResource(if (draft.excludeZonesRejectOnUnknown) R.string.zone_exclude_reject_unknown else R.string.zp_unknown_accept_alert_b),
                    tag = "zones-exclude-unknown-ask",
                ) { onDraftChange(draft.copy(excludeZonesRejectOnUnknown = it)) }
                else UnknownDestinationChoice(
                    title = stringResource(R.string.zp_unknown_include_title), reject = draft.zonesRejectOnUnknown,
                    acceptLabel = stringResource(R.string.zp_unknown_accept),
                    explanation = stringResource(if (draft.zonesRejectOnUnknown) R.string.zp_unknown_reject_b else R.string.zp_unknown_accept_b),
                    tag = "zones-unknown-ask",
                ) { onDraftChange(draft.copy(zonesRejectOnUnknown = it)) }
            },
            confirmButton = { TextButton(onClick = close, modifier = Modifier.testTag("zones-unknown-ask-done")) { Text(stringResource(R.string.zp_unknown_ask_done)) } },
        )
    }
    if (kind == ZoneKind.GO) SmartDestinationCondition(draft, errors, onDraftChange)
    Text(stringResource(R.string.zone_privacy_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    editing?.let { ref ->
        val list = if (ref.exclude) exclude else include
        ZoneEditorDialog(
            initial = ref.index?.let { list.getOrNull(it) },
            initialExclude = ref.exclude,
            onDismiss = { editing = null },
            // Each page is one kind: the editor has no kind tabs (owner, 2026-11-09).
            onSave = { drawn, toExclude ->
                editing = null
                // The conditions as they are now, not as when the editor opened (audit 28 H-10: a zone switched on or
                // saved meanwhile was overwritten), and the zone found again by its corners, since the list may have moved.
                val original = ref.index?.let { list.getOrNull(it) }
                var next = latestDraft
                val from = next.zones(ref.exclude).toMutableList()
                val at = original?.let { o -> from.indexOfFirst { it.points == o.points } }?.takeIf { it >= 0 }
                val before = at?.let { from[it] }
                // A new or redrawn zone works at once; its street names are cached in the background.
                val redrawn = before == null || before.points != drawn.points || before.pending
                val zone = if (redrawn) drawn.copy(active = false, pending = false) else drawn
                if (at != null && toExclude == ref.exclude) {
                    from[at] = zone
                    next = next.withZones(ref.exclude, from)
                } else {
                    if (at != null) { from.removeAt(at); next = next.withZones(ref.exclude, from) }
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
                latestChange(next)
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
                    // From the conditions as they are now, the zone found by its corners (H-10).
                    val current = latestDraft.zones(ref.exclude)
                    val at = current.indexOfFirst { it.points == zone.points }
                    if (at < 0) return@TextButton
                    var next = latestDraft.withZones(ref.exclude, current.toMutableList().also { it.removeAt(at) })
                    // An empty list cannot stay on (it would fail validation and block every save).
                    if (ref.exclude && next.zones(true).isEmpty()) next = next.copy(excludeZonesEnabled = false)
                    if (!ref.exclude && next.zones(false).isEmpty()) next = next.copy(zonesEnabled = false)
                    latestChange(next)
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
        // The add button sits above the zones themselves (owner, 2026-11-10).
        SabbaqButton(
            stringResource(if (exclude) R.string.zp_add_exclude else R.string.zp_add_include),
            onClick = onAdd,
            style = SabbaqButtonStyle.Secondary,
            icon = Icons.Outlined.Add,
            modifier = Modifier.testTag("$listTag-add"),
        )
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
                tag = (if (exclude) "zone-exclude-" else "zone-include-") + i, suggestable = exclude)
        }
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
    suggestable: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var sent by remember { mutableStateOf<Boolean?>(null) }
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
                    // An avoided area offered to the ready places, by its centre only and only when the driver asks
                    // (audit 31-23): no name, no account; the administration sees a spot once 5 drivers offered it.
                    if (suggestable) DropdownMenuItem(text = { Text(stringResource(R.string.zp_suggest_ready)) },
                        leadingIcon = { Icon(Icons.Outlined.Map, contentDescription = null) },
                        onClick = { menu = false; asking = true }, modifier = Modifier.testTag("$tag-suggest"))
                    DropdownMenuItem(text = { Text(stringResource(R.string.zone_delete), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() }, modifier = Modifier.testTag("$tag-delete"))
                }
                if (asking) AlertDialog(
                    onDismissRequest = { asking = false },
                    title = { Text(stringResource(R.string.zp_suggest_ready)) },
                    text = { Text(stringResource(R.string.zp_suggest_ready_body)) },
                    confirmButton = { TextButton(onClick = {
                        asking = false
                        val city = app.sabbaq.service.maps.MapPackStore.currentCity(context)?.id
                        val c = zone.points.takeIf { it.isNotEmpty() }?.let { pts -> pts.sumOf { it.latitude } / pts.size to pts.sumOf { it.longitude } / pts.size }
                        if (city == null || c == null) { sent = false; return@TextButton }
                        scope.launch {
                            sent = app.sabbaq.network.SupabaseClient.rpcRaw("submit_anonymous_avoid_suggestion", kotlinx.serialization.json.buildJsonObject {
                                put("p_city", kotlinx.serialization.json.JsonPrimitive(city))
                                put("p_lat", kotlinx.serialization.json.JsonPrimitive(c.first)); put("p_lng", kotlinx.serialization.json.JsonPrimitive(c.second))
                            }).isSuccess
                        }
                    }) { Text(stringResource(R.string.zp_suggest_ready_send)) } },
                    dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.ss_cancel)) } },
                )
                sent?.let { ok -> LaunchedEffect(ok) { android.widget.Toast.makeText(context,
                    if (ok) context.getString(R.string.zp_suggest_ready_done) else context.getString(R.string.ra_failed), android.widget.Toast.LENGTH_SHORT).show(); sent = null } }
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZoneEditorDialog(
    initial: EditableZone?,
    initialExclude: Boolean,
    onDismiss: () -> Unit,
    onSave: (EditableZone, exclude: Boolean) -> Unit,
    /**
     * The other names of the place (ZoneAliases). The administration's shared zones go through the server's zone rules,
     * which know none, so its editor hides them (audit 24 H-03: one flag hid them from every driver too).
     */
    showAliases: Boolean = true,
    /** A search already typed when the editor opens: the screen tests' preview searches «العليا» with it (UI smoke). */
    initialQuery: String = "",
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var aliasText by rememberSaveable { mutableStateOf(initial?.aliases.orEmpty().joinToString("، ")) }
    val aliases = { app.sabbaq.core.engine.zones.ZoneAliases.clean(aliasText.split(',', '،', '\n')) }
    val exclude = initialExclude
    val points = rememberSaveable(saver = PointsSaver) { mutableStateListOf<GeoPoint>().apply { initial?.points?.let(::addAll) } }
    var error by remember { mutableStateOf<String?>(null) }
    var circleKm by remember { mutableStateOf<Float?>(null) }
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var suggestions by remember { mutableStateOf<List<CityPlace>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    // The last finished search found nothing: said under the field, never an empty silence.
    var nothingFound by remember { mutableStateOf(false) }
    // Offline, the map search answers an empty list like a real «nothing found»; it is said as unreachable instead.
    var searchUnreachable by remember { mutableStateOf(false) }
    var searchAttempt by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<CityPlace?>(null) }
    var here by remember { mutableStateOf<GeoPoint?>(null) }
    var busy by remember { mutableStateOf(false) }
    val city by CityIndexStore.city.collectAsState()
    // A zone outside the stored city opens on the whole map; otherwise the map stays on the city.
    // Kept across a rotation (audit 28 F-05).
    var wholeMap by rememberSaveable {
        mutableStateOf(initial?.points?.let { p ->
            val c = MapPackStore.hereBox(context) ?: CityIndexStore.city.value?.box
            c != null && !c.contains(p.sumOf { it.latitude } / p.size, p.sumOf { it.longitude } / p.size)
        } ?: false)
    }
    val unnamed = stringResource(R.string.zp_unnamed)
    val pointsNeeded = stringResource(R.string.zp_points_needed)
    val notFound = stringResource(R.string.zp_search_none)
    val unreachableText = stringResource(R.string.zp_search_unreachable)
    val noOutline = stringResource(R.string.zp_no_outline)
    val squareDrawn = stringResource(R.string.zp_square_drawn)
    val noFix = stringResource(R.string.zp_no_fix)
    val locationDenied = stringResource(R.string.zp_location_denied)
    val cornersFull = stringResource(R.string.zp_corners_full, app.sabbaq.core.engine.zones.ZoneCorners.MAX)
    // The location buttons ask for the permission themselves (review 2026-11-24): the administration app has no other
    // place that asks, so «حيّي الحالي» could never get a fix there. Granted, what was pressed runs at once; refused (also
    // for good, when Android asks nothing), the driver is told where to allow it (audit 04 3.7: the buttons went silent).
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val locationPermission = rememberLauncherOrNull(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val next = afterPermission
        afterPermission = null
        if (granted.values.any { it }) next?.invoke()
        else {
            error = locationDenied
            // «Don't ask again» shows no dialog any more: the settings page is the way to grant it (audit 20 H-02).
            if (LocationPermission.permanentlyDenied(context)) LocationPermission.openSettings(context)
        }
    }
    fun withLocation(action: () -> Unit) {
        if (app.sabbaq.service.zones.DriverLocationTracker.hasPermission(context)) { action(); return }
        val launcher = locationPermission ?: run { error = noFix; return }
        afterPermission = action
        launcher.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()

    fun redraw() {
        map.setDraft(points.toList(), if (exclude) "#dc2828" else "#1e9650", if (exclude) "#c81e1e" else "#148246")
        map.setPins(listOfNotNull(here?.let { it to "#1a73e8" }, picked?.points?.firstOrNull()?.let { GeoPoint(it[0], it[1]) to "#f29900" }))
    }

    remember {
        map.editable = true
        // At most the corners the server takes (audit 20 M-06): a zone of more was refused for the whole country.
        map.onTap = { p ->
            // Nothing drawn while a search or a district outline is being fetched (H-10): its answer replaces the corners.
            if (busy) Unit
            else if (points.size >= app.sabbaq.core.engine.zones.ZoneCorners.MAX) error = cornersFull
            else { points += p; error = null }
            redraw()
        }
        map.onCornerMoved = { i, p -> if (!busy && i < points.size) points[i] = p; redraw() }
        map.onCornerRemoved = { i -> if (!busy && i < points.size) points.removeAt(i); redraw() }
        val start = initial?.points?.takeIf { it.isNotEmpty() }
        if (start != null) map.fit(start, animate = false)
        else map.moveTo(MapStart.initial(context), 13.0, animate = false)
        redraw()
        true
    }

    LaunchedEffect(Unit) { CityIndexStore.ensure(context); MapPackStore.ensure(context) }
    // A finished download switches the map to the offline city.
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }
    // The map stays on the driver's city (the offline map's box, else the names index's) unless
    // «كل الخريطة» is on.
    LaunchedEffect(city, wholeMap, packStatus) {
        val box = MapPackStore.hereBox(context) ?: city?.box
        if (box != null && !wholeMap) {
            map.restrictTo(box)
            map.center()?.let { c ->
                if (!box.contains(c.latitude, c.longitude)) map.moveTo(GeoPoint((box.north + box.south) / 2, (box.east + box.west) / 2), 11.0, animate = false)
            }
        } else {
            map.restrictTo(null)
        }
        // «كل الخريطة» reaches past the city's offline map: online tiles there (audit 28 H-03).
        map.setOffline(context, !wholeMap)
    }
    // Type-ahead: the downloaded city answers at once; Photon is asked after a short pause.
    LaunchedEffect(query, searchAttempt) {
        nothingFound = false
        searchUnreachable = false
        val q = query.trim()
        if (q.length < 2 || q == picked?.name) { suggestions = emptyList(); searching = false; return@LaunchedEffect }
        val local = CityIndexStore.suggestLocal(q)
        suggestions = local
        if (local.size < 5) {
            delay(450L)
            searching = true
            try {
                val remote = CityIndexStore.suggestRemoteAnswer(q)
                // A place picked while the network answered (its name is this very text, so the effect was not
                // restarted) keeps the field: no list is drawn over the choice (audit 04 4.10).
                if (picked?.name == q) { suggestions = emptyList(); return@LaunchedEffect }
                suggestions = (local + remote.places).distinctBy { DecisionEngine.fold(it.names.last()) }.take(8)
                searchUnreachable = SearchOutcome.unreachable(suggestions.isEmpty(), ConnectivityState.isOnline(context), remote.reached)
                nothingFound = suggestions.isEmpty() && !searchUnreachable
            } finally {
                searching = false
            }
        }
    }

    fun fill(zoneName: String, corners: List<DoubleArray>) {
        points.clear()
        // A district outline of more corners is simplified to the limit, keeping its shape (audit 20 M-06).
        app.sabbaq.core.engine.zones.ZoneCorners.fit(corners.map { it[0] to it[1] }).forEach { (lat, lng) -> points += GeoPoint(lat, lng) }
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
        // A place with no point picks nothing (audit 04 4.10: first() threw).
        val at = p.points.firstOrNull() ?: return
        map.moveTo(GeoPoint(at[0], at[1]), if (p.kind == CityIndex.DISTRICT) 14.0 else 16.0)
        redraw()
        if (points.isNotEmpty()) return
        busy = true
        scope.launch {
            val label = p.name.substringBefore('،').trim()
            // The busy state ends whatever the lookup does, a throw too (audit A5-13: the buttons stayed off).
            val found = try {
                when {
                    p.kind != CityIndex.DISTRICT -> CityIndexStore.Outline.NotMapped
                    p.osm != null -> CityIndexStore.outlineOf(context, p.osm!!, label, at[0], at[1])
                    else -> CityIndexStore.localDistrict(context, at[0], at[1])?.let { CityIndexStore.Outline.Found(it.ring) }
                        ?: CityIndexStore.Outline.NotMapped
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
                CityIndexStore.Outline.NotMapped
            } finally { busy = false }
            if (picked !== p || points.isNotEmpty()) return@launch
            if (found is CityIndexStore.Outline.Found) {
                fill(p.name, found.corners)
            } else {
                fill(p.name, ZoneCacheWarm.box(at[0], at[1], if (p.kind == CityIndex.DISTRICT) 0.8 else 0.3))
                error = squareDrawn.format(label)
            }
        }
    }

    // Back, a tap outside and «إلغاء» closed the editor at once and the drawn corners were lost without a word.
    var askDiscard by remember { mutableStateOf(false) }
    val requestDismiss: () -> Unit = {
        if (ZoneEditorDraft.changed(initial, name, points.toList(), aliases())) { askDiscard = true } else { onDismiss() }
    }
    circleKm?.let { km ->
        AlertDialog(
            onDismissRequest = { circleKm = null },
            title = { Text(stringResource(R.string.zp_circle)) },
            text = {
                Column {
                    Text(stringResource(R.string.zp_circle_radius, app.sabbaq.core.Platform.fixed(km.toDouble(), 1)))
                    androidx.compose.material3.Slider(value = km, onValueChange = { circleKm = (it * 10).toInt() / 10f },
                        valueRange = app.sabbaq.core.engine.zones.ZoneCircle.MIN_KM.toFloat()..app.sabbaq.core.engine.zones.ZoneCircle.MAX_KM.toFloat(),
                        modifier = Modifier.testTag("zone-circle-radius"))
                }
            },
            confirmButton = { TextButton(onClick = {
                val c = points.singleOrNull()
                if (c != null) {
                    val ring = app.sabbaq.core.engine.zones.ZoneCircle.points(c.latitude, c.longitude, km.toDouble())
                    points.clear(); points.addAll(ring.map { GeoPoint(it.first, it.second) }); redraw()
                }
                circleKm = null
            }, modifier = Modifier.testTag("zone-circle-ok")) { Text(stringResource(R.string.zp_circle_make)) } },
            dismissButton = { TextButton(onClick = { circleKm = null }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
    if (askDiscard) AlertDialog(
        onDismissRequest = { askDiscard = false },
        title = { Text(stringResource(R.string.zp_discard_title)) },
        text = { Text(stringResource(R.string.zp_discard_text)) },
        confirmButton = { TextButton(onClick = { askDiscard = false; onDismiss() }, modifier = Modifier.testTag("zone-discard-yes")) {
            Text(stringResource(R.string.zp_discard_yes)) } },
        dismissButton = { TextButton(onClick = { askDiscard = false }) { Text(stringResource(R.string.zp_keep_editing)) } },
    )
    Dialog(onDismissRequest = requestDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            // Clear of the status bar, the gesture bar and the keyboard on edge-to-edge phones (audit A5-07).
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (initial == null) R.string.zp_new_zone else R.string.zp_edit_zone),
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = requestDismiss) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.zone_cancel)) }
                }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                searchUnreachable -> Text(unreachableText, color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.clickable { searchAttempt++ }.testTag("zone-search-unreachable"))
                                nothingFound -> Text(stringResource(R.string.zp_search_none), modifier = Modifier.testTag("zone-search-none"))
                                else -> Text("")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            suggestions.firstOrNull()?.let { pick(it); return@KeyboardActions }
                            if (query.isBlank() || searching) return@KeyboardActions
                            searching = true
                            val asked = query.trim()
                            scope.launch {
                                val found = try { GeocodeWorker.searchPlaces(context, asked) }
                                    catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
                                    finally { searching = false }
                                // The driver picked a place or typed on meanwhile (audit 04 4.10): this answer is old.
                                if (picked != null || query.trim() != asked) return@launch
                                found.firstOrNull()?.let { (label, p) -> pick(CityPlace(listOf(label), CityIndex.LANDMARK, listOf(p))) }
                                    ?: run { error = if (ConnectivityState.isOnline(context)) notFound else unreachableText }
                            }
                        }),
                        modifier = Modifier.fillMaxWidth().testTag("zone-search"),
                    )
                    // A capped, scrolled list (H-10: eight rows pushed the map to nothing on a small screen).
                    Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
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
                    }
                    MapPackLine(packStatus)
                    city?.let { c ->
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    TextButton(onClick = { if (points.isNotEmpty()) points.removeAt(points.lastIndex); redraw() }, enabled = !busy && points.isNotEmpty(),
                        modifier = Modifier.testTag("zone-undo")) { Text(stringResource(R.string.zone_undo)) }
                    TextButton(onClick = { points.clear(); redraw() }, enabled = !busy && points.isNotEmpty(),
                        modifier = Modifier.testTag("zone-clear")) { Text(stringResource(R.string.zp_clear)) }
                    // A circle around the one point tapped (audit 32-07): its radius, then the 24 corners in its place.
                    TextButton(onClick = { circleKm = 1f }, enabled = !busy && points.size == 1,
                        modifier = Modifier.testTag("zone-circle")) { Text(stringResource(R.string.zp_circle)) }
                    TextButton(enabled = !busy, modifier = Modifier.testTag("zone-my-district"), onClick = { withLocation {
                        busy = true
                        scope.launch {
                            var f: DoubleArray? = null
                            val district = try {
                                f = CityIndexStore.freshLocation(context)
                                f?.let { fix ->
                                    CityIndexStore.localDistrict(context, fix[0], fix[1])?.let { it.name to it.ring }
                                        ?: CityIndexStore.districtAt(fix[0], fix[1])
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                            finally { busy = false }
                            when {
                                f == null -> error = noFix
                                district == null || district.second.size < 3 -> {
                                    here = GeoPoint(f[0], f[1]); map.moveTo(GeoPoint(f[0], f[1]), 15.0); redraw()
                                    error = noOutline
                                }
                                else -> { here = GeoPoint(f[0], f[1]); fill(district.first, district.second) }
                            }
                        }
                    } }) { Text(stringResource(R.string.zp_my_district)) }
                    IconButton(enabled = !busy, modifier = Modifier.testTag("zone-my-location"), onClick = { withLocation {
                        busy = true
                        scope.launch {
                            val f = try { CityIndexStore.freshLocation(context) }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                                finally { busy = false }
                            if (f == null) error = noFix
                            else { here = GeoPoint(f[0], f[1]); map.moveTo(GeoPoint(f[0], f[1]), 15.0); redraw() }
                        }
                    } }) { Icon(Icons.Outlined.MyLocation, contentDescription = stringResource(R.string.zp_my_location)) }
                }
                Box(Modifier.weight(1f).heightIn(min = 140.dp).fillMaxWidth()) {
                    SabbaqMap(map, Modifier.fillMaxSize().testTag("zone-map"))
                    MapFailedNotice(map)
                }
                // Folded until asked for or already filled (audit 28 U-05): the field and its help took the map's room.
                var aliasesOpen by rememberSaveable { mutableStateOf(aliasText.isNotBlank()) }
                if (showAliases && !aliasesOpen) TextButton(onClick = { aliasesOpen = true },
                    modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp).testTag("zone-aliases-open")) {
                    Text(stringResource(R.string.zp_aliases))
                }
                if (showAliases && aliasesOpen) OutlinedTextField(
                    value = aliasText, onValueChange = { aliasText = it.take(400) },
                    label = { Text(stringResource(R.string.zp_aliases)) },
                    supportingText = { Text(stringResource(R.string.zp_aliases_help)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("zone-aliases"),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    OutlinedButton(onClick = requestDismiss) { Text(stringResource(R.string.zone_cancel)) }
                    Button(enabled = !busy, onClick = {
                        when {
                            points.size < 3 -> error = pointsNeeded
                            // A zone saved under the plain name and redrawn is named again from its new place (F-05).
                            name.isNotBlank() && !(name.trim() == unnamed && initial != null && initial.points != points.toList()) -> onSave(EditableZone(name.trim(), initial?.active ?: true, points.toList(), aliases = aliases()), exclude)
                            // No name typed: the place it was drawn from, else the place at its centre.
                            else -> {
                                busy = true
                                // The corners as they are at «save» (audit 04 3.8): changed while the name was looked up,
                                // the zone could be saved with fewer than three points and vanish on the next read.
                                val corners = points.toList()
                                scope.launch {
                                    val c = GeoPoint(corners.sumOf { it.latitude } / corners.size, corners.sumOf { it.longitude } / corners.size)
                                    val derived = try {
                                        picked?.name?.substringBefore('،')?.trim()?.takeIf { it.isNotEmpty() }
                                            ?: GeocodeWorker.placeName(context, c.latitude, c.longitude)?.trim()?.takeIf { it.isNotEmpty() }
                                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                                    finally { busy = false }
                                    // Never refused for a name: the field is gone (owner, 2026-10-31), so a zone
                                    // with no place name around it still saves under a plain one.
                                    name = (derived ?: unnamed).take(60)
                                    onSave(EditableZone(name, initial?.active ?: true, corners, aliases = aliases()), exclude)
                                }
                            }
                        }
                    }, modifier = Modifier.testTag("zone-save")) { Text(stringResource(R.string.zp_save_zone)) }
                }
            }
        }
    }
}
