package app.sabbaq.ui

import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.ui.map.MapFailedNotice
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
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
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
fun EditableZone.corners(): List<DoubleArray> = points.map { doubleArrayOf(it.latitude, it.longitude) }

/** A zone shown on the read-only map: destination zones green, avoided zones red. */
/** A zone on the read-only map; [color] (#rrggbb) paints it instead of the green/red of a driver's own zones. */
data class MapZone(val zone: EditableZone, val exclude: Boolean, val color: String? = null)

/** A full-screen dialog with a title bar and a close button, shared by the zone tools. */
@Composable
private fun ZoneToolDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            // Clear of the system bars and the keyboard (audit A5-07).
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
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
fun ZoneMapDialog(title: String, zones: List<MapZone>, focus: EditableZone?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val map = rememberSabbaqMap()
    val packStatus by MapPackStore.status.collectAsState()
    remember {
        map.setAreas(zones.map { z ->
            val on = z.zone.active && !z.zone.pending
            MapArea(z.zone.points, z.color ?: when { !on -> "#787878"; z.exclude -> "#dc2828"; else -> "#1e9650" },
                z.color ?: if (z.exclude) "#c81e1e" else "#148246", if (on) 0.28 else 0.16)
        })
        val me = ZoneStore.driverLocation()?.let { GeoPoint(it[0], it[1]) }
        me?.let { map.setPins(listOf(it to "#1a73e8")) }
        val frame = focus?.points ?: zones.flatMap { it.zone.points }
        if (frame.isNotEmpty()) map.fit(frame, animate = false) else map.moveTo(me ?: MapStart.initial(context), 12.0, animate = false)
        map.offlineFor(context, frame)
        true
    }
    LaunchedEffect(Unit) { MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is MapPackStore.Status.Ready) map.loadStyle(context) }
    ZoneToolDialog(title, onDismiss) {
        Box(Modifier.padding(horizontal = 16.dp)) { MapPackLine(packStatus) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            SabbaqMap(map, Modifier.fillMaxSize().testTag("zone-view-map"))
            MapFailedNotice(map)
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
    // Off the main thread (M-12: up to 4,000 cached places were tested on it as the dialog opened).
    val inside by androidx.compose.runtime.produceState(emptyList<app.sabbaq.core.engine.zones.ZoneName>(), zone) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            // The district outlines on the phone too, offline (audit 31-06).
            // One row per name, as namesInside keeps it: a district named as a cached place was a second row with the
            // same key, and the list crashed (Gemini 279 #10).
            ZoneCacheWarm.mergeNames(ZoneCacheWarm.namesInside(ZoneStore.cache(), zone.corners()),
                ZoneCacheWarm.districtsInside(ZoneStore.districts(), zone.corners()))
        }
    }
    // The conditions as they are when the button is pressed, not as the dialog opened (M-12).
    val latestDraft by androidx.compose.runtime.rememberUpdatedState(draft)
    val keywords = if (exclude) draft.destExcludeKeywords else draft.destKeywords
    val suggestions = remember(inside, keywords) { ZoneCacheWarm.suggestions(inside, keywords) }
    // Only names wholly inside the zone start chosen (audit 31-06); a road crossing it is shown unchosen with a warning.
    val safe = remember(inside, keywords) { ZoneCacheWarm.safeSuggestions(inside, keywords).toSet() }
    val chosen = remember(suggestions) { mutableStateListOf<String>().apply { addAll(suggestions.filter { it in safe }) } }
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
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    // A changed choice can be added again (audit 28 M-12).
                    Checkbox(checked = word in chosen, onCheckedChange = { if (it) chosen += word else chosen -= word; added = false })
                    androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                        Text(word, style = MaterialTheme.typography.bodyMedium)
                        if (word !in safe) Text(stringResource(R.string.zp_suggest_crossing), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (suggestions.isNotEmpty()) item {
                Button(enabled = chosen.isNotEmpty() && !added, modifier = Modifier.fillMaxWidth().testTag("zone-suggest-add"), onClick = {
                    // The names go to this zone's own other names (Gemini 279 #11, audit 31-06): they apply while this zone
                    // applies, not as words of every offer when the zone is off.
                    val d = latestDraft
                    val list = d.zones(exclude).toMutableList()
                    val i = list.indexOfFirst { it.points == zone.points }
                    if (i >= 0) {
                        val names = (list[i].aliases + chosen).distinctBy { app.sabbaq.core.engine.DecisionEngine.fold(it) }
                        list[i] = list[i].copy(aliases = names)
                        onDraftChange(d.withZones(exclude, list))
                        added = true
                    }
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
    // Once per draft, not on every keystroke in the diagnosis field (audit 04 7.4).
    val config = remember(draft) { FleetRepository.effectiveConfig(draft.validate(Settings.engineConfig).config ?: Settings.engineConfig) }
    val noneText = stringResource(R.string.zp_diag_warm_none)

    fun check() {
        val dest = text.trim()
        if (dest.isEmpty() || busy) return
        busy = true
        // The busy state ends whatever the check does (audit A5-13).
        scope.launch { try {
            val cache = ZoneStore.poiIndex()
            val me = ZoneStore.driverLocation()
            val districts = app.sabbaq.service.zones.CityIndexStore.loadedDistricts()
            val before = ZoneDiagnosis.diagnose(config, dest, cache, null, me, districts)
            liveAsked = !before.fromCache && before.where != ZoneDiagnosis.Where.NO_ZONES
            report = before
            if (liveAsked) {
                val live = GeocodeWorker.resolveNow(context, dest)
                report = ZoneDiagnosis.diagnose(config, dest, cache, live, me, districts)
            }
        } finally { busy = false } }
    }

    ZoneToolDialog(stringResource(R.string.zp_diag_title), onDismiss) {
        // Scrolls (audit 28 M-12): the lines, a 220dp map and the buttons do not fit a small phone.
        Column(Modifier.weight(1f).fillMaxWidth().then(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.zp_diag_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value = text, onValueChange = { text = it.take(120) }, singleLine = true,
                label = { Text(stringResource(R.string.zp_diag_dest)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { check() }),
                modifier = Modifier.fillMaxWidth().testTag("zone-diag-input"))
            SabbaqButton(stringResource(R.string.zp_diag_check), onClick = { check() }, enabled = text.isNotBlank() && !busy, busy = busy,
                busyText = stringResource(R.string.zp_diag_live), modifier = Modifier.testTag("zone-diag-check"))
            report?.let { r -> DiagnosisLines(r, liveAsked, busy) }
            report?.point?.let { p -> DiagnosisMap(draft, config, report!!, p) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("zone-diag-warm-all"), onClick = {
                val polygons = (ZoneJson.parse(draft.zonesJson).filter { draft.zonesEnabled && it.active } +
                    ZoneJson.parse(draft.excludeZonesJson).filter { draft.excludeZonesEnabled && it.active } +
                    if (draft.governmentZones && !draft.globalZonesOptOut) ZoneJson.parse(config.globalDestExcludeZonesJson) else emptyList())
                    .map { it.corners() }
                if (polygons.isEmpty()) { warmNote = noneText; return@OutlinedButton }
                busy = true
                scope.launch {
                    try {
                        var added = 0
                        for (p in polygons) added += ZoneWarmer.warmAsync(p).await().added
                        warmNote = context.getString(R.string.zp_diag_warm_done, added)
                    } finally { busy = false }
                }
            }) { Text(stringResource(R.string.zp_diag_warm_all)) }
            warmNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/**
 * The checked destination on the map (audit 31-08), with the zones it was judged against: the point green when the zone
 * stage lets it through, red when it rejects it; the driver's zones in their colours (go to green, avoid red, ready
 * places purple). A fixed map, opened from the diagnosis only.
 */
@Composable
private fun DiagnosisMap(draft: FilterDraft, config: app.sabbaq.core.engine.EngineConfig, r: ZoneDiagnosis.Report, point: DoubleArray) {
    val context = LocalContext.current
    val map = app.sabbaq.ui.map.rememberSabbaqMap()
    val packStatus by app.sabbaq.service.maps.MapPackStore.status.collectAsState()
    LaunchedEffect(point[0], point[1], r.engineReject, r.area) {
        fun areas(json: String, colour: String) = app.sabbaq.core.engine.zones.ZoneGeo.polygons(json)
            .map { z -> app.sabbaq.ui.map.MapArea(z.lats.indices.map { app.sabbaq.ui.map.GeoPoint(z.lats[it], z.lngs[it]) }, colour, colour) }
        map.setAreas((if (draft.zonesEnabled) areas(draft.zonesJson, "#1B8354") else emptyList()) +
            (if (draft.excludeZonesEnabled) areas(draft.excludeZonesJson, "#D92D20") else emptyList()) +
            (if (config.sharedZonesOn) areas(config.globalDestExcludeZonesJson, "#7A5AF8") else emptyList()) +
            // The district the engine placed the destination in, blue (Gemini 279 #246): the area it judged, not a point.
            listOfNotNull(r.area?.takeIf { it.size >= 3 }?.let { ring ->
                app.sabbaq.ui.map.MapArea(ring.map { app.sabbaq.ui.map.GeoPoint(it[0], it[1]) }, "#2F6FED", "#2F6FED", opacity = 0.2) }))
        val here = app.sabbaq.ui.map.GeoPoint(point[0], point[1])
        map.setPins(listOf(here to if (r.engineReject != null) "#D92D20" else "#1B8354"))
        map.offlineFor(context, listOf(here))
        map.moveTo(here, 14.0, animate = false)
    }
    LaunchedEffect(Unit) { app.sabbaq.service.maps.MapPackStore.ensure(context) }
    LaunchedEffect(packStatus) { if (packStatus is app.sabbaq.service.maps.MapPackStore.Status.Ready) map.loadStyle(context) }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(220.dp).testTag("zone-diag-map")) {
        app.sabbaq.ui.map.SabbaqMap(map, Modifier.fillMaxSize())
        MapFailedNotice(map)
    }
    Text(stringResource(R.string.zp_diag_map_legend), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

/** Where the search for the driver's city stands: still looking, found, or not found yet (with a retry). */
internal sealed interface DriverCity {
    data object Looking : DriverCity
    data class Found(val pack: app.sabbaq.core.maps.MapPack) : DriverCity
    data object Unknown : DriverCity

    companion object {
        /** Polls every 2 s for a minute ([LOOK_TRIES]), then says «unknown» and keeps looking every [SLOW_MS]. */
        const val LOOK_TRIES = 30
        const val SLOW_MS = 15_000L
        fun after(tries: Int, pack: app.sabbaq.core.maps.MapPack?): DriverCity = when {
            pack != null -> Found(pack)
            tries < LOOK_TRIES -> Looking
            else -> Unknown
        }
    }
}

/**
 * The driver's city for the ready zones, kept current (owner, 2026-11-11: each driver sees his city's places). It
 * fetches the cities list and a fresh position itself and looks every 2 s; after a minute it says the city is unknown
 * (with a retry) but keeps looking, so a position that arrives later still opens the city's list. Searching and
 * giving up were one null before, so the red «unknown» showed at once.
 */
@Composable
internal fun rememberDriverCityState(attempt: Int = 0): DriverCity {
    val context = LocalContext.current
    val city by androidx.compose.runtime.produceState(
        MapPackStore.currentCity(context)?.let { DriverCity.Found(it) } ?: DriverCity.Looking, context, attempt,
    ) {
        if (value is DriverCity.Found) return@produceState
        value = DriverCity.Looking
        MapPackStore.ensure(context, force = attempt > 0)
        runCatching { app.sabbaq.service.zones.CityIndexStore.freshLocation(context) }
        var tries = 0
        while (true) {
            val state = DriverCity.after(tries, MapPackStore.currentCity(context))
            value = state
            if (state is DriverCity.Found) return@produceState
            tries++
            kotlinx.coroutines.delay(if (tries < DriverCity.LOOK_TRIES) 2_000L else DriverCity.SLOW_MS)
        }
    }
    return city
}

/**
 * The administration's default exclude zones for the driver's country: listed by name, each
 * viewable on the map, with the driver's own switch to apply them or not.
 */
@Composable
internal fun SharedZonesCard(zonesJson: String, draft: FilterDraft, onDraftChange: (FilterDraft) -> Unit,
                             categoriesJson: String = "[]", onShowMap: (EditableZone) -> Unit) {
    if (remember(zonesJson) { ZoneJson.parse(zonesJson).isEmpty() }) {
        // Not loaded yet, or none for the country (audit 28 M-12: the page stayed blank with no word and no way to ask).
        val scope = rememberCoroutineScope()
        var asking by remember { mutableStateOf(false) }
        SabbaqCard(title = stringResource(R.string.zk_gov_title), modifier = Modifier.testTag("zones-shared-empty")) {
            Text(stringResource(R.string.zk_gov_empty), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(enabled = !asking, onClick = {
                asking = true
                scope.launch { try { app.sabbaq.fleet.ZonePolicyRepository.refresh() } finally { asking = false } }
            }, modifier = Modifier.testTag("zones-shared-refresh")) { Text(stringResource(R.string.ss_retry)) }
        }
        return
    }
    // The driver's city decides the list: its own places and the country-wide ones (owner, 2026-11-02).
    var cityAttempt by remember { mutableIntStateOf(0) }
    val cityState = rememberDriverCityState(cityAttempt)
    val pack = (cityState as? DriverCity.Found)?.pack
    // Without the city the country-wide places still apply (SharedZones.forCity), so they are listed meanwhile.
    val listed = remember(zonesJson, pack?.id) {
        if (pack == null) ZoneJson.parse(zonesJson).filter { it.city.isBlank() }
        // A ready zone the server sent with fewer than three good points is skipped, not a crash (audit 04 3.1).
        // One parse for the city's list (F-06: each place was written out and read again on its own).
        else ZoneJson.parse(JsonArray(SharedZones.listedFor(zonesJson, pack.id)).toString())
    }
    val on = remember(draft.globalZonesOnJson) { SharedZones.parseOff(draft.globalZonesOnJson) }
    SabbaqCard(title = stringResource(R.string.zk_gov_title), modifier = Modifier.testTag("zones-shared")) {
        Text(stringResource(R.string.zp_shared_body_each), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        when (cityState) {
            DriverCity.Looking -> Text(stringResource(R.string.zp_shared_city_looking), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("zones-shared-looking"))
            DriverCity.Unknown -> {
                Text(stringResource(R.string.zp_shared_no_city), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("zones-shared-no-city"))
                TextButton(onClick = { cityAttempt++ }, modifier = Modifier.testTag("zones-shared-city-retry")) {
                    Text(stringResource(R.string.ss_retry))
                }
                ManualCityPicker(onChosen = { cityAttempt++ })
            }
            is DriverCity.Found -> {
                val onCount = listed.count { z -> SharedZones.keysFor(z.id, z.city, z.name).any { it in on } }
                Text(stringResource(R.string.zp_shared_city, if (LocaleManager.isArabic()) cityState.pack.name_ar else cityState.pack.name_en, onCount, listed.size),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("zones-shared-city"))
            }
        }
        if (listed.isEmpty()) {
            if (pack == null) return@SabbaqCard
            Text(stringResource(R.string.zp_shared_none_city), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@SabbaqCard
        }
        // Folded by default: the summary says what applies; the list opens only when the driver wants it.
        var open by rememberSaveable { mutableStateOf(true) }
        TextButton(onClick = { open = !open }, modifier = Modifier.testTag("zones-shared-toggle")) {
            Text(if (open) stringResource(R.string.zp_shared_hide) else stringResource(R.string.zp_shared_show, listed.size))
        }
        if (!open) return@SabbaqCard
        // A tab for each kind of place the city has (owner, 2026-11-22): the built-in kinds, the administration's own tabs
        // (0121) and «other» last, after «all». A long tab is shown in pages with «السابق» and «التالي» (owner, 2026-11-11).
        val custom = remember(categoriesJson) { SharedZones.customCategories(categoriesJson) }
        val order = remember(custom) { SharedZones.order(custom) }
        val ordered = remember(listed, order) { order.flatMap { cat -> listed.filter { SharedZones.categoryOf(it.category, order) == cat } } }
        val tabs = remember(ordered, order) { order.filter { cat -> ordered.any { SharedZones.categoryOf(it.category, order) == cat } } }
        var tab by rememberSaveable(pack?.id) { mutableStateOf<String?>(null) }
        val current = tab?.takeIf { it in tabs }
        val inTab = if (current == null) ordered else ordered.filter { SharedZones.categoryOf(it.category, order) == current }
        if (tabs.size > 1) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("zones-shared-tabs"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SabbaqChip(selected = current == null, onClick = { tab = null }, label = { Text(stringResource(R.string.zp_tab_all, ordered.size)) },
                    modifier = Modifier.testTag("zones-shared-tab-all"))
                tabs.forEach { cat ->
                    SabbaqChip(selected = current == cat, onClick = { tab = cat },
                        label = { Text(categoryName(cat, custom) + " (" + ordered.count { SharedZones.categoryOf(it.category, order) == cat } + ")") },
                        modifier = Modifier.testTag("zones-shared-tab-$cat"))
                }
            }
        }
        var page by rememberSaveable(pack?.id, current) { mutableIntStateOf(0) }
        val pages = ListPages.count(inTab.size)
        val shown = ListPages.slice(inTab, page.coerceAtMost(pages - 1))
        Column(Modifier.fillMaxWidth().testTag("zones-shared-list")) {
            var lastCat: String? = null
            shown.forEach { z ->
                val cat = SharedZones.categoryOf(z.category, order)
                // Under «all» each kind keeps its heading; a single tab is named by its chip.
                if (current == null && cat != lastCat) {
                    lastCat = cat
                    val total = ordered.count { SharedZones.categoryOf(it.category, order) == cat }
                    Text(categoryName(cat, custom) + " (" + total + ")", style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                }
                val key = SharedZones.key(z.city, z.name)
                // On by its id or, saved before ids, by its city and name; switched by its id from now on (audit A2-19).
                val keys = SharedZones.keysFor(z.id, z.city, z.name)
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
                    // Off until the driver turns it on (owner, 2026-11-11).
                    Switch(checked = keys.any { it in on }, modifier = Modifier.testTag("zones-shared-switch-$key"),
                        onCheckedChange = { turnOn ->
                            val next = if (turnOn) on + SharedZones.keyFor(z.id, z.city, z.name) else on - keys.toSet()
                            onDraftChange(draft.copy(globalZonesOnJson = SharedZones.writeOff(next), governmentZones = next.isNotEmpty(), globalZonesOptOut = false))
                        })
                }
            }
            if (pages > 1) {
                // Its own name (F-06: it hid the tab's `current`).
                val currentPage = page.coerceAtMost(pages - 1)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SabbaqButton(stringResource(R.string.list_previous), onClick = { page = currentPage - 1 }, enabled = currentPage > 0, fillWidth = false,
                        style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("zones-shared-previous"))
                    Text(stringResource(R.string.list_page_of, currentPage + 1, pages), style = MaterialTheme.typography.labelLarge,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                    SabbaqButton(stringResource(R.string.list_next), onClick = { page = currentPage + 1 }, enabled = currentPage < pages - 1, fillWidth = false,
                        style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("zones-shared-next"))
                }
            }
        }
    }
}

/** A tab's name: the administration's own in the app's language, else the built-in kind's. */
@Composable
private fun categoryName(category: String, custom: List<SharedZones.Category>): String =
    custom.firstOrNull { it.id == category }?.let { if (LocaleManager.isArabic()) it.ar else it.en } ?: stringResource(categoryLabel(category))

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

/**
 * «اختر مدينتك» while the position is unknown (Gemini 279 #40): the cities of the driver's country; the choice brings
 * the city's map, street names, districts and ready places at once, and a known position later decides instead.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ManualCityPicker(onChosen: () -> Unit) {
    val context = LocalContext.current
    var cities by remember { mutableStateOf<List<app.sabbaq.core.maps.MapPack>?>(null) }
    LaunchedEffect(Unit) { cities = runCatching { MapPackStore.cities(context) }.getOrNull().orEmpty() }
    val list = cities ?: return
    if (list.isEmpty()) return
    val picked = remember { mutableStateOf(MapPackStore.manualCity(context)) }
    Text(stringResource(R.string.zp_pick_city), style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("zones-pick-city"))
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        list.sortedBy { if (LocaleManager.isArabic()) it.name_ar else it.name_en }.forEach { pack ->
            SabbaqChip(selected = picked.value == pack.id, onClick = {
                picked.value = pack.id
                MapPackStore.setManualCity(context, pack.id)
                onChosen()
            }, label = { Text(if (LocaleManager.isArabic()) pack.name_ar else pack.name_en) })
        }
    }
}
