package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminZoneText
import app.sabbaq.admin.AdminZones
import app.sabbaq.core.engine.zones.SharedZones
import app.sabbaq.core.maps.MapPack
import app.sabbaq.ui.EditableZone
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.ZoneEditorDialog
import app.sabbaq.ui.ZoneJson
import kotlinx.coroutines.launch

/** Whether a country's list or switch on screen differs from what the server holds: only then is it kept as a draft. */
internal object AdminZoneDrafts {
    fun changed(policy: AdminZones.Policy, country: String, enabled: Boolean, zonesJson: String): Boolean {
        val saved = policy.countries[country] ?: AdminZones.Country()
        return enabled != saved.enabled || zonesJson != ZoneJson.write(ZoneJson.parse(saved.zonesJson))
    }
}

/**
 * «استثناءات الوجهة الافتراضية»: the exclude zones every driver of a country gets by default (each
 * driver may switch them off for themselves), whether they apply to that country now, and the zone
 * limits — how many own zones a driver may have on, and how far a shared zone still applies.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AdminZonesCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var policy by remember { mutableStateOf<AdminZones.Policy?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var asking by remember { mutableStateOf<AdminAsk?>(null) }
    // One publish to the fleet at a time (audit 20 U-04).
    val zonesGate = remember { app.sabbaq.admin.AdminActionGate() }
    // A country's unsaved list and switch, kept while the other country is shown and while the limits are saved.
    val drafts = remember { androidx.compose.runtime.mutableStateMapOf<String, Pair<Boolean, List<EditableZone>>>() }
    var country by remember { mutableStateOf(AdminZones.COUNTRIES.first()) }
    var enabled by remember { mutableStateOf(false) }
    var zones by remember { mutableStateOf<List<EditableZone>>(emptyList()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    var maxZones by remember { mutableStateOf("") }
    val context = LocalContext.current
    var cities by remember { mutableStateOf<List<MapPack>>(emptyList()) }
    // The city the list shows: null = every zone, "" = the country-wide ones, else a city id.
    var cityFilter by remember { mutableStateOf<String?>(null) }
    var describing by remember { mutableStateOf<Int?>(null) }
    var proximity by remember { mutableStateOf("") }
    // The whole country's list as text (what the retired web panel offered): paste, edit, apply.
    var textDraft by remember { mutableStateOf<String?>(null) }
    var textError by remember { mutableStateOf<String?>(null) }
    // The administration's own ready-zone tabs (0121), and the one being added or renamed.
    val custom = remember(policy?.categoriesJson) { SharedZones.customCategories(policy?.categoriesJson ?: "[]") }
    val order = remember(custom) { SharedZones.order(custom) }
    var tabEditing by remember { mutableStateOf<SharedZones.Category?>(null) }
    // The tab the list shows: null = every tab.
    var tabFilter by remember { mutableStateOf<String?>(null) }

    fun showLimits(p: AdminZones.Policy) {
        policy = p
        maxZones = p.defaultMax.toString(); proximity = p.proximityKm.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
    }
    fun show(p: AdminZones.Policy) {
        showLimits(p)
        drafts[country]?.let { (on, list) -> enabled = on; zones = list; return }
        val c = p.countries[country] ?: AdminZones.Country()
        enabled = c.enabled; zones = ZoneJson.parse(c.zonesJson)
    }
    fun switchCountry(next: String) {
        if (next == country) return
        policy?.let { p -> if (AdminZoneDrafts.changed(p, country, enabled, ZoneJson.write(zones))) drafts[country] = enabled to zones else drafts.remove(country) }
        country = next
        // The new country's zones in the same step: one frame with this country and the other's zones could save them
        // over it (audit 20 M-03).
        policy?.let(::show)
    }

    LaunchedEffect(country) { policy?.let(::show); cityFilter = null; tabFilter = null }
    LaunchedEffect(country) { cities = runCatching { app.sabbaq.admin.AdminCities.of(context, country) }.getOrDefault(emptyList()) }
    fun cityName(id: String): String = when {
        id.isBlank() -> if (ar) "كل الدولة" else "Whole country"
        else -> cities.firstOrNull { it.id == id }?.let { if (ar) it.name_ar else it.name_en } ?: id
    }
    fun categoryName(c: String): String = custom.firstOrNull { it.id == c }?.let { if (ar) it.ar else it.en } ?: when (c) {
        "airport" -> if (ar) "مطار" else "Airport"
        "hospital" -> if (ar) "مستشفى" else "Hospital"
        "embassy" -> if (ar) "سفارة" else "Embassy"
        "government" -> if (ar) "جهة حكومية" else "Government"
        else -> if (ar) "أخرى" else "Other"
    }
    fun saveTabs(next: List<SharedZones.Category>) {
        val base = policy ?: return
        scope.launch {
            busy = true
            // Only the tabs: the limits and the zone list being edited stay as typed.
            AdminZones.saveCategories(next, base).fold({
                policy = it
                message = success(if (ar) "حُفظت التبويبات. يظهر التبويب للسائقين متى كانت فيه أماكن منشورة في مدينتهم، مع تحديثهم التالي."
                    else "Tabs saved. Drivers see a tab once it holds published places in their city, on their next refresh.")
            }, { message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.") })
            busy = false
        }
    }
    LaunchedEffect(reload) {
        busy = true
        AdminZones.policy().fold({ show(it) }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل مناطق الاستثناء." else "Could not load the exclude zones.")
        })
        busy = false
    }

    AdminAskDialog(asking) { asking = null }
    SabbaqCard(title = stringResource(R.string.ad_default_destination_exclusions),
        modifier = Modifier.testTag("admin-zones")) {
        Text(
            stringResource(R.string.ad_these_destinations_apply_automatically_to),
            style = MaterialTheme.typography.bodySmall,
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AdminZones.COUNTRIES.forEach { c ->
                SabbaqChip(selected = country == c, onClick = { switchCountry(c) }, enabled = !busy,
                    label = { Text(if (c == "SA") (stringResource(R.string.ad_saudi_arabia)) else (stringResource(R.string.ad_jordan))) },
                    modifier = Modifier.testTag("admin-zones-country-$c"))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ad_apply_them_to_this_country), modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = policy != null && !busy, modifier = Modifier.testTag("admin-zones-enabled"))
        }
        Text(
            if (enabled) (stringResource(R.string.ad_the_zones_below_apply_to))
            else (stringResource(R.string.ad_no_exclusion_applies_to_this)),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (zones.isEmpty()) Text(stringResource(R.string.zone_none), style = MaterialTheme.typography.bodySmall)
        // By city: every city that has zones, and the country-wide ones; a driver sees only their city's.
        val usedCities = zones.map { it.city }.distinct().sortedBy { cityName(it) }
        if (zones.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SabbaqChip(selected = cityFilter == null, onClick = { cityFilter = null },
                    label = { Text((stringResource(app.sabbaq.R.string.afe_target_all)) + " (" + zones.size + ")") }, modifier = Modifier.testTag("admin-zones-city-all"))
                usedCities.forEach { c ->
                    SabbaqChip(selected = cityFilter == c, onClick = { cityFilter = c },
                        label = { Text(cityName(c) + " (" + zones.count { it.city == c } + ")") }, modifier = Modifier.testTag("admin-zones-city-$c"))
                }
            }
        }
        // By tab, as the driver sees them (owner, 2026-11-22): a new place added while a tab is chosen goes into it.
        val inCity = zones.filter { cityFilter == null || it.city == cityFilter }
        val usedTabs = order.filter { cat -> inCity.any { SharedZones.categoryOf(it.category, order) == cat } || custom.any { it.id == cat } }
        if (zones.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).testTag("admin-zones-tabs"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SabbaqChip(selected = tabFilter == null, onClick = { tabFilter = null },
                    label = { Text((stringResource(app.sabbaq.R.string.afe_target_all)) + " (" + inCity.size + ")") }, modifier = Modifier.testTag("admin-zones-tab-all"))
                usedTabs.forEach { cat ->
                    SabbaqChip(selected = tabFilter == cat, onClick = { tabFilter = cat },
                        label = { Text(categoryName(cat) + " (" + inCity.count { SharedZones.categoryOf(it.category, order) == cat } + ")") },
                        modifier = Modifier.testTag("admin-zones-tab-$cat"))
                }
            }
        }
        val shown = zones.withIndex().filter { (cityFilter == null || it.value.city == cityFilter) &&
            (tabFilter == null || SharedZones.categoryOf(it.value.category, order) == tabFilter) }
        // Only the rows on screen are composed (audit 20 N-01: up to 500 places were all drawn at once).
        val groups = order.map { cat -> cat to shown.filter { SharedZones.categoryOf(it.value.category, order) == cat } }.filter { it.second.isNotEmpty() }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp).testTag("admin-zones-list")) {
            groups.forEach { (cat, group) ->
                item(key = "h:$cat") { Text(categoryName(cat) + " (" + group.size + ")", style = MaterialTheme.typography.titleSmall) }
                items(group.size, key = { "z:" + group[it].index }) { k ->
                    val (i, z) = group[k]
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(z.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(cityName(z.city) + " · " + z.points.size + (stringResource(R.string.ad_corners)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { describing = i }, enabled = !busy) { Text(stringResource(R.string.ad_city_type)) }
                        TextButton(onClick = { editing = i }, enabled = !busy) { Text(stringResource(R.string.ad_shape)) }
                        TextButton(onClick = { deleting = i }, enabled = !busy) { Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
        SabbaqButton(stringResource(app.sabbaq.R.string.zp_new_zone), onClick = { adding = true }, style = SabbaqButtonStyle.Secondary,
            enabled = policy != null && !busy && zones.size < AdminZones.MAX_ZONES, modifier = Modifier.testTag("admin-zones-new"))
        // The ready lists: Saudi Arabia's (docs/default-zones-sa.json, the seed of 0028 and 0072) and Jordan's airports
        // (audit 20 N-05: Jordan had none). Read off the main thread (N-01: 2,700 lines read on a tap).
        run {
            val file = if (country == "SA") "zones/default_zones_sa.json" else "zones/default_zones_jo.json"
            SabbaqButton(stringResource(if (country == "SA") R.string.ad_add_the_ready_list_airports else R.string.ad_add_the_ready_list_jo),
                style = SabbaqButtonStyle.Secondary, enabled = policy != null && !busy, modifier = Modifier.testTag("admin-zones-ready"), onClick = {
                    scope.launch {
                        val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { context.assets.open(file).bufferedReader().use { it.readText() } }.getOrNull()?.let(ZoneJson::parse).orEmpty()
                        }
                        // A place already in the list by its name in any city, or at the same spot under another name or
                        // a corrected city (audit 29 F-01: renamed or moved, it was added a second time).
                        val names = zones.map { it.name.trim().lowercase() }.toSet()
                        fun mid(z: app.sabbaq.ui.EditableZone) = z.points.sumOf { it.latitude } / z.points.size to z.points.sumOf { it.longitude } / z.points.size
                        val spots = zones.filter { it.points.isNotEmpty() }.map(::mid)
                        val added = ready.filter { r ->
                            val (la, lo) = mid(r)
                            r.name.trim().lowercase() !in names && spots.none { (a, b) -> kotlin.math.abs(a - la) < 0.003 && kotlin.math.abs(b - lo) < 0.003 }
                        }.take(AdminZones.MAX_ZONES - zones.size)
                        zones = zones + added
                        message = info(if (ar) "أُضيفت ${added.size} منطقة (الموجود مسبقًا لم يتكرر). راجعها ثم اضغط «تحديث استثناءات الوجهة الافتراضية» للنشر."
                            else "${added.size} zones added (existing ones were not repeated). Review them, then press «Update the default destination exclusions» to publish.")
                    }
                })
        }
        SabbaqButton(stringResource(R.string.ad_edit_the_list_as_text), style = SabbaqButtonStyle.Secondary,
            enabled = policy != null && !busy, modifier = Modifier.testTag("admin-zones-text"),
            onClick = { textDraft = ZoneJson.write(zones); textError = null })
        AdminZonesTools(country, zones, cityFilter, cities, order, enabled = policy != null && !busy,
            onOpen = { i -> if (i in zones.indices) editing = i },
            onImport = { added -> zones = zones + added }, notify = { message = it })
        SabbaqButton(stringResource(R.string.ad_update_the_default_destination_exclusions),
            enabled = policy != null && !busy, busy = busy, busyText = stringResource(app.sabbaq.R.string.ma_logout_saving_btn),
            modifier = Modifier.testTag("admin-zones-save"), onClick = {
                // The country, its list, its switch and the list it was loaded as, all as checked here (audit 29 H-05: the
                // confirmation read them again, so switching country while it was open saved the other country's list).
                val saving = country
                val written = ZoneJson.write(zones)
                val savingEnabled = enabled
                val savingBase = policy?.countries?.get(saving) ?: AdminZones.Country()
                // The outlines are checked and the change summed up before the fleet gets them (audit 20 H-03).
                val check = app.sabbaq.admin.AdminZoneGeometry.check(written, saving, ar)
                if (check.errors.isNotEmpty()) { message = failure(check.errors.take(5).joinToString("\n")); return@SabbaqButton }
                val diff = app.sabbaq.admin.AdminZoneGeometry.diff(policy?.countries?.get(saving)?.zonesJson ?: "[]", written)
                val summary = (if (ar) "تُضاف ${diff.added}، وتُعدَّل ${diff.changed}، وتُحذف ${diff.removed}." else "${diff.added} added, ${diff.changed} changed, ${diff.removed} removed.") +
                    (if (enabled != (policy?.countries?.get(saving)?.enabled ?: enabled)) (if (ar) (if (enabled) " ويُشغَّل الاستثناء للدولة." else " ويُطفأ الاستثناء للدولة.") else (if (enabled) " The country's list is switched on." else " The country's list is switched off.")) else "") +
                    check.warnings.take(5).joinToString("") { "\n• $it" }
                asking = AdminAsk(AdminAsk.Kind.ZONES_SAVE, if (saving == "SA") (if (ar) "السعودية" else "Saudi Arabia") else (if (ar) "الأردن" else "Jordan"), detail = summary) {
                    scope.launch { zonesGate.run {
                        busy = true
                        AdminZones.saveCountry(saving, savingEnabled, written, savingBase).fold({
                            drafts.remove(saving)
                            show(it)
                            message = success(if (ar) "حُفظت المناطق (الإصدار ${it.version}). يتلقاها السائقون مع إشعار عند التحديث التالي." else "Zones saved (version ${it.version}). Drivers get them, with a notification, on their next refresh.")
                        }, { message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.") })
                        busy = false
                    } }
                }
            })
        if (drafts.keys.any { it != country }) Text(stringResource(R.string.ad_zones_unsaved_other_country), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

        // The ready-zone tabs (owner, 2026-11-22): the administration adds its own beside the built-in kinds, remotely.
        Text(stringResource(R.string.ad_zone_tabs), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.ad_zone_tabs_help), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Every country's saved places parsed once per policy, not per tab on every keystroke (audit 05 N-06).
        val savedByTab = androidx.compose.runtime.remember(policy) {
            policy?.countries?.values.orEmpty().flatMap { co -> ZoneJson.parse(co.zonesJson) }.groupingBy { it.category }.eachCount()
        }
        custom.forEach { c ->
            // Places of the tab in every country as saved, and in the list being edited here.
            val saved = savedByTab[c.id] ?: 0
            // Another country's unsaved list counts too (audit 29 H-05): deleting the tab would leave its places orphaned.
            val inUse = saved > 0 || zones.any { it.category == c.id } || drafts.values.any { (_, list) -> list.any { it.category == c.id } }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("admin-zone-tab-${c.id}")) {
                Column(Modifier.weight(1f)) {
                    Text(if (ar) c.ar else c.en, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.ad_zone_tab_meta, c.id, saved), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { tabEditing = c }, enabled = !busy) { Text(stringResource(R.string.ad_zone_tab_rename)) }
                TextButton(onClick = { if (tabFilter == c.id) tabFilter = null; saveTabs(custom.filter { it.id != c.id }) }, enabled = !busy && !inUse) {
                    Text(stringResource(app.sabbaq.R.string.sup_discard), color = if (inUse) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                }
            }
        }
        SabbaqButton(stringResource(R.string.ad_zone_tab_add), onClick = { tabEditing = SharedZones.Category("", "", "") }, style = SabbaqButtonStyle.Secondary,
            enabled = policy != null && !busy && custom.size < SharedZones.MAX_CUSTOM_CATEGORIES, modifier = Modifier.testTag("admin-zone-tab-add"))

        Text(stringResource(R.string.ad_zone_limits), style = MaterialTheme.typography.titleSmall)
        AdminField(stringResource(R.string.ad_zones_a_driver_may_have), maxZones,
            { maxZones = app.sabbaq.admin.AdminInputs.digits(it).take(3) }, enabled = policy != null && !busy)
        AdminField(stringResource(R.string.ad_the_engine_ignores_default_zones), proximity,
            { proximity = app.sabbaq.admin.AdminInputs.normalizeDigits(it).filter { c -> c in '0'..'9' || c == '.' }.take(6) }, enabled = policy != null && !busy)
        SabbaqButton(stringResource(R.string.ad_save_zone_limits), enabled = policy != null && !busy, style = SabbaqButtonStyle.Secondary,
            modifier = Modifier.testTag("admin-zones-limits-save"), onClick = {
                val m = app.sabbaq.admin.AdminInputs.normalizeDigits(maxZones).trim().toIntOrNull()
                val km = app.sabbaq.admin.AdminInputs.normalizeDigits(proximity).trim().replace('٫', '.').toDoubleOrNull()
                if (m == null || m !in 0..100 || km == null || km !in 0.0..1000.0) {
                    message = failure(if (ar) "تحقق من الأرقام: الحد من 0 إلى 100، والمسافة من 0 إلى 1000." else "Check the numbers: the limit is 0-100 and the distance 0-1000.")
                    return@SabbaqButton
                }
                scope.launch {
                    busy = true
                    // Only the limits: the zone list being edited stays as typed (it was replaced by the server's).
                    // The button is enabled only with a loaded policy; it is the base the server compares with.
                    AdminZones.saveLimits(m, km, policy ?: AdminZones.Policy(0, m, km, emptyMap())).fold({ showLimits(it); message = success(if (ar) "حُفظت حدود المناطق." else "Zone limits saved.") }, {
                        message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.")
                    })
                    busy = false
                }
            })
        AdminNoticeLine(message)
        // Unsaved changes are asked about before they go (F-01: one tap dropped both countries' edits).
        SabbaqButton(stringResource(R.string.ad_reload), onClick = {
            val unsaved = drafts.isNotEmpty() || policy?.let { p -> AdminZoneDrafts.changed(p, country, enabled, ZoneJson.write(zones)) } == true
            if (unsaved) asking = AdminAsk(AdminAsk.Kind.DISCARD) { drafts.clear(); reload++ } else { drafts.clear(); reload++ }
        }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
        // A restored policy replaces what is on screen; a country's unsaved draft would publish over it, so it goes.
        AdminZoneHistory(session, policy?.version, onRestored = { p -> drafts.clear(); show(p) })
    }

    if (adding || editing != null) {
        val index = editing
        ZoneEditorDialog(
            initial = index?.let { zones.getOrNull(it) },
            initialExclude = true,
            // The server's zone rules know no other names.
            showAliases = false,
            onDismiss = { adding = false; editing = null },
            onSave = { zone, _ ->
                if (index == null) {
                    zones = zones + zone.copy(active = true, pending = false, city = cityFilter.orEmpty(), category = tabFilter ?: "other")
                    describing = zones.lastIndex
                } else if (index in zones.indices) {
                    // The list may have been reloaded while the editor was open (audit 20 M-03): only a zone still there.
                    val before = zones[index]
                    zones = zones.toMutableList().also { it[index] = zone.copy(pending = false, city = before.city, category = before.category, id = before.id) }
                }
                adding = false; editing = null
            },
        )
    }
    textDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { textDraft = null },
            title = { Text(stringResource(R.string.ad_the_country_s_zones_as)) },
            text = {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.ad_zones_json_help,
                        AdminZones.MAX_ZONES, order.joinToString(stringResource(R.string.ad_zones_category_join))),
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(draft, { textDraft = it; textError = null }, minLines = 8,
                        textStyle = MaterialTheme.typography.bodySmall.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                        modifier = Modifier.fillMaxWidth().testTag("admin-zones-text-field"))
                    textError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("admin-zones-text-apply"), onClick = {
                    val problem = AdminZoneText.problem(draft, ar, order)
                    if (problem != null) textError = problem
                    else {
                        zones = app.sabbaq.admin.AdminZones.keepIds(zones, ZoneJson.parse(draft.trim().ifEmpty { "[]" }))
                        textDraft = null
                        message = info(if (ar) "طُبّقت ${zones.size} منطقة. اضغط «تحديث استثناءات الوجهة الافتراضية» للنشر."
                            else "${zones.size} zones applied. Press «Update the default destination exclusions» to publish.")
                    }
                }) { Text(stringResource(app.sabbaq.R.string.ps_apply)) }
            },
            dismissButton = { TextButton(onClick = { textDraft = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
        )
    }
    describing?.let { i ->
        val z = zones.getOrNull(i)
        if (z == null) { describing = null; return@let }
        var city by remember(i) { mutableStateOf(z.city) }
        var category by remember(i) { mutableStateOf(z.category.ifBlank { "other" }) }
        AlertDialog(
            onDismissRequest = { describing = null },
            title = { Text(z.name) },
            text = {
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.ad_city_a_driver_sees_only), style = MaterialTheme.typography.titleSmall)
                    (listOf("") + cities.map { it.id }).forEach { c ->
                        SabbaqChip(selected = city == c, onClick = { city = c }, label = { Text(cityName(c)) }, modifier = Modifier.testTag("admin-zone-city-$c"))
                    }
                    Text(stringResource(R.string.ad_type), style = MaterialTheme.typography.titleSmall)
                    order.forEach { c ->
                        SabbaqChip(selected = category == c, onClick = { category = c }, label = { Text(categoryName(c)) }, modifier = Modifier.testTag("admin-zone-cat-$c"))
                    }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("admin-zone-describe-ok"), onClick = {
                    if (i in zones.indices) zones = zones.toMutableList().also { it[i] = z.copy(city = city, category = category) }
                    describing = null
                }) { Text(stringResource(app.sabbaq.R.string.ss_done)) }
            },
        )
    }
    tabEditing?.let { start ->
        val isNew = start.id.isEmpty()
        var id by remember(start) { mutableStateOf(start.id) }
        var nameAr by remember(start) { mutableStateOf(start.ar) }
        var nameEn by remember(start) { mutableStateOf(start.en) }
        val idOk = !isNew || (SharedZones.validCategoryId(id) && custom.none { it.id == id })
        val max = SharedZones.MAX_CATEGORY_NAME
        val ok = idOk && nameAr.trim().length in 1..max && nameEn.trim().length in 1..max
        AlertDialog(
            onDismissRequest = { tabEditing = null },
            title = { Text(stringResource(if (isNew) R.string.ad_zone_tab_add else R.string.ad_zone_tab_rename)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isNew) {
                        AdminField(stringResource(R.string.ad_zone_tab_id), id,
                            { v -> id = v.lowercase().filter { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '_' || ch == '-' }.take(30) })
                        if (id.isNotEmpty() && !idOk) Text(stringResource(R.string.ad_zone_tab_id_bad), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                    AdminField(stringResource(R.string.ad_zone_tab_name_ar), nameAr, { nameAr = it.take(max) })
                    AdminField(stringResource(R.string.ad_zone_tab_name_en), nameEn, { nameEn = it.take(max) })
                }
            },
            confirmButton = {
                TextButton(enabled = ok && !busy, modifier = Modifier.testTag("admin-zone-tab-ok"), onClick = {
                    val c = SharedZones.Category(id, nameAr.trim(), nameEn.trim())
                    saveTabs(if (isNew) custom + c else custom.map { if (it.id == c.id) c else it })
                    tabEditing = null
                }) { Text(stringResource(app.sabbaq.R.string.ss_done)) }
            },
            dismissButton = { TextButton(onClick = { tabEditing = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
        )
    }
    deleting?.let { i ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.ad_delete_the_default_zone)) },
            text = { Text(zones.getOrNull(i)?.name.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { zones = zones.filterIndexed { k, _ -> k != i }; deleting = null }) {
                    Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
        )
    }
}

/** One driver's own zone limit; empty returns them to the default. */
@Composable
internal fun AdminDriverZoneLimitDialog(session: AdminSession, driverId: String, driverName: String, onDismiss: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var limit by remember { mutableStateOf<AdminZones.DriverLimit?>(null) }
    var value by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(driverId) {
        AdminZones.driverLimit(driverId).fold({ limit = it; value = it.own?.toString().orEmpty() }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل حد المناطق." else "Could not load the zone limit.").text
        })
        busy = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ad_driver_zone_limit, driverName)) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                limit?.let {
                    Text(stringResource(R.string.ad_default_limit_0_no_limit, it.default), style = MaterialTheme.typography.bodySmall)
                    it.country?.let { c -> Text(stringResource(R.string.ad_driver_zone_country,
                        if (c == "JO") stringResource(R.string.ad_country_jo) else stringResource(R.string.ad_country_sa)), style = MaterialTheme.typography.bodySmall) }
                }
                AdminField(stringResource(R.string.ad_this_driver_s_limit_empty), value,
                    { value = app.sabbaq.admin.AdminInputs.digits(it).take(3) }, enabled = !busy)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && limit != null, modifier = Modifier.testTag("admin-driver-zone-limit-save"), onClick = {
                val n = app.sabbaq.admin.AdminInputs.normalizeDigits(value).trim().toIntOrNull()
                if (value.isNotEmpty() && (n == null || n !in 0..100)) {
                    message = if (ar) "الحد من 0 إلى 100." else "The limit is 0-100."
                    return@TextButton
                }
                scope.launch {
                    busy = true
                    AdminZones.setDriverLimit(driverId, n).fold({ onDismiss() }, {
                        message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ." else "We could not confirm the save.").text
                    })
                    busy = false
                }
            }) { Text(stringResource(R.string.ad_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
    )
}
