package app.sabbaq.ui.admin

import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminZoneGeometry
import app.sabbaq.admin.AdminZoneTools
import app.sabbaq.admin.AdminZones
import app.sabbaq.admin.R
import app.sabbaq.core.engine.zones.SharedZones
import app.sabbaq.core.maps.MapPack
import app.sabbaq.ui.EditableZone
import app.sabbaq.ui.MapZone
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.ZoneJson
import app.sabbaq.ui.ZoneMapDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The colour of each built-in tab on the city map; the administration's own tabs share the last one. */
private val TAB_COLORS = mapOf("airport" to "#1a73e8", "hospital" to "#dc2828", "embassy" to "#8e24aa", "government" to "#f57c00")
private const val OTHER_COLOR = "#546e7a"

/**
 * Before publishing (audit 20 U-02.2): how many zones are sound and which are not, each error opening its zone; the
 * chosen city's zones all on one map coloured by tab (§8.9); a place tried against the draft (§8.11); and GeoJSON in and
 * out (§8.12).
 */
@Composable
internal fun AdminZonesTools(country: String, zones: List<EditableZone>, cityFilter: String?, cities: List<MapPack>, order: List<String>,
                             enabled: Boolean, onOpen: (Int) -> Unit, onImport: (List<EditableZone>) -> Unit, notify: (AdminNotice) -> Unit) {
    val ar = LocaleManager.isArabic()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val check = remember(zones, country) { AdminZoneGeometry.check(ZoneJson.write(zones), country, ar) }
    var mapOpen by remember { mutableStateOf(false) }
    var place by rememberSaveable { mutableStateOf("") }

    // The health strip: sound and faulty counts, each fault a tap away from its zone.
    val bad = check.badZones
    Text(stringResource(R.string.ad_zones_health, zones.size - bad.size, bad.size, check.warnings.size), style = MaterialTheme.typography.titleSmall,
        color = if (bad.isEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.testTag("admin-zones-health"))
    check.errors.zip(check.errorAt).take(8).forEach { (text, at) ->
        Text("• $text", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).let { if (at >= 0) it.clickable { onOpen(at) } else it })
    }
    check.warnings.take(5).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

    SabbaqButton(stringResource(R.string.ad_zones_city_map), style = SabbaqButtonStyle.Secondary, enabled = enabled && zones.isNotEmpty(),
        modifier = Modifier.testTag("admin-zones-city-map"), onClick = { mapOpen = true })
    if (mapOpen) {
        val shown = zones.filter { cityFilter == null || it.city == cityFilter }
        ZoneMapDialog(stringResource(R.string.ad_zones_city_map), shown.map { z ->
            MapZone(z, exclude = true, color = TAB_COLORS[SharedZones.categoryOf(z.category, order)] ?: OTHER_COLOR)
        }, focus = null, onDismiss = { mapOpen = false })
    }

    // A destination as a ride app writes it, or a point, tried against the draft before anyone gets it.
    AdminField(stringResource(R.string.ad_zones_try), place, { place = it.take(200) }, maxLength = 200, modifier = Modifier.testTag("admin-zones-try"))
    if (place.isNotBlank()) {
        val point = AdminZoneTools.parsePoint(place)
        val hits = (point?.let { AdminZoneTools.zonesAt(it.first, it.second, zones) } ?: emptyList()) + AdminZoneTools.zonesNamed(place, zones)
        val names = hits.distinct().mapNotNull { zones.getOrNull(it)?.name }
        Text(if (names.isEmpty()) stringResource(if (point != null) R.string.ad_zones_try_none_point else R.string.ad_zones_try_none_name)
             else stringResource(R.string.ad_zones_try_hits, names.joinToString("، ")),
            style = MaterialTheme.typography.bodySmall, color = if (names.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
    }

    val openFile = app.sabbaq.ui.rememberLauncherOrNull(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherOrNull
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { s -> s.readBytes().takeIf { it.size <= 5_000_000 }?.toString(Charsets.UTF_8) } }.getOrNull()
            }
            val imported = text?.let { AdminZoneTools.importGeoJson(it, cities, order) }
            when {
                imported == null -> notify(failure(if (ar) "الملف ليس GeoJSON (أو أكبر من 5 م.ب)." else "The file is not GeoJSON (or larger than 5 MB)."))
                imported.zones.isEmpty() -> notify(failure(if (ar) "لا مضلع صالح في الملف." else "No usable polygon in the file."))
                else -> {
                    val room = AdminZones.MAX_ZONES - zones.size
                    onImport(imported.zones.take(room))
                    notify(info(if (ar) "أُضيفت ${minOf(room, imported.zones.size)} منطقة من الملف (تُبسَّط كل منطقة إلى ${app.sabbaq.core.engine.zones.ZoneCorners.MAX} زاوية على الأكثر)" +
                        (if (imported.skipped > 0) "، وتُخطي ${imported.skipped} شكل غير صالح" else "") + ". راجعها ثم انشر."
                        else "${minOf(room, imported.zones.size)} zones added from the file (each cut to ${app.sabbaq.core.engine.zones.ZoneCorners.MAX} corners at most)" +
                        (if (imported.skipped > 0) "; ${imported.skipped} unusable shapes skipped" else "") + ". Review them, then publish."))
                }
            }
        }
    }
    val saveFile = app.sabbaq.ui.rememberLauncherOrNull(ActivityResultContracts.CreateDocument("application/geo+json")) { uri ->
        if (uri == null) return@rememberLauncherOrNull
        scope.launch {
            val text = AdminZoneTools.exportGeoJson(zones)
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null }.getOrDefault(false)
            }
            notify(if (ok) success(if (ar) "صُدّرت ${zones.size} منطقة." else "${zones.size} zones exported.")
                   else failure(if (ar) "تعذر حفظ الملف." else "Could not save the file."))
        }
    }
    SabbaqButton(stringResource(R.string.ad_zones_geojson_import), style = SabbaqButtonStyle.Secondary, enabled = enabled && openFile != null && zones.size < AdminZones.MAX_ZONES,
        onClick = { openFile?.launch(arrayOf("application/geo+json", "application/json", "text/plain", "application/octet-stream")) })
    SabbaqButton(stringResource(R.string.ad_zones_geojson_export), style = SabbaqButtonStyle.Secondary, enabled = enabled && saveFile != null && zones.isNotEmpty(),
        onClick = { saveFile?.launch("sabbaq_zones_${country.lowercase()}.geojson") })
}

/**
 * The zone policy before each of its last 10 changes (0145, audit 20 §8.10): when, by whom, its zone counts, and «رجوع»
 * that publishes it again as a new version (full administrators; refused when the policy changed since it was loaded).
 */
@Composable
internal fun AdminZoneHistory(session: AdminSession, version: Int?, onRestored: (AdminZones.Policy) -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<AdminZones.Kept>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf<AdminZones.Kept?>(null) }
    LaunchedEffect(reload, version) { failed = false; AdminZones.history().fold({ rows = it }, { failed = true }) }
    Text(stringResource(R.string.ad_zones_history), style = MaterialTheme.typography.titleSmall)
    if (failed) {
        Text(stringResource(R.string.ad_zones_history_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { reload++ }) { Text(stringResource(app.sabbaq.R.string.ss_retry)) }
    }
    val list = rows
    if (list != null && list.isEmpty()) Text(stringResource(R.string.ad_zones_history_none), style = MaterialTheme.typography.bodySmall)
    list?.forEach { k ->
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.ad_zones_history_line, k.version, formatServerTime(k.savedAt), k.by ?: "—"), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.ad_zones_history_counts, k.sa, if (k.saOn) "✓" else "✗", k.jo, if (k.joOn) "✓" else "✗"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (session.role == AdminRoles.FULL && version != null) TextButton(onClick = { asking = k }) {
                Text(stringResource(R.string.ad_zones_history_restore), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    asking?.let { k ->
        AdminConfirm(stringResource(R.string.ad_zones_history_restore), stringResource(R.string.ad_zones_history_restore_q, k.version, k.sa, k.jo),
            stringResource(R.string.ad_zones_history_restore), onConfirm = {
                asking = null
                val expected = version ?: return@AdminConfirm
                scope.launch {
                    AdminZones.rollback(k.id, expected).fold({ p ->
                        onRestored(p)
                        AdminToast.show(success(if (ar) "عادت المناطق كما كانت قبل الإصدار ${k.version + 1} (الإصدار الجديد ${p.version})." else "The zones are back as before version ${k.version + 1} (new version ${p.version})."))
                        reload++
                    }, { AdminToast.show(session.failureOf(it, if (ar) "تعذر الرجوع؛ أعد التحميل." else "Could not restore; reload.")) })
                }
            }, onDismiss = { asking = null }, destructive = true)
    }
}
