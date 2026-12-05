package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminRepository
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqChip
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * «المقترحات والبؤر للمناطق الجاهزة» (0154, audit 31-23): a city's road-report hotspots and the avoided areas at least
 * 5 different drivers suggested; no driver is named. A spot becomes a ready place (a circle, its name and kind, an end
 * date if wanted), and a ready-made post tells the drivers' groups where to switch it on.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminReadySuggestionsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var city by remember { mutableStateOf("riyadh") }
    var country by remember { mutableStateOf("SA") }
    var days by remember { mutableStateOf(30) }
    var spots by remember { mutableStateOf<List<Pair<String, JsonObject>>>(emptyList()) }
    var chosen by remember { mutableStateOf<JsonObject?>(null) }
    var name by remember { mutableStateOf("") }
    var radius by remember { mutableStateOf("0.5") }
    var category by remember { mutableStateOf("other") }
    var untilDays by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }

    fun load() = scope.launch {
        val hot = AdminRepository.roadHotspots(city.trim(), days.coerceAtMost(30)).getOrNull()
        val avoid = AdminRepository.avoidConsensus(city.trim(), days).getOrNull()
        fun rows(body: String?, kind: String) = runCatching { (Json.parseToJsonElement(body ?: "[]") as JsonArray).mapNotNull { (it as? JsonObject)?.let { o -> kind to o } } }.getOrDefault(emptyList())
        spots = rows(hot, "hot") + rows(avoid, "avoid")
        if (hot == null && avoid == null) notice = failure(if (ar) "تعذر التحميل." else "Could not load.")
        else notice = null
    }
    fun d(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0
    fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.content.orEmpty()

    SabbaqCard(title = if (ar) "المقترحات والبؤر للمناطق الجاهزة" else "Suggestions and hotspots for the ready places",
        subtitle = if (ar) "بؤر بلاغات الطريق، والمناطق المتجنَّبة التي اقترحها 5 سائقين مختلفين على الأقل؛ لا اسم لأي سائق." else "Road-report hotspots, and avoided areas at least 5 different drivers suggested; no driver is named.") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(city, { city = it.lowercase().filter { c -> c.isLetterOrDigit() || c in "_-" }.take(40) }, singleLine = true,
                label = { Text(if (ar) "معرّف المدينة" else "City id") }, modifier = Modifier.weight(1f))
            OutlinedTextField(country, { country = it.uppercase().take(2) }, singleLine = true, label = { Text(if (ar) "الدولة" else "Country") }, modifier = Modifier.weight(0.5f))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(7, 30, 90).forEach { n -> SabbaqChip(selected = days == n, onClick = { days = n }, label = { Text(if (ar) "$n يومًا" else "$n days") }, modifier = Modifier.heightIn(min = 48.dp)) }
        }
        Button(onClick = { load() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (ar) "عرض" else "Show") }
        spots.forEach { (kind, o) ->
            HorizontalDivider()
            Text(if (kind == "hot") (if (ar) "بؤرة بلاغات: ${s(o, "reports")} بلاغًا من ${s(o, "drivers")} سائقين · الذروة الساعة ${s(o, "peak_hour")}" else "Report hotspot: ${s(o, "reports")} reports from ${s(o, "drivers")} drivers · peak hour ${s(o, "peak_hour")}")
                else (if (ar) "منطقة متجنَّبة: اقترحها ${s(o, "drivers")} سائقين" else "Avoided area: suggested by ${s(o, "drivers")} drivers"),
                style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { chosen = o; name = "" }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (ar) "تحويل إلى منطقة جاهزة" else "Make it a ready place") }
        }
        chosen?.let { o ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text(if (ar) "الاسم العام للمكان" else "Public name") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(radius, { radius = it.take(4) }, singleLine = true, label = { Text(if (ar) "نصف القطر كم (0.2–5)" else "Radius km (0.2–5)") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(untilDays, { untilDays = app.sabbaq.admin.AdminInputs.digits(it).take(3) }, singleLine = true, label = { Text(if (ar) "ينتهي بعد أيام (اختياري)" else "Ends after days (optional)") }, modifier = Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("other", "government", "hospital", "airport", "embassy").forEach { c -> SabbaqChip(selected = category == c, onClick = { category = c }, label = { Text(c) }, modifier = Modifier.heightIn(min = 48.dp)) }
                }
                Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    val r = radius.toDoubleOrNull()
                    if (name.isBlank() || r == null || r !in 0.2..5.0) { notice = failure(if (ar) "اكتب الاسم ونصف قطر من 0.2 إلى 5 كم." else "Write the name and a radius of 0.2 to 5 km."); return@Button }
                    val until = untilDays.toIntOrNull()?.takeIf { it > 0 }?.let { java.time.Instant.now().plus(java.time.Duration.ofDays(it.toLong())).toString() }
                    scope.launch {
                        AdminRepository.promoteToReadyZone(country, city.trim(), d(o, "lat"), d(o, "lng"), r, name.trim(), category, until).fold({
                            notice = success(if (ar) "أُضيفت إلى المناطق الجاهزة؛ يشغّلها كل سائق بنفسه." else "Added to the ready places; each driver switches it on.")
                            chosen = null
                        }, { notice = session.failureOf(it, if (ar) "تعذر الإضافة." else "Could not add.") })
                    }
                }) { Text(if (ar) "أضف إلى المناطق الجاهزة" else "Add to the ready places") }
                // A ready-made post for the drivers' WhatsApp and Telegram groups: the city, the place, and where to switch it on.
                OutlinedButton(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                    val post = if (ar) "📍 منطقة جاهزة جديدة في ${city}: ${name.ifBlank { "…" }}\nشغّلها من سبّاق ← شروط القيادة ← المناطق الجاهزة."
                        else "📍 New ready place in ${city}: ${name.ifBlank { "…" }}\nSwitch it on in Sabbaq → Driving conditions → Ready places."
                    runCatching { context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, post), null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text(if (ar) "مشاركة التحديث في قروبات سبّاق" else "Share the update in Sabbaq groups") }
            }
        }
        AdminNoticeLine(notice)
    }
}
