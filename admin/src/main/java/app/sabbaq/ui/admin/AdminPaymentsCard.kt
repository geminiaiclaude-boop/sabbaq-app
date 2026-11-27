package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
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
import app.sabbaq.admin.AdminPayments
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
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AdminPaymentRequestsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>("pending") }
    var rows by remember { mutableStateOf<List<AdminPayments.AdminRequest>>(emptyList()) }
    // Searched and paged on the server (0138, audit 15 §8.3): a number from months ago is found, past the 200 newest.
    var search by remember { mutableStateOf("") }
    var total by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }
    var refunding by remember { mutableStateOf<AdminPayments.AdminRequest?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    val notes = remember { mutableStateMapOf<Long, String>() }
    var receipt by remember { mutableStateOf<ImageBitmap?>(null) }
    var loadingReceipt by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AdminPayments.AdminRequest?>(null) }
    // The request and the decision waiting for the administrator's yes: a tap moves money and months.
    var reviewing by remember { mutableStateOf<Pair<AdminPayments.AdminRequest, Boolean>?>(null) }

    LaunchedEffect(reload, status, search) {
        if (search.isNotEmpty()) kotlinx.coroutines.delay(400)
        busy = true
        AdminPayments.requestsPage(status, search, 0).fold({ rows = it.items; total = it.total; hasMore = it.hasMore }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل طلبات الدفع." else "Could not load the payment requests.")
        })
        busy = false
    }

    fun more() = scope.launch {
        busy = true
        AdminPayments.requestsPage(status, search, rows.size).fold({ p ->
            rows = (rows + p.items).distinctBy { it.id }; total = p.total; hasMore = p.hasMore
        }, { message = session.failureOf(it, if (ar) "تعذر تحميل المزيد." else "Could not load more.") })
        busy = false
    }

    refunding?.let { r ->
        val reason = notes[r.id].orEmpty()
        AdminConfirm(
            title = stringResource(R.string.ad_pay_refund),
            text = stringResource(R.string.ad_pay_refund_q, r.name ?: "—", app.sabbaq.ui.ArabicCount.months(r.months), reason),
            confirm = stringResource(R.string.ad_pay_refund),
            onConfirm = {
                refunding = null
                scope.launch {
                    busy = true
                    AdminPayments.refund(r.id, reason).fold({ error ->
                        message = if (error != null) failure(AdminPayments.reviewErrorText(error, ar))
                            else success(if (ar) "استُرد التحويل وخُصمت مدته وأُبلغ السائق." else "Reversed; its time was taken back and the driver told.")
                        reload++
                    }, { message = session.failureOf(it, if (ar) "تعذر الاسترداد." else "Could not reverse it.") })
                    busy = false
                }
            }, onDismiss = { refunding = null })
    }

    fun review(r: AdminPayments.AdminRequest, approve: Boolean) = scope.launch {
        busy = true
        AdminPayments.review(r.id, approve, if (approve) null else notes[r.id]).fold({ error ->
            message = if (error != null) failure(AdminPayments.reviewErrorText(error, ar))
                else success(if (approve) (if (ar) "وافقت على الطلب وفُعّل اشتراك ${r.name ?: "السائق"}." else "Approved; ${r.name ?: "the driver"}'s subscription is active.")
                    else (if (ar) "رُفض الطلب وأُبلغ السائق." else "Rejected; the driver is told."))
            reload++
        }, { message = session.failureOf(it, if (ar) "لم نتأكد من المراجعة؛ أعد التحميل." else "Could not confirm the review; reload.") })
        busy = false
    }

    reviewing?.let { (r, approve) ->
        val amount = "${Payments.money(r.amountMinor)} ${currencyLabel(r.currency, ar)}"
        AdminConfirm(
            title = stringResource(if (approve) R.string.ad_pay_confirm_approve_t else R.string.ad_pay_confirm_reject_t),
            text = stringResource(if (approve) R.string.ad_pay_confirm_approve else R.string.ad_pay_confirm_reject,
                r.name ?: "—", app.sabbaq.ui.ArabicCount.months(r.months), amount),
            confirm = stringResource(if (approve) R.string.ad_approve_2 else R.string.ad_reject),
            onConfirm = { review(r, approve) }, onDismiss = { reviewing = null },
         destructive = true)
    }

    receipt?.let { image ->
        AlertDialog(onDismissRequest = { receipt = null }, confirmButton = {
            TextButton(onClick = { receipt = null }) { Text(stringResource(app.sabbaq.R.string.sv_close)) }
        }, title = { Text(stringResource(R.string.ad_receipt_photo)) }, text = {
            Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp))
        })
    }

    deleting?.let { r ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.ad_delete_the_receipt_photo)) },
            text = { Text(stringResource(R.string.ad_the_photo_is_deleted_from)) },
            confirmButton = {
                TextButton(onClick = {
                    val path = r.receipt
                    deleting = null
                    if (path != null) scope.launch {
                        busy = true
                        app.sabbaq.admin.AdminFiles.deleteFile("receipt", r.id.toString(), path).fold({
                            message = success(if (ar) "حُذفت صورة الإيصال." else "The receipt photo was deleted.")
                            reload++
                        }, { message = session.failureOf(it, if (ar) "تعذر حذف الصورة. أعد المحاولة." else "Could not delete the photo. Try again.") })
                        busy = false
                    }
                }) { Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } })
    }

    SabbaqCard(title = stringResource(R.string.ad_bank_transfer_requests),
        modifier = Modifier.testTag("admin-payments")) {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("pending" to (stringResource(R.string.ad_pending)), "approved" to (stringResource(R.string.ad_approved_2)),
                "rejected" to (stringResource(R.string.ad_rejected_3)), "refunded" to stringResource(R.string.ad_pay_refunded),
                "cancelled" to stringResource(R.string.ad_pay_cancelled), null to (stringResource(app.sabbaq.R.string.afe_target_all))).forEach { (key, label) ->
                SabbaqChip(selected = status == key, onClick = { status = key }, label = { Text(label) })
            }
        }
        AdminField(stringResource(R.string.ad_pay_search), search, { search = it.take(40) })
        if (rows.isEmpty() && !busy) Text(stringResource(R.string.ad_no_requests), style = MaterialTheme.typography.bodySmall)
        if (total > 0) Text(stringResource(R.string.ad_pay_shown, rows.size, total), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEach { r ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${r.name ?: "—"} · ${r.phone ?: "—"} · ${r.country}", fontWeight = FontWeight.SemiBold)
                Text((stringResource(R.string.ad_month_s, r.months)) + "${Payments.money(r.amountMinor)} ${currencyLabel(r.currency, ar)}" +
                    (if (r.discountPct > 0) (stringResource(R.string.ad_off, r.discountPct)) else ""),
                    style = MaterialTheme.typography.bodyMedium)
                Text((stringResource(R.string.ad_reference)) + r.reference + " · " + formatServerTime(r.createdAt),
                    style = MaterialTheme.typography.bodySmall)
                r.receipt?.let { path ->
                    TextButton(onClick = {
                        // One load at a time, decoded off the main thread and scaled to the screen (audit A6-10: a large
                        // camera photo decoded whole on the main thread froze or crashed the panel).
                        if (loadingReceipt) return@TextButton
                        loadingReceipt = true
                        scope.launch {
                            try {
                                SupabaseClient.downloadReceipt(path).fold({ bytes ->
                                    receipt = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { scaledBitmap(bytes, 1600) }?.asImageBitmap()
                                    if (receipt == null) message = failure(if (ar) "الصورة غير صالحة." else "The photo is not valid.")
                                }, { message = session.failureOf(it, if (ar) "تعذر تحميل صورة الإيصال." else "Could not load the receipt photo.") })
                            } finally { loadingReceipt = false }
                        }
                    }, enabled = !loadingReceipt, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ad_show_the_receipt_photo)) }
                    TextButton(onClick = { deleting = r }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.ad_delete_the_receipt_photo_2), color = MaterialTheme.colorScheme.error)
                    }
                }
                r.note?.let { Text((stringResource(R.string.ad_note_2)) + it, style = MaterialTheme.typography.bodySmall) }
                if (r.status == "pending") {
                    AdminField(stringResource(R.string.ad_reason_for_the_driver_if),
                        notes[r.id].orEmpty(), { notes[r.id] = it.take(200) }, enabled = !busy)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SabbaqButton(stringResource(R.string.ad_approve_2), enabled = !busy, onClick = { reviewing = r to true },
                            modifier = Modifier.weight(1f).testTag("admin-pay-approve"))
                        SabbaqButton(stringResource(R.string.ad_reject), enabled = !busy, style = SabbaqButtonStyle.Secondary,
                            onClick = { reviewing = r to false }, modifier = Modifier.weight(1f))
                    }
                } else {
                    Text(when (r.status) {
                        "approved" -> stringResource(R.string.ad_approved_3)
                        "refunded" -> stringResource(R.string.ad_pay_refunded)
                        "cancelled" -> stringResource(R.string.ad_pay_cancelled)
                        else -> stringResource(R.string.ad_rejected_4)
                    }, color = if (r.status == "approved") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    // A transfer found refunded or approved by mistake is reversed with a reason (0138, audit 15 §8.1).
                    if (r.status == "approved") {
                        AdminField(stringResource(R.string.ad_pay_refund_reason), notes[r.id].orEmpty(), { notes[r.id] = it.take(200) }, enabled = !busy)
                        SabbaqButton(stringResource(R.string.ad_pay_refund), enabled = !busy && !notes[r.id].isNullOrBlank(),
                            style = SabbaqButtonStyle.Secondary, onClick = { refunding = r })
                    }
                }
            }
        }
        if (hasMore) SabbaqButton(stringResource(R.string.ad_pay_more), onClick = { more() }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
    AdminFraudSignalsCard(session)
}

/** The signals of abuse for the payments administrators (0138, audit 15 §8.5). */
@Composable
private fun AdminFraudSignalsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var data by remember { mutableStateOf<Result<AdminPayments.FraudSignals>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) { data = AdminPayments.fraudSignals() }
    SabbaqCard(title = stringResource(R.string.ad_fraud_title), modifier = Modifier.testTag("admin-fraud")) {
        val r = data ?: run { Text(stringResource(app.sabbaq.R.string.ref_loading)); return@SabbaqCard }
        r.fold(onSuccess = { s ->
            @Composable fun section(title: String, lines: List<AdminPayments.FraudLine>) {
                if (lines.isEmpty()) return
                Text(title, style = MaterialTheme.typography.titleSmall)
                lines.forEach { l -> AdminFact(l.name ?: "—", l.count.toString() + (l.note?.let { " · $it" } ?: "")) }
            }
            if (s.referenceRetries.isEmpty() && s.referralsRefused.isEmpty() && s.manyFingerprints.isEmpty() && s.sharedDevices.isEmpty())
                Text(stringResource(R.string.ad_fraud_none), style = MaterialTheme.typography.bodySmall)
            section(stringResource(R.string.ad_fraud_references), s.referenceRetries)
            section(stringResource(R.string.ad_fraud_referrals), s.referralsRefused)
            section(stringResource(R.string.ad_fraud_fingerprints), s.manyFingerprints)
            section(stringResource(R.string.ad_fraud_devices), s.sharedDevices)
            if (s.refunded > 0) Text(stringResource(R.string.ad_fraud_refunded, s.refunded), style = MaterialTheme.typography.bodySmall)
        }, onFailure = {
            Text(session.failureOf(it, if (ar) "تعذر تحميل المؤشرات." else "Could not load the signals.").text, color = MaterialTheme.colorScheme.error)
            SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
        })
    }
}

/**
 * «التحويل البنكي» per country: on/off, the price of one month, three months and a year, a
 * discount per plan, a timed promo, the IBAN or CliQ alias, the beneficiary, the bank, a note and
 * the WhatsApp number the drivers of that country see.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AdminPaymentSettingsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<AdminPayments.Settings?>(null) }
    var country by remember { mutableStateOf("SA") }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    val f = remember { mutableStateMapOf<String, String>() }
    var enabled by remember { mutableStateOf(false) }
    // What was typed for a country and not saved yet: switching to the other country and back keeps it.
    val drafts = remember { mutableStateMapOf<String, Pair<Boolean, Map<String, String>>>() }

    fun show(s: AdminPayments.Settings, c: String) {
        loaded = s
        drafts[c]?.let { (on, fields) -> enabled = on; f.clear(); f.putAll(fields); return }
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
        AdminPayments.settings().fold({ show(it, country) }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل إعدادات التحويل." else "Could not load the transfer settings.")
        })
        busy = false
    }

    val v = loaded?.countries?.get(country)
    val cur = currencyLabel(v?.currency ?: "SAR", ar)
    val on = loaded != null && !busy
    SabbaqCard(title = stringResource(R.string.ad_bank_transfer),
        modifier = Modifier.testTag("admin-pay-settings")) {
        loaded?.let { Text(stringResource(R.string.ad_requests_pending, it.pending), style = MaterialTheme.typography.labelMedium) }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Payments.COUNTRIES.forEach { c ->
                SabbaqChip(selected = country == c, onClick = {
                    if (c != country) {
                        loaded?.let { if (PaymentDrafts.changed(it, country, enabled, f)) drafts[country] = enabled to f.toMap() }
                        country = c
                        loaded?.let { show(it, c) }
                    }
                },
                    label = { Text(if (c == "SA") (stringResource(R.string.ad_saudi_arabia)) else (stringResource(R.string.ad_jordan))) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ad_show_bank_transfer_to_this), modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = on)
        }
        @Composable fun field(key: String, label: String, max: Int, digits: Boolean = false) =
            AdminField(label, f[key].orEmpty(), { f[key] = (if (digits) app.sabbaq.admin.AdminInputs.digits(it) else it).take(max) }, enabled = on)
        field("price_month", stringResource(R.string.ad_month_price, cur), 10)
        field("price_quarter", stringResource(R.string.ad_3_month_price_empty_3, cur), 10)
        field("price_year", stringResource(R.string.ad_year_price_empty_12_month, cur), 10)
        field("discount_month", stringResource(R.string.ad_month_discount), 2, true)
        field("discount_quarter", stringResource(R.string.ad_3_month_discount), 2, true)
        field("discount_year", stringResource(R.string.ad_year_discount), 2, true)
        field("promo_pct", stringResource(R.string.ad_promo_discount_0_none), 2, true)
        field("promo_days", stringResource(R.string.ad_promo_length_in_days_from), 3, true)
        field("promo_message", stringResource(R.string.ad_promo_text_for_drivers), 120)
        v?.promoEndsAt?.let { Text((stringResource(R.string.ad_promo_ends)) + formatServerTime(it), style = MaterialTheme.typography.bodySmall) }
        field("iban", if (country == "SA") (stringResource(R.string.ad_iban_sa_22)) else (stringResource(R.string.ad_iban_jo_28)), 40)
        if (country == "JO") field("cliq", stringResource(app.sabbaq.R.string.pay_cliq_label), 40)
        field("account_name", stringResource(R.string.ad_beneficiary_name), 80)
        field("bank_name", stringResource(R.string.ad_bank_name), 60)
        field("note", stringResource(R.string.ad_note_under_the_bank_details), 300)
        field("whatsapp", stringResource(R.string.ad_whatsapp_for_this_country_only), 16, true)
        if (drafts.keys.any { it != country }) Text(stringResource(R.string.ad_pay_unsaved_other_country), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_save_this_country_s_settings), enabled = on, busy = busy,
            modifier = Modifier.testTag("admin-pay-save"), onClick = {
                val problem = validate(country, f, enabled, ar)
                if (problem != null) { message = failure(problem); return@SabbaqButton }
                val change = buildJsonObject {
                    put("enabled", enabled)
                    put("price_month", Payments.parseMoney(f["price_month"].orEmpty()))
                    f["price_quarter"].orEmpty().let { if (it.isBlank()) put("price_quarter", JsonNull) else put("price_quarter", Payments.parseMoney(it)) }
                    f["price_year"].orEmpty().let { if (it.isBlank()) put("price_year", JsonNull) else put("price_year", Payments.parseMoney(it)) }
                    for (k in listOf("discount_month", "discount_quarter", "discount_year", "promo_pct")) put(k, f[k].orEmpty().toIntOrNull() ?: 0)
                    put("promo_message", f["promo_message"].orEmpty())
                    f["promo_days"].orEmpty().toIntOrNull()?.let { days ->
                        if (days == 0) {
                            // «0 = end it» (audit 05 M-02: refused before): no end date is no promotion, on every server.
                            put("promo_days", JsonNull)
                            put("promo_ends_at", JsonNull)
                        } else {
                            // The server counts the days from its own clock (0115, review admin #41); the end from this
                            // phone's clock is kept only for a server before 0115, which ignores «promo_days».
                            put("promo_days", days)
                            put("promo_ends_at", java.time.Instant.now().plus(java.time.Duration.ofDays(days.toLong())).toString())
                        }
                    }
                    put("iban", f["iban"].orEmpty().filterNot(Char::isWhitespace).uppercase())
                    if (country == "JO") put("cliq", f["cliq"].orEmpty())
                    put("account_name", f["account_name"].orEmpty()); put("bank_name", f["bank_name"].orEmpty())
                    put("note", f["note"].orEmpty()); put("whatsapp", f["whatsapp"].orEmpty())
                }
                scope.launch {
                    busy = true
                    val saving = country
                    AdminPayments.saveSettings(saving, change).fold({
                        drafts.remove(saving)
                        show(it, country)
                        message = success(if (ar) "حُفظت إعدادات التحويل لهذه الدولة." else "This country's transfer settings were saved.")
                    }, {
                        message = session.failureOf(it, if (ar) "لم يُحفظ؛ راجع الحقول ثم أعد المحاولة." else "Not saved; check the fields and try again.")
                    })
                    busy = false
                }
            })
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}

/** Whether the form differs from what the server holds for [country]: only then is it kept as a draft. */
internal object PaymentDrafts {
    fun changed(s: AdminPayments.Settings, country: String, enabled: Boolean, f: Map<String, String>): Boolean {
        val v = s.countries[country] ?: return f.values.any { it.isNotBlank() }
        val saved = mapOf(
            "price_month" to Payments.money(v.priceMonth), "price_quarter" to v.priceQuarter?.let(Payments::money).orEmpty(),
            "price_year" to v.priceYear?.let(Payments::money).orEmpty(), "discount_month" to v.discountMonth.toString(),
            "discount_quarter" to v.discountQuarter.toString(), "discount_year" to v.discountYear.toString(),
            "promo_pct" to v.promoPct.toString(), "promo_days" to "", "promo_message" to v.promoMessage.orEmpty(),
            "iban" to v.iban.orEmpty(), "cliq" to v.cliq.orEmpty(), "account_name" to v.accountName.orEmpty(),
            "bank_name" to v.bankName.orEmpty(), "note" to v.note.orEmpty(), "whatsapp" to v.whatsapp.orEmpty(),
        )
        return enabled != v.enabled || saved.any { (k, value) -> f[k].orEmpty() != value }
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
    // A one-digit typo has the right shape and reaches every driver of the country: the ISO 13616 check digits catch it
    // (review admin #37; private.iban_ok on the server, 0115).
    if (iban.isNotBlank() && !app.sabbaq.admin.AdminInputs.ibanChecksumOk(iban)) {
        return if (ar) "الآيبان غير صحيح: رقم التحقق لا يطابق. راجع الأرقام." else "The IBAN is wrong: its check digits do not match. Check the digits."
    }
    val promoDays = f["promo_days"].orEmpty()
    if (promoDays.isNotBlank() && (promoDays.toIntOrNull() ?: -1) !in 0..365) return if (ar) "مدة العرض من 1 إلى 365 يومًا، أو 0 لإنهائه." else "The promotion lasts 1–365 days, or 0 to end it."
    val cliq = f["cliq"].orEmpty()
    if (country == "JO" && cliq.isNotBlank() && Payments.cleanCliq(cliq) == null) return if (ar) "اسم CliQ: 3–40 حرفًا لاتينيًا أو رقمًا." else "CliQ alias: 3–40 Latin letters or digits."
    val wa = f["whatsapp"].orEmpty()
    if (wa.isNotBlank() && !Regex("^[1-9][0-9]{7,14}$").matches(wa)) return if (ar) "رقم واتساب دولي بلا + مثل 9665XXXXXXXX." else "WhatsApp in international form without +, e.g. 9665XXXXXXXX."
    if (enabled && (f["account_name"].orEmpty().isBlank() || (iban.isBlank() && cliq.isBlank()))) {
        return if (ar) "لا يُظهر التحويل بلا اسم مستفيد وآيبان أو CliQ." else "Transfers need a beneficiary and an IBAN or CliQ alias."
    }
    return null
}

/** [bytes] decoded at most [maxSide] pixels on its long side (a power-of-two sample), or null when it is no image. */
private fun scaledBitmap(bytes: ByteArray, maxSide: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
