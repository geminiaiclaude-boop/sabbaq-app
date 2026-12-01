package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
        items(alerts, key = { (it["id"] as? JsonPrimitive)?.content ?: it.hashCode().toString() }) { a ->
            fun s(k: String) = (a[k] as? JsonPrimitive)?.content.orEmpty()
            SabbaqCard {
                Text(app.sabbaq.roadalerts.RoadAlerts.label(s("category"), ar) + " · " + s("city") + (s("place_name").takeIf { it.isNotEmpty() && it != "null" }?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.titleSmall)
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
