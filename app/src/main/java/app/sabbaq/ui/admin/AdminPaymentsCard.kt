package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.network.SupabaseClient
import app.sabbaq.payments.Payments
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private fun currencyLabel(currency: String, ar: Boolean) = when (currency) {
    "SAR" -> if (ar) "ر.س" else "SAR"
    "JOD" -> if (ar) "د.أ" else "JOD"
    else -> currency
}

/**
 * «طلبات الدفع بالتحويل» (0029): the drivers' requests with the plan, amount, transfer reference
 * and receipt photo; approve or reject (with a note for the driver), newest first.
 */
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
    var receipt by remember { mutableStateOf<ImageBitmap?>(null) }
    var deleting by remember { mutableStateOf<Payments.AdminRequest?>(null) }

    LaunchedEffect(reload, status) {
        busy = true
        Payments.adminRequests(status).fold({ rows = it; message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل طلبات الدفع." else "Could not load the payment requests.").text
        })
        busy = false
    }

    receipt?.let { image ->
        AlertDialog(onDismissRequest = { receipt = null }, confirmButton = {
            TextButton(onClick = { receipt = null }) { Text(if (ar) "إغلاق" else "Close") }
        }, title = { Text(if (ar) "صورة الإيصال" else "Receipt photo") }, text = {
            Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp))
        })
    }

    deleting?.let { r ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(if (ar) "حذف صورة الإيصال؟" else "Delete the receipt photo?") },
            text = { Text(if (ar) "تُحذف الصورة نهائيًا من التخزين، ويبقى الطلب ورقم مرجعه كما هما." else "The photo is deleted from storage for good; the request and its reference stay.") },
            confirmButton = {
                TextButton(onClick = {
                    val path = r.receipt
                    deleting = null
                    if (path != null) scope.launch {
                        busy = true
                        SupabaseClient.adminDeleteFile("receipt", r.id.toString(), path).fold({
                            message = if (ar) "حُذفت صورة الإيصال." else "The receipt photo was deleted."
                            reload++
                        }, { message = session.failureOf(it, if (ar) "تعذر حذف الصورة. أعد المحاولة." else "Could not delete the photo. Try again.").text })
                        busy = false
                    }
                }) { Text(if (ar) "حذف" else "Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(if (ar) "إلغاء" else "Cancel") } })
    }

    SabbaqCard(title = if (ar) "طلبات الدفع بالتحويل" else "Bank transfer requests", icon = Icons.AutoMirrored.Outlined.ReceiptLong,
        modifier = Modifier.testTag("admin-payments")) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("pending" to (if (ar) "قيد المراجعة" else "Pending"), "approved" to (if (ar) "مقبولة" else "Approved"),
                "rejected" to (if (ar) "مرفوضة" else "Rejected"), null to (if (ar) "الكل" else "All")).forEach { (key, label) ->
                SabbaqChip(selected = status == key, onClick = { status = key }, label = { Text(label) })
            }
        }
        if (rows.isEmpty() && !busy) Text(if (ar) "لا توجد طلبات." else "No requests.", style = MaterialTheme.typography.bodySmall)
        rows.forEach { r ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${r.name ?: "—"} · ${r.phone ?: "—"} · ${r.country}", fontWeight = FontWeight.SemiBold)
                Text((if (ar) "${r.months} شهر · " else "${r.months} month(s) · ") + "${Payments.money(r.amountMinor)} ${currencyLabel(r.currency, ar)}" +
                    (if (r.discountPct > 0) (if (ar) " (خصم ${r.discountPct}٪)" else " (${r.discountPct}% off)") else ""),
                    style = MaterialTheme.typography.bodyMedium)
                Text((if (ar) "المرجع: " else "Reference: ") + r.reference + " · " + r.createdAt.take(16).replace('T', ' '),
                    style = MaterialTheme.typography.bodySmall)
                r.receipt?.let { path ->
                    TextButton(onClick = {
                        scope.launch {
                            SupabaseClient.downloadReceipt(path).fold({ bytes ->
                                receipt = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                if (receipt == null) message = if (ar) "الصورة غير صالحة." else "The photo is not valid."
                            }, { message = session.failureOf(it, if (ar) "تعذر تحميل صورة الإيصال." else "Could not load the receipt photo.").text })
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (ar) "عرض صورة الإيصال" else "Show the receipt photo") }
                    TextButton(onClick = { deleting = r }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (ar) "حذف صورة الإيصال" else "Delete the receipt photo", color = MaterialTheme.colorScheme.error)
                    }
                }
                r.note?.let { Text((if (ar) "ملاحظة: " else "Note: ") + it, style = MaterialTheme.typography.bodySmall) }
                if (r.status == "pending") {
                    AdminField(if (ar) "سبب الرفض للسائق (اختياري)" else "Reason for the driver if rejected (optional)",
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

/**
 * «التحويل البنكي» per country: on/off, the price of one month, three months and a year, a
 * discount per plan, a timed promo, the IBAN or CliQ alias, the beneficiary, the bank, a note and
 * the WhatsApp number the drivers of that country see.
 */
@Composable
internal fun AdminPaymentSettingsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<Payments.Settings?>(null) }
    var country by remember { mutableStateOf("SA") }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val f = remember { mutableStateMapOf<String, String>() }
    var enabled by remember { mutableStateOf(false) }

    fun show(s: Payments.Settings, c: String) {
        loaded = s
        val v = s.countries[c] ?: return
        enabled = v.enabled
        f["price_month"] = Payments.money(v.priceMonth); f["price_quarter"] = v.priceQuarter?.let(Payments::money).orEmpty()
        f["price_year"] = v.priceYear?.let(Payments::money).orEmpty()
        f["discount_month"] = v.discountMonth.toString(); f["discount_quarter"] = v.discountQuarter.toString(); f["discount_year"] = v.discountYear.toString()
        f["promo_pct"] = v.promoPct.toString(); f["promo_days"] = ""; f["promo_message"] = v.promoMessage.orEmpty()
        f["iban"] = v.iban.orEmpty(); f["cliq"] = v.cliq.orEmpty(); f["account_name"] = v.accountName.orEmpty()
        f["bank_name"] = v.bankName.orEmpty(); f["note"] = v.note.orEmpty(); f["whatsapp"] = v.whatsapp.orEmpty()
    }

    LaunchedEffect(reload) {
        busy = true
        Payments.settings().fold({ show(it, country); message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل إعدادات التحويل." else "Could not load the transfer settings.").text
        })
        busy = false
    }

    val v = loaded?.countries?.get(country)
    val cur = currencyLabel(v?.currency ?: "SAR", ar)
    val on = loaded != null && !busy
    SabbaqCard(title = if (ar) "التحويل البنكي" else "Bank transfer", icon = Icons.Outlined.AccountBalance,
        modifier = Modifier.testTag("admin-pay-settings")) {
        loaded?.let { Text(if (ar) "طلبات قيد المراجعة: ${it.pending}" else "Requests pending: ${it.pending}", style = MaterialTheme.typography.labelMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Payments.COUNTRIES.forEach { c ->
                SabbaqChip(selected = country == c, onClick = { country = c; loaded?.let { show(it, c) } },
                    label = { Text(if (c == "SA") (if (ar) "السعودية" else "Saudi Arabia") else (if (ar) "الأردن" else "Jordan")) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (ar) "إظهار الدفع بالتحويل لسائقي هذه الدولة" else "Show bank transfer to this country's drivers", modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = on)
        }
        @Composable fun field(key: String, label: String, max: Int, digits: Boolean = false) =
            AdminField(label, f[key].orEmpty(), { f[key] = (if (digits) it.filter(Char::isDigit) else it).take(max) }, enabled = on)
        field("price_month", if (ar) "سعر الشهر ($cur)" else "Month price ($cur)", 10)
        field("price_quarter", if (ar) "سعر 3 أشهر ($cur، فارغ = 3 × الشهر)" else "3-month price ($cur, empty = 3 × month)", 10)
        field("price_year", if (ar) "سعر السنة ($cur، فارغ = 12 × الشهر)" else "Year price ($cur, empty = 12 × month)", 10)
        field("discount_month", if (ar) "خصم الشهر ٪" else "Month discount %", 2, true)
        field("discount_quarter", if (ar) "خصم 3 أشهر ٪" else "3-month discount %", 2, true)
        field("discount_year", if (ar) "خصم السنة ٪" else "Year discount %", 2, true)
        field("promo_pct", if (ar) "خصم العرض المؤقت ٪ (0 = لا عرض)" else "Promo discount % (0 = none)", 2, true)
        field("promo_days", if (ar) "مدة العرض بالأيام من الآن (فارغ = بلا تغيير، 0 = إنهاء)" else "Promo length in days from now (empty = unchanged, 0 = end it)", 3, true)
        field("promo_message", if (ar) "نص العرض للسائقين" else "Promo text for drivers", 120)
        v?.promoEndsAt?.let { Text((if (ar) "ينتهي العرض: " else "Promo ends: ") + it.take(16).replace('T', ' '), style = MaterialTheme.typography.bodySmall) }
        field("iban", if (country == "SA") (if (ar) "الآيبان (SA + 22)" else "IBAN (SA + 22)") else (if (ar) "الآيبان (JO + 28)" else "IBAN (JO + 28)"), 40)
        if (country == "JO") field("cliq", if (ar) "اسم CliQ المستعار" else "CliQ alias", 40)
        field("account_name", if (ar) "اسم المستفيد" else "Beneficiary name", 80)
        field("bank_name", if (ar) "اسم البنك" else "Bank name", 60)
        field("note", if (ar) "ملاحظة تحت بيانات البنك" else "Note under the bank details", 300)
        field("whatsapp", if (ar) "واتساب خاص بهذه الدولة (اختياري؛ فارغ = رقم واتساب الإدارة في «سياسة العرض»)" else "WhatsApp for this country only (optional; empty = the administration number in the offer policy)", 16, true)
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        SabbaqButton(if (ar) "حفظ إعدادات هذه الدولة" else "Save this country's settings", enabled = on, busy = busy,
            modifier = Modifier.testTag("admin-pay-save"), onClick = {
                val problem = validate(country, f, enabled, ar)
                if (problem != null) { message = problem; return@SabbaqButton }
                val change = buildJsonObject {
                    put("enabled", enabled)
                    put("price_month", Payments.parseMoney(f["price_month"].orEmpty()))
                    f["price_quarter"].orEmpty().let { if (it.isBlank()) put("price_quarter", JsonNull) else put("price_quarter", Payments.parseMoney(it)) }
                    f["price_year"].orEmpty().let { if (it.isBlank()) put("price_year", JsonNull) else put("price_year", Payments.parseMoney(it)) }
                    for (k in listOf("discount_month", "discount_quarter", "discount_year", "promo_pct")) put(k, f[k].orEmpty().toIntOrNull() ?: 0)
                    put("promo_message", f["promo_message"].orEmpty())
                    f["promo_days"].orEmpty().toIntOrNull()?.let { days ->
                        put("promo_ends_at", java.time.Instant.now().plus(java.time.Duration.ofDays(days.toLong())).toString())
                    }
                    put("iban", f["iban"].orEmpty().filterNot(Char::isWhitespace).uppercase())
                    if (country == "JO") put("cliq", f["cliq"].orEmpty())
                    put("account_name", f["account_name"].orEmpty()); put("bank_name", f["bank_name"].orEmpty())
                    put("note", f["note"].orEmpty()); put("whatsapp", f["whatsapp"].orEmpty())
                }
                scope.launch {
                    busy = true
                    Payments.saveSettings(country, change).fold({ show(it, country); message = null }, {
                        message = session.failureOf(it, if (ar) "لم يُحفظ؛ راجع الحقول ثم أعد المحاولة." else "Not saved; check the fields and try again.").text
                    })
                    busy = false
                }
            })
        SabbaqButton(if (ar) "إعادة التحميل" else "Reload", onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}

/** The same rules as the payment_settings table, so a mistake is named before the server refuses it. */
internal fun validate(country: String, f: Map<String, String>, enabled: Boolean, ar: Boolean): String? {
    val month = Payments.parseMoney(f["price_month"].orEmpty())
    if (month == null || month < 1) return if (ar) "سعر الشهر مطلوب، مثل 20 أو 18.75." else "The month price is required, e.g. 20 or 18.75."
    for (k in listOf("price_quarter", "price_year")) {
        val text = f[k].orEmpty()
        if (text.isNotBlank() && (Payments.parseMoney(text) ?: 0) < 1) return if (ar) "سعر غير صالح في خطة 3 أشهر أو السنة." else "A 3-month or year price is not valid."
    }
    if (listOf("discount_month", "discount_quarter", "discount_year", "promo_pct").any { (f[it].orEmpty().toIntOrNull() ?: 0) !in 0..90 }) {
        return if (ar) "كل خصم بين 0 و90." else "Each discount is 0–90."
    }
    val iban = f["iban"].orEmpty()
    if (iban.isNotBlank() && Payments.cleanIban(country, iban) == null) {
        return if (country == "SA") (if (ar) "الآيبان السعودي يبدأ بـ SA ويتبعه 22 حرفًا ورقمًا." else "A Saudi IBAN is SA followed by 22 characters.")
        else (if (ar) "الآيبان الأردني يبدأ بـ JO ويتبعه 28 حرفًا ورقمًا." else "A Jordanian IBAN is JO followed by 28 characters.")
    }
    val cliq = f["cliq"].orEmpty()
    if (country == "JO" && cliq.isNotBlank() && Payments.cleanCliq(cliq) == null) return if (ar) "اسم CliQ: 3–40 حرفًا لاتينيًا أو رقمًا." else "CliQ alias: 3–40 Latin letters or digits."
    val wa = f["whatsapp"].orEmpty()
    if (wa.isNotBlank() && !Regex("^[1-9][0-9]{7,14}$").matches(wa)) return if (ar) "رقم واتساب دولي بلا + مثل 9665XXXXXXXX." else "WhatsApp in international form without +, e.g. 9665XXXXXXXX."
    if (enabled && (f["account_name"].orEmpty().isBlank() || (iban.isBlank() && cliq.isBlank()))) {
        return if (ar) "لا يُظهر التحويل بلا اسم مستفيد وآيبان أو CliQ." else "Transfers need a beneficiary and an IBAN or CliQ alias."
    }
    return null
}
