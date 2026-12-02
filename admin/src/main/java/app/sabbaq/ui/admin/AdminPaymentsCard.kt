package app.sabbaq.ui.admin

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.payments.Payments
import app.sabbaq.admin.AdminPayments
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import app.sabbaq.admin.AdminInputs
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * «طلبات الدفع بالتحويل» (0029): the drivers' requests with the plan, amount, transfer reference
 * and receipt photo; approve or reject (with a note for the driver), newest first.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AdminPaymentRequestsCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    // The list, its filters and every money action live in one holder behind one lock (audit 20 U-04); this screen draws
    // it and keeps its dialogs. Searched and paged on the server (0138, audit 15 §8.3), by country too (0145, §8.5).
    val holder = remember { app.sabbaq.admin.AdminPaymentsState.live() }
    val view by holder.state.collectAsState()
    val status = view.status; val search = view.search; val country = view.country
    val rows = view.rows; val total = view.total; val hasMore = view.hasMore
    // The accounts' note per request, apart from the driver's (§8.3).
    val internals = remember { mutableStateMapOf<Long, String>() }
    var refunding by remember { mutableStateOf<AdminPayments.AdminRequest?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    // A receipt being deleted is the only work outside the holder.
    var working by remember { mutableStateOf(false) }
    val busy = view.busy || working
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    val notes = remember { mutableStateMapOf<Long, String>() }
    var receipt by remember { mutableStateOf<ImageBitmap?>(null) }
    // The request whose receipt is open, for its amount and reference above the picture.
    var receiptFor by remember { mutableStateOf<AdminPayments.AdminRequest?>(null) }
    var loadingReceipt by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<AdminPayments.AdminRequest?>(null) }
    // The request and the decision waiting for the administrator's yes: a tap moves money and months.
    var reviewing by remember { mutableStateOf<Pair<AdminPayments.AdminRequest, Boolean>?>(null) }

    LaunchedEffect(reload, status, search, country) {
        if (search.isNotEmpty()) kotlinx.coroutines.delay(400)
        holder.load()
    }
    LaunchedEffect(view.failed) {
        view.failed?.let { message = session.failureOf(it, if (ar) "تعذر تحميل طلبات الدفع." else "Could not load the payment requests.") }
    }

    fun more() = scope.launch { holder.more() }

    refunding?.let { r ->
        val reason = notes[r.id].orEmpty()
        AdminConfirm(
            title = stringResource(R.string.ad_pay_refund),
            text = stringResource(R.string.ad_pay_refund_q, r.name ?: "—", app.sabbaq.ui.ArabicCount.months(r.months), reason),
            confirm = stringResource(R.string.ad_pay_refund),
            onConfirm = {
                refunding = null
                scope.launch {
                    holder.refund(r.id, reason).fold({ error ->
                        message = if (error != null) failure(AdminPayments.reviewErrorText(error, ar))
                            else success(if (ar) "استُرد التحويل وخُصمت مدته وأُبلغ السائق." else "Reversed; its time was taken back and the driver told.")
                        reload++
                    }, { message = session.failureOf(it, if (ar) "تعذر الاسترداد." else "Could not reverse it.") })
                }
            }, onDismiss = { refunding = null },
            // Takes back paid time: red, and the phone's lock confirms it (Gemini 279 #200).
            destructive = true)
    }

    fun review(r: AdminPayments.AdminRequest, approve: Boolean) = scope.launch {
        // The note is kept with an approval too (audit 20 M-01): the server stores it on the request either way.
        holder.review(r.id, approve, notes[r.id], internals[r.id]).fold({ error ->
            message = if (error != null) failure(AdminPayments.reviewErrorText(error, ar))
                else success(if (approve) (if (ar) "وافقت على الطلب وفُعّل اشتراك ${r.name ?: "السائق"}." else "Approved; ${r.name ?: "the driver"}'s subscription is active.")
                    else (if (ar) "رُفض الطلب وأُبلغ السائق." else "Rejected; the driver is told."))
            // The reviewed request leaves the list at once, so its buttons are never pressed again on the old list while
            // it reloads (audit 20 H-04); its typed reason goes with it (N-03: the map kept every one).
            if (error == null) { notes.remove(r.id); internals.remove(r.id) }
            reload++
        }, { message = session.failureOf(it, if (ar) "لم نتأكد من المراجعة؛ أعد التحميل." else "Could not confirm the review; reload.") })
    }

    reviewing?.let { (r, approve) ->
        val amount = "${Payments.money(r.amountMinor)} ${app.sabbaq.admin.AdminControl.currencyLabel(r.currency)}"
        AdminConfirm(
            title = stringResource(if (approve) R.string.ad_pay_confirm_approve_t else R.string.ad_pay_confirm_reject_t),
            text = stringResource(if (approve) R.string.ad_pay_confirm_approve else R.string.ad_pay_confirm_reject,
                r.name ?: "—", app.sabbaq.ui.ArabicCount.months(r.months), amount),
            confirm = stringResource(if (approve) R.string.ad_approve_2 else R.string.ad_reject),
            onConfirm = { review(r, approve) }, onDismiss = { reviewing = null },
         destructive = true)
    }

    receipt?.let { image ->
        // Pinched and dragged to read a bank's reference digits, a double tap back to the whole receipt, and the request's
        // amount and reference above it to compare (audit 20 M-01).
        var zoom by remember(image) { mutableStateOf(1f) }
        var pan by remember(image) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        // A receipt photographed sideways is turned a quarter at a time (audit 20 M-01).
        var turns by remember(image) { mutableStateOf(0) }
        // The phone's whole width, the reference selectable to copy, and the decision beside the receipt (Gemini 279 #200).
        AlertDialog(onDismissRequest = { receipt = null; receiptFor = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), confirmButton = {
            TextButton(onClick = { receipt = null; receiptFor = null }) { Text(stringResource(app.sabbaq.R.string.sv_close)) }
        }, dismissButton = {
            TextButton(onClick = { turns = (turns + 1) % 4; zoom = 1f; pan = androidx.compose.ui.geometry.Offset.Zero },
                modifier = Modifier.testTag("admin-receipt-rotate")) { Text(stringResource(R.string.ad_receipt_rotate)) }
        }, title = { Text(stringResource(R.string.ad_receipt_photo)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                receiptFor?.let { r ->
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text("${Payments.money(r.amountMinor)} ${app.sabbaq.admin.AdminControl.currencyLabel(r.currency)} · " + stringResource(R.string.ad_reference) + r.reference,
                            style = MaterialTheme.typography.titleSmall)
                    }
                    if (r.status == "pending") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { receipt = null; receiptFor = null; reviewing = r to true },
                            modifier = Modifier.testTag("admin-receipt-approve")) { Text(stringResource(R.string.ad_approve_2)) }
                        TextButton(onClick = { receipt = null; receiptFor = null; reviewing = r to false },
                            modifier = Modifier.testTag("admin-receipt-reject")) { Text(stringResource(R.string.ad_reject), color = MaterialTheme.colorScheme.error) }
                    }
                }
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().heightIn(max = 640.dp).clipToBounds()
                    .pointerInput(image) {
                        detectTransformGestures { _, move, scale, _ ->
                            zoom = (zoom * scale).coerceIn(1f, 6f)
                            pan = if (zoom == 1f) androidx.compose.ui.geometry.Offset.Zero else pan + move
                        }
                    }
                    .pointerInput(image) { detectTapGestures(onDoubleTap = { zoom = 1f; pan = androidx.compose.ui.geometry.Offset.Zero }) }) {
                    Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth()
                        .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y; rotationZ = turns * 90f })
                }
            }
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
                        working = true
                        app.sabbaq.admin.AdminFiles.deleteFile("receipt", r.id.toString(), path).fold({
                            message = success(if (ar) "حُذفت صورة الإيصال." else "The receipt photo was deleted.")
                            reload++
                        }, { message = session.failureOf(it, if (ar) "تعذر حذف الصورة. أعد المحاولة." else "Could not delete the photo. Try again.") })
                        working = false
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
                SabbaqChip(selected = status == key, onClick = { holder.filter(status = key) }, label = { Text(label) })
            }
        }
        AdminField(stringResource(R.string.ad_pay_search), search, { holder.filter(search = it) })
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null to stringResource(app.sabbaq.R.string.afe_target_all), "SA" to stringResource(R.string.ad_country_sa),
                "JO" to stringResource(R.string.ad_country_jo)).forEach { (key, label) ->
                SabbaqChip(selected = country == key, onClick = { holder.filter(country = key) }, label = { Text(label) })
            }
        }
        if (rows.isEmpty() && !busy) Text(stringResource(R.string.ad_no_requests), style = MaterialTheme.typography.bodySmall)
        if (total > 0) Text(stringResource(R.string.ad_pay_shown, rows.size, total), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEach { r ->
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${r.name ?: "—"} · ${r.phone ?: "—"} · ${r.country}", fontWeight = FontWeight.SemiBold)
                // The warning signs before any decision (0145, audit 20 §8.2): red, each with its count.
                if (r.warned) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (r.blocked) Text(stringResource(R.string.ad_pay_warn_blocked), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (r.similarRef > 0) Text(stringResource(R.string.ad_pay_warn_reference, r.similarRef), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (r.sameReceipt > 0) Text(stringResource(R.string.ad_pay_warn_receipt, r.sameReceipt), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (r.rejected30d >= 2) Text(stringResource(R.string.ad_pay_warn_rejected, r.rejected30d), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text((stringResource(R.string.ad_month_s, r.months)) + "${Payments.money(r.amountMinor)} ${app.sabbaq.admin.AdminControl.currencyLabel(r.currency)}" +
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
                        receiptFor = r
                        scope.launch {
                            try {
                                app.sabbaq.admin.AdminNetwork.downloadReceipt(path).fold({ bytes ->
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
                r.internalNote?.let { Text(stringResource(R.string.ad_pay_internal_shown, it), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (r.status == "pending") {
                    AdminField(stringResource(R.string.ad_reason_for_the_driver_if),
                        notes[r.id].orEmpty(), { notes[r.id] = it.take(200) }, enabled = !busy)
                    // The reasons a transfer is refused most, in one tap (audit 20 M-01).
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(R.string.ad_pay_reason_amount, R.string.ad_pay_reason_unclear, R.string.ad_pay_reason_not_arrived, R.string.ad_pay_reason_reference).forEach { reason ->
                            val text = stringResource(reason)
                            SabbaqChip(selected = notes[r.id] == text, enabled = !busy, onClick = { notes[r.id] = text }, label = { Text(text, maxLines = 1) })
                        }
                    }
                    AdminField(stringResource(R.string.ad_pay_internal_note), internals[r.id].orEmpty(), { internals[r.id] = it.take(500) },
                        enabled = !busy, maxLength = 500)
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
    AdminReconcileCard(session)
    AdminFraudSignalsCard(session)
}

/** Today, yesterday and the last 7 days of approved transfers per currency, to match the bank statement (0145, audit 20 §8.4). */
@Composable
private fun AdminReconcileCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var rows by remember { mutableStateOf<List<AdminPayments.Reconcile>?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        AdminPayments.reconcile().fold({ rows = it; message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل المطابقة اليومية." else "Could not load the daily reconciliation.")
        })
    }
    SabbaqCard(title = stringResource(R.string.ad_pay_reconcile), subtitle = stringResource(R.string.ad_pay_reconcile_sub)) {
        val list = rows
        if (list != null && list.isEmpty()) Text(stringResource(R.string.ad_pay_reconcile_none), style = MaterialTheme.typography.bodySmall)
        list?.forEach { c ->
            val cur = app.sabbaq.admin.AdminControl.currencyLabel(c.currency)
            Text(stringResource(R.string.ad_pay_reconcile_line, "${Payments.money(c.today)} $cur", c.todayCount,
                "${Payments.money(c.yesterday)} $cur", "${Payments.money(c.week)} $cur", c.weekCount),
                style = MaterialTheme.typography.bodyMedium)
        }
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
    }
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
    // The country and the change waiting for the administrator's yes (audit 20 H-04).
    var confirmPay by remember { mutableStateOf<Pair<String, JsonObject>?>(null) }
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
    val cur = app.sabbaq.admin.AdminControl.currencyLabel(v?.currency ?: "SAR")
    val on = loaded != null && !busy
    SabbaqCard(title = stringResource(R.string.ad_bank_transfer),
        modifier = Modifier.testTag("admin-pay-settings")) {
        loaded?.let { Text(stringResource(R.string.ad_requests_pending, it.pending), style = MaterialTheme.typography.labelMedium) }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            app.sabbaq.admin.AdminZones.COUNTRIES.forEach { c ->
                SabbaqChip(selected = country == c, onClick = {
                    if (c != country) {
                        loaded?.let { if (PaymentDrafts.changed(it, country, enabled, f)) drafts[country] = enabled to f.toMap() }
                        country = c
                        loaded?.let { show(it, c) }
                    }
                },
                    // Not while a save is under way: the country being saved stays the one on screen (audit 20 M-02).
                    enabled = !busy,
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
                    put("price_month", app.sabbaq.admin.AdminPayments.parseMoney(f["price_month"].orEmpty()))
                    f["price_quarter"].orEmpty().let { if (it.isBlank()) put("price_quarter", JsonNull) else put("price_quarter", app.sabbaq.admin.AdminPayments.parseMoney(it)) }
                    f["price_year"].orEmpty().let { if (it.isBlank()) put("price_year", JsonNull) else put("price_year", app.sabbaq.admin.AdminPayments.parseMoney(it)) }
                    for (k in listOf("discount_month", "discount_quarter", "discount_year", "promo_pct")) put(k, AdminInputs.normalizeDigits(f[k].orEmpty()).trim().toIntOrNull() ?: 0)
                    put("promo_message", f["promo_message"].orEmpty())
                    AdminInputs.normalizeDigits(f["promo_days"].orEmpty()).trim().toIntOrNull()?.let { days ->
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
                // Every driver of the country pays to these details: what changes is said and confirmed first (audit 20 H-04).
                confirmPay = country to change
            })
        confirmPay?.let { (saving, change) ->
            val base = loaded?.countries?.get(saving)?.raw ?: JsonObject(emptyMap())
            val keys = AdminPayments.changedKeys(change, base)
            // Each change as before → after (audit 20 U-02.1), and a red word when the account the drivers pay to changes.
            fun value(o: JsonObject, k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.ifBlank { null } ?: "—"
            val lines = keys.joinToString("\n") { k -> "• $k: ${value(base, k)} ← ${value(change, k)}".let { if (ar) it else it.replace(" ← ", " → ") } }
            val sensitive = keys.any { it in setOf("iban", "cliq", "account_name", "bank_name") }
            AdminConfirm(if (ar) "حفظ إعدادات التحويل لكل سائقي الدولة؟" else "Save the transfer settings for every driver of the country?",
                (if (keys.isEmpty()) (if (ar) "لا شيء يتغير." else "Nothing changes.") else lines) +
                    (if (sensitive) (if (ar) "\n\n⚠ يظهر هذا الحساب البنكي فورًا لكل سائقي الدولة: تأكد منه حرفًا حرفًا." else "\n\n⚠ This bank account shows at once to every driver of the country: check it character by character.") else ""),
                if (ar) "حفظ" else "Save", destructive = true, onDismiss = { confirmPay = null }, onConfirm = {
                confirmPay = null
                scope.launch {
                    busy = true
                    AdminPayments.saveSettings(saving, change, base).fold({
                        drafts.remove(saving)
                        show(it, country)
                        message = success(if (ar) "حُفظت إعدادات التحويل لهذه الدولة." else "This country's transfer settings were saved.")
                    }, {
                        message = session.failureOf(it, if (ar) "لم يُحفظ؛ راجع الحقول ثم أعد المحاولة." else "Not saved; check the fields and try again.")
                    })
                    busy = false
                }
            })
        }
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
    val month = app.sabbaq.admin.AdminPayments.parseMoney(f["price_month"].orEmpty())
    if (month == null || month < 1) return if (ar) "سعر الشهر مطلوب، مثل 20 أو 18.75." else "The month price is required, e.g. 20 or 18.75."
    for (k in listOf("price_quarter", "price_year")) {
        val text = f[k].orEmpty()
        if (text.isNotBlank() && (app.sabbaq.admin.AdminPayments.parseMoney(text) ?: 0) < 1) return if (ar) "سعر غير صالح في خطة 3 أشهر أو السنة." else "A 3-month or year price is not valid."
    }
    if (listOf("discount_month", "discount_quarter", "discount_year", "promo_pct").any { (f[it].orEmpty().toIntOrNull() ?: 0) !in 0..90 }) {
        return if (ar) "كل خصم بين 0 و90." else "Each discount is 0–90."
    }
    val iban = f["iban"].orEmpty()
    if (iban.isNotBlank() && app.sabbaq.admin.AdminPayments.cleanIban(country, iban) == null) {
        return if (country == "SA") (if (ar) "الآيبان السعودي يبدأ بـ SA ويتبعه 22 حرفًا ورقمًا." else "A Saudi IBAN is SA followed by 22 characters.")
        else (if (ar) "الآيبان الأردني يبدأ بـ JO ويتبعه 28 حرفًا ورقمًا." else "A Jordanian IBAN is JO followed by 28 characters.")
    }
    // A one-digit typo has the right shape and reaches every driver of the country: the ISO 13616 check digits catch it
    // (review admin #37; private.iban_ok on the server, 0115).
    if (iban.isNotBlank() && !app.sabbaq.admin.AdminInputs.ibanChecksumOk(iban)) {
        return if (ar) "الآيبان غير صحيح: رقم التحقق لا يطابق. راجع الأرقام." else "The IBAN is wrong: its check digits do not match. Check the digits."
    }
    val promoDays = f["promo_days"].orEmpty()
    if (promoDays.isNotBlank() && (AdminInputs.normalizeDigits(promoDays).trim().toIntOrNull() ?: -1) !in 0..365) return if (ar) "مدة العرض من 1 إلى 365 يومًا، أو 0 لإنهائه." else "The promotion lasts 1–365 days, or 0 to end it."
    val cliq = f["cliq"].orEmpty()
    if (country == "JO" && cliq.isNotBlank() && app.sabbaq.admin.AdminPayments.cleanCliq(cliq) == null) return if (ar) "اسم CliQ: 3–40 حرفًا لاتينيًا أو رقمًا." else "CliQ alias: 3–40 Latin letters or digits."
    val wa = f["whatsapp"].orEmpty()
    if (wa.isNotBlank() && !Regex("^[1-9][0-9]{7,14}$").matches(wa)) return if (ar) "رقم واتساب دولي بلا + مثل 9665XXXXXXXX." else "WhatsApp in international form without +, e.g. 9665XXXXXXXX."
    // Saudi Arabia has no CliQ field: its transfers need the IBAN; Jordan's need the IBAN or the CliQ alias (audit 20 M-02).
    if (enabled && (f["account_name"].orEmpty().isBlank() || (if (country == "JO") iban.isBlank() && cliq.isBlank() else iban.isBlank()))) {
        return if (country == "JO") (if (ar) "لا يُظهر التحويل بلا اسم مستفيد وآيبان أو CliQ." else "Transfers need a beneficiary and an IBAN or CliQ alias.")
            else (if (ar) "لا يُظهر التحويل بلا اسم مستفيد وآيبان." else "Transfers need a beneficiary and an IBAN.")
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
