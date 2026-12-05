package app.sabbaq.ui.admin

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
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** «وضع الصيانة» (0152, audit 31-17): the notice every phone shows at once while it is on; accepting never stops. */
@Composable
internal fun AdminMaintenanceCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(false) }
    var msgAr by remember { mutableStateOf("") }
    var msgEn by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    LaunchedEffect(Unit) {
        AdminRepository.maintenanceBody().onSuccess { body ->
            val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
            on = (o?.get("on") as? JsonPrimitive)?.content == "true"
            msgAr = (o?.get("message_ar") as? JsonPrimitive)?.content.orEmpty()
            msgEn = (o?.get("message_en") as? JsonPrimitive)?.content.orEmpty()
        }
    }
    SabbaqCard(title = if (ar) "وضع الصيانة" else "Maintenance notice",
        subtitle = if (ar) "رسالة تظهر فورًا أعلى «حالة العمل» في كل الجوالات؛ القبول لا يتوقف." else "A message shown at once at the top of «Work status» on every phone; accepting does not stop.") {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (ar) "مفعّل" else "On", modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { on = it })
        }
        OutlinedTextField(msgAr, { msgAr = it.take(300) }, label = { Text(if (ar) "الرسالة بالعربية" else "Message in Arabic") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(msgEn, { msgEn = it.take(300) }, label = { Text(if (ar) "الرسالة بالإنجليزية" else "Message in English") }, modifier = Modifier.fillMaxWidth())
        Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
            if (on && (msgAr.isBlank() || msgEn.isBlank())) { notice = failure(if (ar) "اكتب الرسالة باللغتين." else "Write the message in both languages."); return@Button }
            scope.launch {
                AdminRepository.setMaintenance(on, msgAr, msgEn).fold({ notice = success(if (ar) "حُفظ؛ وصل لكل الجوالات." else "Saved; sent to every phone.") },
                    { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
            }
        }) { Text(if (ar) "حفظ" else "Save") }
        AdminNoticeLine(notice)
    }
}
