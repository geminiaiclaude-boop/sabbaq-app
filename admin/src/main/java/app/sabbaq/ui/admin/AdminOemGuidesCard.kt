package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
 * «خطوات إعداد الجوالات» (0151, audit 31-16): the words a maker family's step shows on the drivers' phones, in both
 * languages; switched off, the phones show their own words again. The screens the step opens stay in the app.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminOemGuidesCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val families = listOf("xiaomi", "oppo", "realme", "oneplus", "vivo", "huawei", "honor", "transsion", "samsung", "other")
    val steps = listOf("battery", "autostart", "cleanup")
    var family by remember { mutableStateOf("transsion") }
    var step by remember { mutableStateOf("battery") }
    var rows by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var titleAr by remember { mutableStateOf("") }; var titleEn by remember { mutableStateOf("") }
    var howAr by remember { mutableStateOf("") }; var howEn by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        AdminRepository.oemGuidesBody().fold({ body ->
            rows = runCatching { (Json.parseToJsonElement(body) as JsonArray).mapNotNull { it as? JsonObject } }.getOrDefault(emptyList())
        }, { notice = session.failureOf(it, if (ar) "تعذر تحميل الخطوات." else "Could not load the steps.") })
    }
    LaunchedEffect(family, step, rows) {
        val r = rows.firstOrNull { (it["family"] as? JsonPrimitive)?.content == family && (it["step"] as? JsonPrimitive)?.content == step }
        fun s(k: String) = (r?.get(k) as? JsonPrimitive)?.content.orEmpty()
        titleAr = s("title_ar"); titleEn = s("title_en"); howAr = s("how_ar"); howEn = s("how_en")
        enabled = r == null || (r["enabled"] as? JsonPrimitive)?.content == "true"
    }

    SabbaqCard(title = if (ar) "خطوات إعداد الجوالات" else "Phone setup steps",
        subtitle = if (ar) "نص خطوة كل شركة كما يراه السائق. بلا نص هنا يرى السائق نص التطبيق نفسه." else "Each maker's step as drivers read it. Without words here, drivers see the app's own.") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            families.forEach { f -> SabbaqChip(selected = family == f, onClick = { family = f }, label = { Text(f) }, modifier = Modifier.heightIn(min = 48.dp)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.forEach { s -> SabbaqChip(selected = step == s, onClick = { step = s }, label = { Text(when (s) {
                "battery" -> if (ar) "البطارية" else "Battery"
                "autostart" -> if (ar) "التشغيل التلقائي" else "Auto-start"
                else -> if (ar) "التنظيف" else "Cleanup"
            }) }, modifier = Modifier.heightIn(min = 48.dp)) }
        }
        OutlinedTextField(titleAr, { titleAr = it.take(80) }, label = { Text(if (ar) "العنوان بالعربية" else "Title in Arabic") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(titleEn, { titleEn = it.take(80) }, label = { Text(if (ar) "العنوان بالإنجليزية" else "Title in English") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(howAr, { howAr = it.take(400) }, label = { Text(if (ar) "الشرح بالعربية" else "How-to in Arabic") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(howEn, { howEn = it.take(400) }, label = { Text(if (ar) "الشرح بالإنجليزية" else "How-to in English") }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (ar) "يظهر للسائقين" else "Shown to drivers", modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }
        Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
            if (listOf(titleAr, titleEn, howAr, howEn).any { it.isBlank() }) { notice = failure(if (ar) "اكتب العنوان والشرح باللغتين." else "Write the title and how-to in both languages."); return@Button }
            scope.launch {
                AdminRepository.setOemGuide(family, step, titleAr, titleEn, howAr, howEn, enabled).fold(
                    { notice = success(if (ar) "حُفظت الخطوة؛ تصل الجوالات مع تحديثها التالي." else "Step saved; phones get it with their next refresh."); reload++ },
                    { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
            }
        }) { Text(if (ar) "حفظ" else "Save") }
        AdminNoticeLine(notice)
    }
}
