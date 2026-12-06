package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminRepository
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * «تنبيهات الطريق» for the administration (0149, audit 31-10): the switch that turns the feature off for every phone at
 * once, the lifetime of a report (5 minutes to 24 hours), and the reports themselves with «remove» for a false one.
 */
@Composable
internal fun AdminRoadAlertsSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf(true) }
    var ttl by remember { mutableStateOf("60") }
    var listeners by remember { mutableIntStateOf(0) }
    var alerts by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        AdminRepository.roadAlertsBody().fold({ body ->
            val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
            if (o == null) notice = failure(if (ar) "تعذر تحميل التنبيهات." else "Could not load the alerts.")
            else {
                val s = o["settings"] as? JsonObject
                enabled = (s?.get("enabled") as? JsonPrimitive)?.content == "true"
                ttl = (s?.get("ttl_minutes") as? JsonPrimitive)?.content ?: "60"
                listeners = (o["listeners"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
                alerts = (o["alerts"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            }
        }, { notice = session.failureOf(it, if (ar) "تعذر تحميل التنبيهات." else "Could not load the alerts.") })
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-road-alerts"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "suggestions") { AdminReadySuggestionsCard(session) }
        item(key = "maintenance") { AdminMaintenanceCard(session) }
        item(key = "oem") { AdminOemGuidesCard(session) }
        item(key = "settings") {
            SabbaqCard(title = if (ar) "تنبيهات الطريق" else "Road alerts",
                subtitle = if (ar) "السائقون يبلّغون عن الشرطة والحواجز في مدينتهم. $listeners سائقًا يستقبلونها الآن."
                    else "Drivers report police and checkpoints in their city. $listeners drivers receive them now.") {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (ar) "التنبيهات مفعّلة لكل الجوالات" else "Alerts on for every phone", modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                OutlinedTextField(value = ttl, onValueChange = { ttl = app.sabbaq.admin.AdminInputs.digits(it).take(4) }, singleLine = true,
                    label = { Text(if (ar) "مدة البلاغ بالدقائق (5–1440)" else "Report lifetime in minutes (5–1440)") }, modifier = Modifier.fillMaxWidth())
                Text(if (ar) "كل «ما زال موجودًا» يبدأ المدة من جديد، و«اختفى» من سائقين يغلقه." else "Each «still there» starts the lifetime again; «gone» from two drivers closes it.",
                    style = MaterialTheme.typography.bodySmall)
                Button(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    val minutes = ttl.toIntOrNull()
                    if (minutes == null || minutes !in 5..1440) { notice = failure(if (ar) "المدة من 5 دقائق إلى 1440." else "The lifetime is 5 to 1440 minutes."); return@Button }
                    busy = true
                    scope.launch {
                        AdminRepository.setRoadAlerts(enabled, minutes).fold({ notice = success(if (ar) "حُفظت الإعدادات." else "Settings saved.") },
                            { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
                        busy = false
                    }
                }) { Text(if (ar) "حفظ" else "Save") }
                AdminNoticeLine(notice)
            }
        }
        item(key = "broadcast") { AdminRoadAlertBroadcastCard(session, onSent = { reload++ }) }
        items(alerts, key = { (it["id"] as? JsonPrimitive)?.content ?: it.hashCode().toString() }) { a ->
            fun s(k: String) = (a[k] as? JsonPrimitive)?.content.orEmpty()
            SabbaqCard {
                Text(app.sabbaq.roadalerts.RoadAlerts.label(s("category"), ar) + " · " + s("city") + (s("place_name").takeIf { it.isNotEmpty() && it != "null" }?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.titleSmall)
                if (s("by_admin") == "true") Text(if (ar) "من الإدارة" else "From the administration", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                s("note").takeIf { it.isNotEmpty() && it != "null" }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text((if (ar) "الحالة: " else "Status: ") + s("status") + (if (ar) " · ما زال: " else " · still: ") + s("still_there_count") +
                    (if (ar) " · اختفى: " else " · gone: ") + s("gone_count"), style = MaterialTheme.typography.bodySmall)
                if (s("status") == "active") OutlinedButton(modifier = Modifier.heightIn(min = 48.dp), onClick = {
                    scope.launch {
                        AdminRepository.removeRoadAlert(s("id")).fold({ notice = success(if (ar) "حُذف البلاغ." else "Report removed."); reload++ },
                            { notice = session.failureOf(it, if (ar) "تعذر الحذف." else "Could not remove.") })
                    }
                }) { Text(if (ar) "حذف البلاغ" else "Remove report") }
            }
        }
    }
}

/**
 * «بثّ تنبيه طريق» (owner, 2026-12-06): the administration places an alert in one city, as a driver's report but marked
 * «من الإدارة» and with its own lifetime; every driver of that city who receives road alerts is told when within their
 * distance. The place is pasted from Google Maps (the coordinates of a long press, or a link that carries them).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AdminRoadAlertBroadcastCard(session: AdminSession, onSent: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var cities by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    var names by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var city by remember { mutableStateOf<String?>(null) }
    var category by remember { mutableStateOf("checkpoint") }
    var where by remember { mutableStateOf("") }
    var place by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var hours by remember { mutableIntStateOf(3) }
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    LaunchedEffect(Unit) {
        AdminRepository.driverCities().fold({ cities = it }, { cities = emptyList(); notice = session.failureOf(it, if (ar) "تعذر تحميل المدن." else "Could not load the cities.") })
        names = runCatching { app.sabbaq.admin.AdminCities.all(context).associate { it.id to (if (ar) it.name_ar else it.name_en) } }.getOrDefault(emptyMap())
    }
    fun nameOf(c: String) = names[c] ?: c
    val point = app.sabbaq.admin.AdminPoint.parse(where)
    SabbaqCard(title = if (ar) "بثّ تنبيه طريق" else "Broadcast a road alert",
        subtitle = if (ar) "يصل لسائقي المدينة الذين فعّلوا تنبيهات الطريق، بإشعار حين يكون قريبًا منهم، وعليه «من الإدارة»."
            else "Reaches the city's drivers who receive road alerts, notified when it is near them, marked «from the administration».",
        modifier = Modifier.testTag("admin-road-alert-broadcast")) {
        Text(if (ar) "المدينة" else "City", style = MaterialTheme.typography.labelLarge)
        when (val list = cities) {
            null -> Text(if (ar) "جارٍ تحميل المدن…" else "Loading the cities…", style = MaterialTheme.typography.bodySmall)
            else -> if (list.isEmpty()) Text(if (ar) "لا مدن بعد: تظهر المدينة حين يبلّغ جوال سائق فيها." else "No cities yet: a city shows once a driver's phone reports it.",
                style = MaterialTheme.typography.bodySmall)
            else androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                list.forEach { (c, n) ->
                    app.sabbaq.ui.SabbaqChip(selected = city == c, enabled = !busy, onClick = { city = c },
                        label = { Text(nameOf(c) + " (" + app.sabbaq.ui.ArabicCount.drivers(n) + ")") })
                }
            }
        }
        Text(if (ar) "النوع" else "Kind", style = MaterialTheme.typography.labelLarge)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("checkpoint", "police").forEach { k ->
                app.sabbaq.ui.SabbaqChip(selected = category == k, enabled = !busy, onClick = { category = k },
                    label = { Text(app.sabbaq.roadalerts.RoadAlerts.label(k, ar)) })
            }
        }
        OutlinedTextField(value = where, onValueChange = { where = it.take(400) }, enabled = !busy, singleLine = true,
            label = { Text(if (ar) "الموقع: الإحداثيات أو رابط خرائط جوجل" else "Place: coordinates or a Google Maps link") },
            supportingText = { Text(when {
                where.isBlank() -> if (ar) "في خرائط جوجل اضغط مطوّلًا على المكان وانسخ الأرقام التي تظهر (مثل 24.7136, 46.6753)."
                    else "In Google Maps, long-press the place and copy the numbers shown (like 24.7136, 46.6753)."
                point != null -> (if (ar) "الموقع: " else "Place: ") + app.sabbaq.core.Platform.fixed(point.lat, 5) + ", " + app.sabbaq.core.Platform.fixed(point.lng, 5)
                app.sabbaq.admin.AdminPoint.isShortLink(where) -> if (ar) "هذا الرابط المختصر لا يحمل الإحداثيات: انسخ الأرقام بالضغط المطوّل." else "This short link holds no coordinates: copy the numbers from a long press."
                else -> if (ar) "لم أجد إحداثيات في هذا النص." else "No coordinates found in this text."
            }) },
            isError = where.isNotBlank() && point == null, modifier = Modifier.fillMaxWidth().testTag("admin-road-alert-where"))
        OutlinedTextField(value = place, onValueChange = { place = it.take(80) }, enabled = !busy, singleLine = true,
            label = { Text(if (ar) "اسم المكان (اختياري)، مثل: طريق الملك فهد" else "Place name (optional), like: King Fahd Road") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = note, onValueChange = { note = it.take(140) }, enabled = !busy,
            label = { Text(if (ar) "ملاحظة (اختيارية)" else "Note (optional)") }, modifier = Modifier.fillMaxWidth())
        Text(if (ar) "يبقى" else "Stays", style = MaterialTheme.typography.labelLarge)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 3, 6, 12, 24).forEach { h ->
                app.sabbaq.ui.SabbaqChip(selected = hours == h, enabled = !busy, onClick = { hours = h },
                    label = { Text(hoursLabel(h, ar)) })
            }
        }
        Button(enabled = !busy && city != null && point != null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = { asking = true }) {
            Text(if (ar) "بثّ التنبيه" else "Broadcast the alert")
        }
        AdminNoticeLine(notice)
    }
    val c = city
    if (asking && c != null && point != null) AdminConfirm(
        title = if (ar) "بثّ تنبيه طريق؟" else "Broadcast a road alert?",
        text = if (ar) "«${app.sabbaq.roadalerts.RoadAlerts.label(category, true)}» في ${nameOf(c)}، يصل لسائقيها الذين فعّلوا تنبيهات الطريق حين يكونون قريبين منه، ويبقى ${hoursLabel(hours, true)}. هل تريد البث؟"
            else "«${app.sabbaq.roadalerts.RoadAlerts.label(category, false)}» in ${nameOf(c)}, to its drivers who receive road alerts when they are near it, for $hours h. Broadcast it?",
        confirm = if (ar) "بثّ" else "Broadcast",
        onConfirm = {
            asking = false
            busy = true
            scope.launch {
                AdminRepository.createRoadAlert(c, category, point.lat, point.lng, place, note, hours).fold({ n ->
                    notice = success(if (ar) "بُثّ التنبيه، وأُرسل لـ${app.sabbaq.ui.ArabicCount.drivers(n)} في ${nameOf(c)}." else "Broadcast, sent to $n drivers in ${nameOf(c)}.")
                    where = ""; place = ""; note = ""
                    onSent()
                }, { notice = session.failureOf(it, if (ar) "تعذر البث." else "Could not broadcast.") })
                busy = false
            }
        },
        onDismiss = { asking = false },
    )
}

/** «ساعة», «3 ساعات», «12 ساعة»: Arabic counts its hours by the number. */
private fun hoursLabel(h: Int, ar: Boolean): String = when {
    !ar -> if (h == 1) "1 hour" else "$h hours"
    h == 1 -> "ساعة"
    h in 3..10 -> "$h ساعات"
    else -> "$h ساعة"
}
