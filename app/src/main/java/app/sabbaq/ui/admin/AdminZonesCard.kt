package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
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
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.ui.EditableZone
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.ZoneEditorDialog
import app.sabbaq.ui.ZoneJson
import kotlinx.coroutines.launch

/**
 * «استثناءات الوجهة الافتراضية»: the exclude zones every driver of a country gets by default (each
 * driver may switch them off for themselves), whether they apply to that country now, and the zone
 * limits — how many own zones a driver may have on, and how far a shared zone still applies.
 */
@Composable
internal fun AdminZonesCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var policy by remember { mutableStateOf<AdminZones.Policy?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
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

    fun show(p: AdminZones.Policy) {
        policy = p
        val c = p.countries[country] ?: AdminZones.Country()
        enabled = c.enabled; zones = ZoneJson.parse(c.zonesJson)
        maxZones = p.defaultMax.toString(); proximity = p.proximityKm.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
    }

    LaunchedEffect(country) { policy?.let(::show); cityFilter = null }
    LaunchedEffect(Unit) { cities = runCatching { MapPackStore.cities(context) }.getOrDefault(emptyList()) }
    fun cityName(id: String): String = when {
        id.isBlank() -> if (ar) "كل الدولة" else "Whole country"
        else -> cities.firstOrNull { it.id == id }?.let { if (ar) it.name_ar else it.name_en } ?: id
    }
    fun categoryName(c: String): String = when (c) {
        "airport" -> if (ar) "مطار" else "Airport"
        "hospital" -> if (ar) "مستشفى" else "Hospital"
        "embassy" -> if (ar) "سفارة" else "Embassy"
        "government" -> if (ar) "جهة حكومية" else "Government"
        else -> if (ar) "أخرى" else "Other"
    }
    LaunchedEffect(reload) {
        busy = true
        AdminZones.policy().fold({ show(it); message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل مناطق الاستثناء." else "Could not load the exclude zones.").text
        })
        busy = false
    }

    SabbaqCard(title = if (ar) "استثناءات الوجهة الافتراضية" else "Default destination exclusions", icon = Icons.Outlined.Place,
        modifier = Modifier.testTag("admin-zones")) {
        Text(
            if (ar) "هذه الوجهات تُطبَّق تلقائيًا على كل سائقي الدولة المختارة كاستثناء افتراضي (يستطيع السائق إيقافها لنفسه). تُنفَّذ بأمان: لا تُرفض الرحلة إلا إذا تأكّد أن وجهتها داخل المنطقة."
            else "These destinations apply automatically to every driver of the chosen country as a default exclusion (a driver can switch them off for themselves). They act safely: a ride is rejected only when its destination is known to be inside the zone.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AdminZones.COUNTRIES.forEach { c ->
                SabbaqChip(selected = country == c, onClick = { country = c }, enabled = !busy,
                    label = { Text(if (c == "SA") (if (ar) "السعودية" else "Saudi Arabia") else (if (ar) "الأردن" else "Jordan")) },
                    modifier = Modifier.testTag("admin-zones-country-$c"))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (ar) "تطبيقها على هذه الدولة" else "Apply them to this country", modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = policy != null && !busy, modifier = Modifier.testTag("admin-zones-enabled"))
        }
        Text(
            if (enabled) (if (ar) "تُطبَّق المناطق أدناه على هذه الدولة." else "The zones below apply to this country.")
            else (if (ar) "لا يُطبَّق أي استثناء على هذه الدولة (المناطق محفوظة)." else "No exclusion applies to this country (the zones are kept)."),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (zones.isEmpty()) Text(if (ar) "لا توجد مناطق بعد" else "No zones yet", style = MaterialTheme.typography.bodySmall)
        // By city: every city that has zones, and the country-wide ones; a driver sees only their city's.
        val usedCities = zones.map { it.city }.distinct().sortedBy { cityName(it) }
        if (zones.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SabbaqChip(selected = cityFilter == null, onClick = { cityFilter = null },
                    label = { Text((if (ar) "الكل" else "All") + " (" + zones.size + ")") }, modifier = Modifier.testTag("admin-zones-city-all"))
                usedCities.forEach { c ->
                    SabbaqChip(selected = cityFilter == c, onClick = { cityFilter = c },
                        label = { Text(cityName(c) + " (" + zones.count { it.city == c } + ")") }, modifier = Modifier.testTag("admin-zones-city-$c"))
                }
            }
        }
        val shown = zones.withIndex().filter { cityFilter == null || it.value.city == cityFilter }
        Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()).testTag("admin-zones-list")) {
            SharedZones.CATEGORIES.forEach { cat ->
                val group = shown.filter { (it.value.category.takeIf { c -> c in SharedZones.CATEGORIES } ?: "other") == cat }
                if (group.isEmpty()) return@forEach
                Text(categoryName(cat) + " (" + group.size + ")", style = MaterialTheme.typography.titleSmall)
                group.forEach { (i, z) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(z.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(cityName(z.city) + " · " + z.points.size + (if (ar) " نقطة" else " corners"),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { describing = i }, enabled = !busy) { Text(if (ar) "المدينة والنوع" else "City & type") }
                        TextButton(onClick = { editing = i }, enabled = !busy) { Text(if (ar) "الحدود" else "Shape") }
                        TextButton(onClick = { deleting = i }, enabled = !busy) { Text(if (ar) "حذف" else "Delete", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
        SabbaqButton(if (ar) "منطقة جديدة" else "New zone", onClick = { adding = true }, style = SabbaqButtonStyle.Secondary,
            enabled = policy != null && !busy && zones.size < AdminZones.MAX_ZONES, modifier = Modifier.testTag("admin-zones-new"))
        if (country == "SA") {
            // The ready list (docs/default-zones-sa.json): airports and the Diplomatic Quarter, each with its city and type.
            SabbaqButton(if (ar) "إضافة القائمة الجاهزة (مطارات وحي السفارات)" else "Add the ready list (airports and the Diplomatic Quarter)",
                style = SabbaqButtonStyle.Secondary, enabled = policy != null && !busy, modifier = Modifier.testTag("admin-zones-ready"), onClick = {
                    val ready = runCatching { context.assets.open("zones/default_zones_sa.json").bufferedReader().use { it.readText() } }
                        .getOrNull()?.let(ZoneJson::parse).orEmpty()
                    val have = zones.map { it.city to it.name.trim() }.toSet()
                    val added = ready.filter { (it.city to it.name.trim()) !in have }.take(AdminZones.MAX_ZONES - zones.size)
                    zones = zones + added
                    message = if (ar) "أُضيفت ${added.size} منطقة (الموجود مسبقًا لم يتكرر). راجعها ثم اضغط «تحديث استثناءات الوجهة الافتراضية» للنشر."
                        else "${added.size} zones added (existing ones were not repeated). Review them, then press «Update the default destination exclusions» to publish."
                })
        }
        SabbaqButton(if (ar) "تحرير القائمة نصًا (JSON)" else "Edit the list as text (JSON)", style = SabbaqButtonStyle.Secondary,
            enabled = policy != null && !busy, modifier = Modifier.testTag("admin-zones-text"),
            onClick = { textDraft = ZoneJson.write(zones); textError = null })
        SabbaqButton(if (ar) "تحديث استثناءات الوجهة الافتراضية" else "Update the default destination exclusions",
            enabled = policy != null && !busy, busy = busy, busyText = if (ar) "جارٍ الحفظ…" else "Saving…",
            modifier = Modifier.testTag("admin-zones-save"), onClick = {
                scope.launch {
                    busy = true
                    AdminZones.saveCountry(country, enabled, ZoneJson.write(zones)).fold({
                        show(it)
                        message = if (ar) "حُفظت المناطق (الإصدار ${it.version}). يتلقاها السائقون مع إشعار عند التحديث التالي." else "Zones saved (version ${it.version}). Drivers get them, with a notification, on their next refresh."
                    }, { message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.").text })
                    busy = false
                }
            })

        Text(if (ar) "حدود المناطق" else "Zone limits", style = MaterialTheme.typography.titleSmall)
        AdminField(if (ar) "حدّ المناطق المفعّلة للمستخدمين (0 = بلا حد)" else "Zones a driver may have on (0 = no limit)", maxZones,
            { maxZones = it.filter(Char::isDigit).take(3) }, enabled = policy != null && !busy)
        AdminField(if (ar) "يتجاهل المحرك المناطق الافتراضية الأبعد من (كم، 0 = كلها)" else "The engine ignores default zones farther than (km, 0 = all)", proximity,
            { proximity = it.filter { c -> c.isDigit() || c == '.' }.take(6) }, enabled = policy != null && !busy)
        SabbaqButton(if (ar) "حفظ حدود المناطق" else "Save zone limits", enabled = policy != null && !busy, style = SabbaqButtonStyle.Secondary,
            modifier = Modifier.testTag("admin-zones-limits-save"), onClick = {
                val m = maxZones.toIntOrNull()
                val km = proximity.toDoubleOrNull()
                if (m == null || m !in 0..100 || km == null || km !in 0.0..1000.0) {
                    message = if (ar) "تحقق من الأرقام: الحد من 0 إلى 100، والمسافة من 0 إلى 1000." else "Check the numbers: the limit is 0-100 and the distance 0-1000."
                    return@SabbaqButton
                }
                scope.launch {
                    busy = true
                    AdminZones.saveLimits(m, km).fold({ show(it); message = if (ar) "حُفظت حدود المناطق." else "Zone limits saved." }, {
                        message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.").text
                    })
                    busy = false
                }
            })
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        SabbaqButton(if (ar) "إعادة التحميل" else "Reload", onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }

    if (adding || editing != null) {
        val index = editing
        ZoneEditorDialog(
            initial = index?.let { zones.getOrNull(it) },
            initialExclude = true,
            kindChoice = false,
            onDismiss = { adding = false; editing = null },
            onSave = { zone, _ ->
                if (index == null) {
                    zones = zones + zone.copy(active = true, pending = false, city = cityFilter.orEmpty(), category = "other")
                    describing = zones.lastIndex
                } else {
                    val before = zones[index]
                    zones = zones.toMutableList().also { it[index] = zone.copy(pending = false, city = before.city, category = before.category) }
                }
                adding = false; editing = null
            },
        )
    }
    textDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { textDraft = null },
            title = { Text(if (ar) "مناطق الدولة نصًا" else "The country's zones as text") },
            text = {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (ar) "قائمة JSON حتى ${AdminZones.MAX_ZONES} منطقة: [{\"name\":\"…\",\"city\":\"riyadh\",\"category\":\"airport\",\"active\":true,\"points\":[[خط العرض, خط الطول], …]}]. city معرّف مدينة خريطة المدينة (احذفه لكل الدولة)، وcategory أحد: ${AdminZoneText.CATEGORIES.joinToString(" أو ")}. «تطبيق» يستبدل القائمة الظاهرة، ولا يُنشر شيء قبل «تحديث استثناءات الوجهة الافتراضية»."
                        else "A JSON list of up to ${AdminZones.MAX_ZONES} zones: [{\"name\":\"…\",\"city\":\"riyadh\",\"category\":\"airport\",\"active\":true,\"points\":[[latitude, longitude], …]}]. city is a city map id (leave it out for the whole country); category is one of ${AdminZoneText.CATEGORIES.joinToString(", ")}. «Apply» replaces the list shown; nothing is published before «Update the default destination exclusions».",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(draft, { textDraft = it; textError = null }, minLines = 8,
                        textStyle = MaterialTheme.typography.bodySmall.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                        modifier = Modifier.fillMaxWidth().testTag("admin-zones-text-field"))
                    textError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("admin-zones-text-apply"), onClick = {
                    val problem = AdminZoneText.problem(draft, ar)
                    if (problem != null) textError = problem
                    else {
                        zones = ZoneJson.parse(draft.trim().ifEmpty { "[]" })
                        textDraft = null
                        message = if (ar) "طُبّقت ${zones.size} منطقة. اضغط «تحديث استثناءات الوجهة الافتراضية» للنشر."
                            else "${zones.size} zones applied. Press «Update the default destination exclusions» to publish."
                    }
                }) { Text(if (ar) "تطبيق" else "Apply") }
            },
            dismissButton = { TextButton(onClick = { textDraft = null }) { Text(if (ar) "إلغاء" else "Cancel") } },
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
                    Text(if (ar) "المدينة: السائق يرى أماكن مدينته فقط" else "City: a driver sees only their own city's places", style = MaterialTheme.typography.titleSmall)
                    (listOf("") + cities.map { it.id }).forEach { c ->
                        SabbaqChip(selected = city == c, onClick = { city = c }, label = { Text(cityName(c)) }, modifier = Modifier.testTag("admin-zone-city-$c"))
                    }
                    Text(if (ar) "النوع" else "Type", style = MaterialTheme.typography.titleSmall)
                    SharedZones.CATEGORIES.forEach { c ->
                        SabbaqChip(selected = category == c, onClick = { category = c }, label = { Text(categoryName(c)) }, modifier = Modifier.testTag("admin-zone-cat-$c"))
                    }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("admin-zone-describe-ok"), onClick = {
                    zones = zones.toMutableList().also { it[i] = z.copy(city = city, category = category) }
                    describing = null
                }) { Text(if (ar) "تم" else "Done") }
            },
        )
    }
    deleting?.let { i ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(if (ar) "حذف المنطقة الافتراضية" else "Delete the default zone") },
            text = { Text(zones.getOrNull(i)?.name.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { zones = zones.filterIndexed { k, _ -> k != i }; deleting = null }) {
                    Text(if (ar) "حذف" else "Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(if (ar) "إلغاء" else "Cancel") } },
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
        title = { Text(if (ar) "حدّ مناطق المستخدم: $driverName" else "Driver zone limit: $driverName") },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                limit?.let {
                    Text(if (ar) "الحد الافتراضي: ${it.default} (0 = بلا حد)" else "Default limit: ${it.default} (0 = no limit)", style = MaterialTheme.typography.bodySmall)
                }
                AdminField(if (ar) "حد هذا السائق (فارغ = الافتراضي)" else "This driver's limit (empty = default)", value,
                    { value = it.filter(Char::isDigit).take(3) }, enabled = !busy)
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && limit != null, modifier = Modifier.testTag("admin-driver-zone-limit-save"), onClick = {
                val n = value.toIntOrNull()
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
            }) { Text(if (ar) "حفظ" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (ar) "إلغاء" else "Cancel") } },
    )
}
