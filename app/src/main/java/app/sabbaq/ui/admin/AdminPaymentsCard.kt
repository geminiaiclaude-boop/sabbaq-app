package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.payments.Payments
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** «طلبات الدفع»: the drivers' bank-transfer requests (0029), approved or rejected here, newest first. */
@Composable
internal fun AdminPaymentRequestsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>("pending") }
    var rows by remember { mutableStateOf<List<Payments.AdminRequest>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val notes = remember { mutableStateMapOf<Long, String>() }

    LaunchedEffect(reload, status) {
        busy = true
        Payments.adminRequests(status).fold({ rows = it; message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل طلبات الدفع." else "Could not load the payment requests.").text
        })
        busy = false
    }

    SabbaqCard(title = if (ar) "طلبات الدفع بالتحويل" else "Bank transfer requests", icon = Icons.AutoMirrored.Outlined.ReceiptLong,
        modifier = Modifier.testTag("admin-payments")) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("pending" to (if (ar) "قيد المراجعة" else "Pending"), "approved" to (if (ar) "مقبولة" else "Approved"),
                "rejected" to (if (ar) "مرفوضة" else "Rejected"), null to (if (ar) "الكل" else "All")).forEach { (key, label) ->
                FilterChip(selected = status == key, onClick = { status = key }, label = { Text(label) })
            }
        }
        if (rows.isEmpty() && !busy) Text(if (ar) "لا توجد طلبات." else "No requests.", style = MaterialTheme.typography.bodySmall)
        rows.forEach { r ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${r.name ?: "—"} · ${r.phone ?: "—"}", fontWeight = FontWeight.SemiBold)
                Text((if (ar) "${r.months} شهر · ${Payments.money(r.amountMinor)} ر.س" else "${r.months} month(s) · ${Payments.money(r.amountMinor)} SAR") +
                    (if (r.discountPct > 0) (if (ar) " (خصم ${r.discountPct}٪)" else " (${r.discountPct}% off)") else ""),
                    style = MaterialTheme.typography.bodyMedium)
                Text((if (ar) "المرجع: " else "Reference: ") + r.reference + " · " + r.createdAt.take(16).replace('T', ' '),
                    style = MaterialTheme.typography.bodySmall)
                r.note?.let { Text((if (ar) "ملاحظة: " else "Note: ") + it, style = MaterialTheme.typography.bodySmall) }
                if (r.status == "pending") {
                    AdminField(if (ar) "ملاحظة للسائق عند الرفض (اختيارية)" else "Note to the driver on rejection (optional)",
                        notes[r.id].orEmpty(), { notes[r.id] = it.take(200) }, enabled = !busy)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        fun review(approve: Boolean) = scope.launch {
                            busy = true
                            Payments.review(r.id, approve, if (approve) null else notes[r.id]).fold({ error ->
                                message = error?.let { if (ar) "لم يُنفّذ: $it" else "Not done: $it" }
                                reload++
                            }, { message = session.failureOf(it, if (ar) "لم نتأكد من المراجعة؛ أعد التحميل." else "Could not confirm the review; reload.").text })
                            busy = false
                        }
                        SabbaqButton(if (ar) "موافقة وتفعيل" else "Approve", enabled = !busy, onClick = { review(true) },
                            modifier = Modifier.weight(1f).testTag("admin-pay-approve"))
                        SabbaqButton(if (ar) "رفض" else "Reject", enabled = !busy, style = SabbaqButtonStyle.Secondary,
                            onClick = { review(false) }, modifier = Modifier.weight(1f))
                    }
                } else {
                    Text(if (r.status == "approved") (if (ar) "✓ مقبول" else "✓ Approved") else (if (ar) "✗ مرفوض" else "✗ Rejected"),
                        color = if (r.status == "approved") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        SabbaqButton(if (ar) "إعادة التحميل" else "Reload", onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}

/** «التحويل البنكي»: on/off, the IBAN and beneficiary the drivers see, plan discounts and a timed promo. */
@Composable
internal fun AdminPaymentSettingsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<Payments.Settings?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var iban by remember { mutableStateOf("") }
    var account by remember { mutableStateOf("") }
    var bank by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var dMonth by remember { mutableStateOf("0") }
    var dQuarter by remember { mutableStateOf("0") }
    var dYear by remember { mutableStateOf("0") }
    var promo by remember { mutableStateOf("0") }
    var promoDays by remember { mutableStateOf("") }
    var promoText by remember { mutableStateOf("") }

    fun show(s: Payments.Settings) {
        loaded = s; enabled = s.transferEnabled; iban = s.iban.orEmpty(); account = s.accountName.orEmpty(); bank = s.bankName.orEmpty()
        note = s.note.orEmpty(); dMonth = s.discountMonth.toString(); dQuarter = s.discountQuarter.toString(); dYear = s.discountYear.toString()
        promo = s.promoPct.toString(); promoText = s.promoMessage.orEmpty(); promoDays = ""
    }

    LaunchedEffect(reload) {
        busy = true
        Payments.settings().fold({ show(it); message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل إعدادات التحويل." else "Could not load the transfer settings.").text
        })
        busy = false
    }

    SabbaqCard(title = if (ar) "التحويل البنكي" else "Bank transfer", icon = Icons.Outlined.AccountBalance,
        modifier = Modifier.testTag("admin-pay-settings")) {
        loaded?.let { Text(if (ar) "طلبات قيد المراجعة: ${it.pending}" else "Requests pending: ${it.pending}", style = MaterialTheme.typography.labelMedium) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (ar) "إظهار الدفع بالتحويل للسائقين" else "Show bank transfer to drivers", modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = loaded != null && !busy)
        }
        val on = loaded != null && !busy
        AdminField(if (ar) "الآيبان (SA + 22 رقمًا)" else "IBAN (SA + 22)", iban, { iban = it.take(34) }, enabled = on)
        AdminField(if (ar) "اسم المستفيد" else "Beneficiary name", account, { account = it.take(80) }, enabled = on)
        AdminField(if (ar) "اسم البنك" else "Bank name", bank, { bank = it.take(60) }, enabled = on)
        AdminField(if (ar) "ملاحظة تحت بيانات البنك" else "Note under the bank details", note, { note = it.take(300) }, enabled = on)
        AdminField(if (ar) "خصم الشهر ٪" else "Month discount %", dMonth, { dMonth = it.filter(Char::isDigit).take(2) }, enabled = on)
        AdminField(if (ar) "خصم 3 أشهر ٪" else "3-month discount %", dQuarter, { dQuarter = it.filter(Char::isDigit).take(2) }, enabled = on)
        AdminField(if (ar) "خصم السنة ٪" else "Year discount %", dYear, { dYear = it.filter(Char::isDigit).take(2) }, enabled = on)
        AdminField(if (ar) "خصم العرض المؤقت ٪ (0 = لا عرض)" else "Promo discount % (0 = none)", promo, { promo = it.filter(Char::isDigit).take(2) }, enabled = on)
        AdminField(if (ar) "مدة العرض بالأيام من الآن (فارغ = بلا تغيير)" else "Promo length in days from now (empty = unchanged)", promoDays, { promoDays = it.filter(Char::isDigit).take(3) }, enabled = on)
        AdminField(if (ar) "نص العرض للسائقين" else "Promo text for drivers", promoText, { promoText = it.take(120) }, enabled = on)
        loaded?.promoEndsAt?.let { Text((if (ar) "ينتهي العرض: " else "Promo ends: ") + it.take(16).replace('T', ' '), style = MaterialTheme.typography.bodySmall) }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        SabbaqButton(if (ar) "حفظ إعدادات التحويل" else "Save transfer settings", enabled = on, busy = busy,
            modifier = Modifier.testTag("admin-pay-save"), onClick = {
                val cleanIban = if (iban.isBlank()) "" else Payments.cleanIban(iban)
                val pcts = listOf(dMonth, dQuarter, dYear, promo).map { it.toIntOrNull() }
                when {
                    cleanIban == null -> { message = if (ar) "الآيبان السعودي يبدأ بـ SA ويتبعه 22 رقمًا وحرفًا." else "A Saudi IBAN is SA followed by 22 characters."; return@SabbaqButton }
                    pcts.any { it == null || it !in 0..90 } -> { message = if (ar) "كل خصم بين 0 و90." else "Each discount is 0–90."; return@SabbaqButton }
                    enabled && (cleanIban.isEmpty() || account.isBlank()) -> { message = if (ar) "لا يُظهر التحويل بلا آيبان واسم مستفيد." else "Transfers need an IBAN and a beneficiary."; return@SabbaqButton }
                }
                val change = buildJsonObject {
                    put("transfer_enabled", enabled); put("iban", cleanIban); put("account_name", account); put("bank_name", bank); put("note", note)
                    put("discount_month", pcts[0]); put("discount_quarter", pcts[1]); put("discount_year", pcts[2]); put("promo_pct", pcts[3])
                    put("promo_message", promoText)
                    promoDays.toIntOrNull()?.let { days ->
                        put("promo_ends_at", java.time.Instant.now().plus(java.time.Duration.ofDays(days.toLong())).toString())
                    }
                }
                scope.launch {
                    busy = true
                    Payments.saveSettings(change).fold({ show(it); message = null }, {
                        message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.").text
                    })
                    busy = false
                }
            })
        SabbaqButton(if (ar) "إعادة التحميل" else "Reload", onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}
