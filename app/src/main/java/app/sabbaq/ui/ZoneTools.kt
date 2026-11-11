package app.sabbaq.ui

import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.ui.map.GeoPoint
import app.sabbaq.ui.map.MapArea
import app.sabbaq.ui.map.MapPackLine
import app.sabbaq.ui.map.SabbaqMap
import app.sabbaq.ui.map.rememberSabbaqMap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.core.engine.zones.SharedZones
import app.sabbaq.core.engine.zones.ZoneCacheWarm
import app.sabbaq.LocaleManager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Switch
import kotlinx.serialization.json.JsonArray
import app.sabbaq.core.engine.zones.ZoneDiagnosis
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.service.zones.GeocodeWorker
import app.sabbaq.service.zones.ZoneStore
import app.sabbaq.service.zones.ZoneWarmer
import kotlinx.coroutines.launch

/** A zone's corners as `[lat, lng]` pairs, the form the core helpers take. */
internal fun EditableZone.corners(): List<DoubleArray> = points.map { doubleArrayOf(it.latitude, it.longitude) }

/** A zone shown on the read-only map: destination zones green, avoided zones red. */
internal data class MapZone(val zone: EditableZone, val exclude: Boolean)

/** A full-screen dialog with a title bar and a close button, shared by the zone tools. */
@Composable
private fun ZoneToolDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.zp_close)) }
                }
                content()
            }
        }
    }
}

/**
 * «عرض على الخريطة»: the zones on a read-only map, framed on [focus] (or on all of them), with
 * the driver's last position marked.
 */
@Composable
internal fun ZoneMapDialog(title: String, zones: List<MapZone>, focus: EditableZone?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()
    remember {
        map.setAreas(zones.map { z ->
            val on = z.zone.active && !z.zone.pending
            MapArea(z.zone.points, when { !on -> "#787878"; z.exclude -> "#dc2828"; else -> "#1e9650" },
                if (z.exclude) "#c81e1e" else "#148246", if (on) 0.28 else 0.16)
        })
        val me = ZoneStore.driverLocation()?.let { GeoPoint(it[0], it[1]) }
        me?.let { map.setPins(listOf(it to "#1a73e8")) }
        val frame = focus?.points ?: zones.flatMap { it.zone.points }
        if (frame.isNotEmpty()) map.fit(frame, animate = false) else map.moveTo(me ?: GeoPoint(24.7136, 46.6753), 12.0, animate = false)
        true
    }
    LaunchedEffect(Unit) { MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }
    ZoneToolDialog(title, onDismiss) {
        Box(Modifier.padding(horizontal = 16.dp)) { MapPackLine(packStatus) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            SabbaqMap(map, Modifier.fillMaxSize().testTag("zone-view-map"))
        }
    }
}

/**
 * The names cached inside a zone (the reference's zone cache view, searchable) and «اقتراح كلمات
 * لهذه المنطقة»: the names the zone's keyword list lacks, to add to the destination words (a
 * destination zone) or the excluded words (an avoided zone).
 */
@Composable
internal fun ZoneNamesDialog(
    zone: EditableZone,
    exclude: Boolean,
    draft: FilterDraft,
    onDraftChange: (FilterDraft) -> Unit,
    onDismiss: () -> Unit,
) {
    val inside = remember(zone) { ZoneCacheWarm.namesInside(ZoneStore.cache(), zone.corners()) }
    val keywords = if (exclude) draft.destExcludeKeywords else draft.destKeywords
    val suggestions = remember(inside, keywords) { ZoneCacheWarm.suggestions(inside, keywords) }
    val chosen = remember(suggestions) { mutableStateListOf<String>().apply { addAll(suggestions) } }
    var query by remember { mutableStateOf("") }
    var added by remember { mutableStateOf(false) }
    val shown = inside.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }

    ZoneToolDialog(stringResource(R.string.zp_names_title, zone.name.ifBlank { stringResource(R.string.zp_unnamed) }), onDismiss) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text(stringResource(R.string.zp_suggest_words), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (exclude) R.string.zp_suggest_warn_exclude else R.string.zp_suggest_note_include),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (exclude) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (suggestions.isEmpty()) Text(stringResource(R.string.zp_suggest_none), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 6.dp))
            }
            items(suggestions, key = { "s:$it" }) { word ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                    Checkbox(checked = word in chosen, onCheckedChange = { if (it) chosen += word else chosen -= word })
                    Text(word, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
            if (suggestions.isNotEmpty()) item {
                Button(enabled = chosen.isNotEmpty() && !added, modifier = Modifier.fillMaxWidth().testTag("zone-suggest-add"), onClick = {
                    val joined = (keywords.split(',').map { it.trim() }.filter { it.isNotEmpty() } + chosen).joinToString(", ")
                    onDraftChange(if (exclude) draft.copy(destExcludeKeywords = joined) else draft.copy(destKeywords = joined))
                    added = true
                }) { Text(stringResource(if (exclude) R.string.zp_suggest_add_exclude else R.string.zp_suggest_add_include)) }
                if (added) Text(stringResource(R.string.zp_suggest_added), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            item {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                OutlinedTextField(value = query, onValueChange = { query = it.take(60) }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    placeholder = { Text(stringResource(R.string.zp_names_search)) }, modifier = Modifier.fillMaxWidth().testTag("zone-names-search"))
                if (inside.isEmpty()) Text(stringResource(R.string.zp_names_none), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 6.dp))
            }
            items(shown, key = { "n:${it.name}" }) { n ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(n.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(ArabicCount.points(n.points.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * «تشخيص المناطق الجغرافية»: a typed destination, where it lies, and what the zone stage does
 * with it now (from the cache, as an offer sees it); plus warming every active zone.
 */
@Composable
internal fun ZoneDiagnosisDialog(draft: FilterDraft, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ZoneDiagnosis.Report?>(null) }
    var liveAsked by remember { mutableStateOf(false) }
    var warmNote by remember { mutableStateOf<String?>(null) }
    val config = FleetRepository.effectiveConfig(draft.validate(Settings.engineConfig).config ?: Settings.engineConfig)
    val noneText = stringResource(R.string.zp_diag_warm_none)

    fun check() {
        val dest = text.trim()
        if (dest.isEmpty() || busy) return
        busy = true
        scope.launch {
            val cache = ZoneStore.poiIndex()
            val me = ZoneStore.driverLocation()
            val before = ZoneDiagnosis.diagnose(config, dest, cache, null, me)
            liveAsked = !before.fromCache && before.where != ZoneDiagnosis.Where.NO_ZONES
            report = before
            if (liveAsked) {
                val live = GeocodeWorker.resolveNow(context, dest)
                report = ZoneDiagnosis.diagnose(config, dest, cache, live, me)
            }
            busy = false
        }
    }

    ZoneToolDialog(stringResource(R.string.zp_diag_title), onDismiss) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.zp_diag_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value = text, onValueChange = { text = it.take(120) }, singleLine = true,
                label = { Text(stringResource(R.string.zp_diag_dest)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { check() }),
                modifier = Modifier.fillMaxWidth().testTag("zone-diag-input"))
            SabbaqButton(stringResource(R.string.zp_diag_check), onClick = { check() }, enabled = text.isNotBlank() && !busy, busy = busy,
                busyText = stringResource(R.string.zp_diag_live), modifier = Modifier.testTag("zone-diag-check"))
            report?.let { r -> DiagnosisLines(r, liveAsked, busy) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("zone-diag-warm-all"), onClick = {
                val polygons = (ZoneJson.parse(draft.zonesJson).filter { draft.zonesEnabled && it.active } +
                    ZoneJson.parse(draft.excludeZonesJson).filter { draft.excludeZonesEnabled && it.active } +
                    if (draft.governmentZones && !draft.globalZonesOptOut) ZoneJson.parse(config.globalDestExcludeZonesJson) else emptyList())
                    .map { it.corners() }
                if (polygons.isEmpty()) { warmNote = noneText; return@OutlinedButton }
                busy = true
                scope.launch {
                    var added = 0
                    for (p in polygons) added += ZoneWarmer.warmAsync(p).await().added
                    warmNote = context.getString(R.string.zp_diag_warm_done, added)
                    busy = false
                }
            }) { Text(stringResource(R.string.zp_diag_warm_all)) }
            warmNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun DiagnosisLines(r: ZoneDiagnosis.Report, liveAsked: Boolean, busy: Boolean) {
    val lines = buildList {
        when (r.where) {
            ZoneDiagnosis.Where.NO_ZONES -> add(stringResource(R.string.zp_diag_no_zones) to false)
            ZoneDiagnosis.Where.UNPLACED -> {
                if (liveAsked && !busy) add(stringResource(R.string.zp_diag_no_live) to false)
                add(stringResource(R.string.zp_diag_unplaced) to true)
            }
            else -> {
                add(stringResource(if (r.fromCache) R.string.zp_diag_from_cache else R.string.zp_diag_from_live) to false)
                add(when (r.where) {
                    ZoneDiagnosis.Where.INSIDE_EXCLUDE -> stringResource(R.string.zp_diag_in_exclude, r.zoneName.orEmpty())
                    ZoneDiagnosis.Where.INSIDE_INCLUDE -> stringResource(R.string.zp_diag_in_include, r.zoneName.orEmpty())
                    ZoneDiagnosis.Where.OUTSIDE_INCLUDE -> stringResource(R.string.zp_diag_out_include)
                    else -> stringResource(R.string.zp_diag_clear)
                } to (r.where == ZoneDiagnosis.Where.INSIDE_EXCLUDE || r.where == ZoneDiagnosis.Where.OUTSIDE_INCLUDE))
            }
        }
        if (r.where != ZoneDiagnosis.Where.NO_ZONES) {
            val rejected = r.engineReject
            add(when {
                rejected != null -> stringResource(R.string.zp_diag_engine_rejects, reasonLabel(rejected))
                r.engineUnplaced -> stringResource(R.string.zp_diag_engine_unplaced)
                else -> stringResource(R.string.zp_diag_engine_accepts)
            } to (r.engineReject != null))
            if (r.rejectedForNoPoint) add(stringResource(R.string.zp_diag_no_point_reason) to true)
        }
    }
    Column(Modifier.fillMaxWidth().testTag("zone-diag-report"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { (line, warn) ->
            Text(line, style = MaterialTheme.typography.bodyMedium, color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * The administration's default exclude zones for the driver's country: listed by name, each
 * viewable on the map, with the driver's own switch to apply them or not.
 */
@Composable
/**
 * The driver's city for the ready zones, kept current (owner, 2026-11-11: each driver sees his city's places). Read once,
 * a page stayed on «city unknown» when the position or the cities list arrived a moment later; now it fetches the list
 * and a fresh position itself and looks again every 2 s for a minute.
 */
@Composable
internal fun rememberDriverCity(): app.sabbaq.core.maps.MapPack? {
    val context = LocalContext.current
    val city by androidx.compose.runtime.produceState(MapPackStore.currentCity(context), context) {
        if (value != null) return@produceState
        MapPackStore.ensure(context)
        runCatching { app.sabbaq.service.zones.CityIndexStore.freshLocation(context) }
        repeat(30) {
            value = MapPackStore.currentCity(context)
            if (value != null) return@produceState
            kotlinx.coroutines.delay(2_000L)
        }
    }
    return city
}

@Composable
internal fun SharedZonesCard(zonesJson: String, draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit, startOpen: Boolean = false, onShowMap: (EditableZone) -> Unit) {
    if (ZoneJson.parse(zonesJson).isEmpty()) return
    val context = LocalContext.current
    // The driver's city decides the list: its own places and the country-wide ones (owner, 2026-11-02).
    val pack = rememberDriverCity()
    val listed = remember(zonesJson, pack?.id) {
        SharedZones.listedFor(zonesJson, pack?.id).map { o -> ZoneJson.parse(JsonArray(listOf(o)).toString()).first() }
    }
    val off = remember(draft.globalZonesOffJson) { SharedZones.parseOff(draft.globalZonesOffJson) }
    SabbaqCard(title = stringResource(R.string.zk_gov_title), modifier = Modifier.testTag("zones-shared")) {
        Text(stringResource(R.string.zp_shared_body, stringResource(R.string.zk_gov_switch)), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (pack == null) {
            Text(stringResource(R.string.zp_shared_no_city), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("zones-shared-no-city"))
            return@SabbaqCard
        }
        val onCount = if (!draft.governmentZones) 0 else listed.count { SharedZones.key(it.city, it.name) !in off }
        Text(stringResource(R.string.zp_shared_city, if (LocaleManager.isArabic()) pack.name_ar else pack.name_en, onCount, listed.size),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("zones-shared-city"))
        if (listed.isEmpty()) {
            Text(stringResource(R.string.zp_shared_none_city), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@SabbaqCard
        }
        if (!draft.governmentZones) {
            Text(stringResource(R.string.zp_shared_all_off), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("zones-shared-all-off"))
        }
        // Folded by default: the summary says what applies; the list opens only when the driver wants it.
        var open by rememberSaveable { mutableStateOf(startOpen) }
        TextButton(onClick = { open = !open }, modifier = Modifier.testTag("zones-shared-toggle")) {
            Text(if (open) stringResource(R.string.zp_shared_hide) else stringResource(R.string.zp_shared_show, listed.size))
        }
        if (!open) return@SabbaqCard
        // A long list is shown in pages with «السابق» and «التالي» (owner, 2026-11-11); a short one stays whole.
        val ordered = SharedZones.CATEGORIES.flatMap { cat -> listed.filter { (it.category.takeIf { c -> c in SharedZones.CATEGORIES } ?: "other") == cat } }
        var page by rememberSaveable(pack?.id) { mutableIntStateOf(0) }
        val pages = ListPages.count(ordered.size)
        val shown = ListPages.slice(ordered, page.coerceAtMost(pages - 1))
        Column(Modifier.fillMaxWidth().testTag("zones-shared-list")) {
            var lastCat: String? = null
            shown.forEach { z ->
                val cat = z.category.takeIf { c -> c in SharedZones.CATEGORIES } ?: "other"
                if (cat != lastCat) {
                    lastCat = cat
                    val total = ordered.count { (it.category.takeIf { c -> c in SharedZones.CATEGORIES } ?: "other") == cat }
                    Text(stringResource(categoryLabel(cat)) + " (" + total + ")", style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                }
                val key = SharedZones.key(z.city, z.name)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(z.name.ifBlank { stringResource(R.string.zp_unnamed) }, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val km = distanceKm(z)
                        Text(if (km != null) stringResource(R.string.zp_shared_meta_km, z.points.size, Math.round(km).toInt())
                            else stringResource(R.string.zp_shared_meta, z.points.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { onShowMap(z) }) {
                        Icon(Icons.Outlined.Map, contentDescription = stringResource(R.string.zp_show_map))
                    }
                    Switch(checked = key !in off, enabled = draft.governmentZones, modifier = Modifier.testTag("zones-shared-switch-$key"),
                        onCheckedChange = { on -> onDraftChange(draft.copy(globalZonesOffJson = SharedZones.writeOff(if (on) off - key else off + key))) })
                }
            }
            if (pages > 1) {
                val current = page.coerceAtMost(pages - 1)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SabbaqButton(stringResource(R.string.list_previous), onClick = { page = current - 1 }, enabled = current > 0, fillWidth = false,
                        style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("zones-shared-previous"))
                    Text(stringResource(R.string.list_page_of, current + 1, pages), style = MaterialTheme.typography.labelLarge,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                    SabbaqButton(stringResource(R.string.list_next), onClick = { page = current + 1 }, enabled = current < pages - 1, fillWidth = false,
                        style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("zones-shared-next"))
                }
            }
        }
    }
}

private fun categoryLabel(category: String): Int = when (category) {
    "airport" -> R.string.zp_cat_airport
    "hospital" -> R.string.zp_cat_hospital
    "embassy" -> R.string.zp_cat_embassy
    "government" -> R.string.zp_cat_government
    else -> R.string.zp_cat_other
}

/** A long list in pages of [SIZE] (owner, 2026-11-11): one page only when the list fits. */
internal object ListPages {
    const val SIZE = 10
    fun count(total: Int): Int = maxOf(1, (total + SIZE - 1) / SIZE)
    fun <T> slice(items: List<T>, page: Int): List<T> = items.drop(page.coerceAtLeast(0) * SIZE).take(SIZE)
}
