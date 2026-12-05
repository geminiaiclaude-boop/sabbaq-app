package app.sabbaq.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.network.SupabaseClient
import app.sabbaq.payments.Payments
import app.sabbaq.payments.ReceiptImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * The reference app's way to subscribe (0029): choose a plan, see the bank transfer details,
 * transfer, then send the transfer reference with an optional receipt photo — or activate on
 * WhatsApp. While the request is under review the form is replaced by its state; an approval
 * refreshes the account at once ([onApproved]). When the administration has not switched
 * transfers on for the driver's country, [fallback] is shown instead.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun TransferPaymentCard(
    accountLabel: String?,
    expired: Boolean,
    onMessage: (String?, Boolean) -> Unit,
    onApproved: () -> Unit,
    fallback: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<Payments.Offer?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var months by rememberSaveable { mutableIntStateOf(1) }
    var custom by rememberSaveable { mutableStateOf(false) }
    var customText by rememberSaveable { mutableStateOf("") }
    var reference by rememberSaveable { mutableStateOf("") }
    var receipt by remember { mutableStateOf<ByteArray?>(null) }
    var sending by remember { mutableStateOf(false) }
    val receiptOnce = remember { app.sabbaq.payments.ReceiptOnce() }
    // Leaving the card with an uploaded photo no request carries: the photo is deleted, not left in the bucket.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { ReceiptCleanup.abandon(receiptOnce) } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(reload) {
        Payments.offer().fold({
            offer = it; failed = false
            // The first plan offered when the server has none of one month (audit 04 4.11: nothing was chosen then).
            if (!custom && it.plans.isNotEmpty() && it.plans.none { p -> p.months == months }) months = it.plans.first().months
        }, { failed = offer == null })
    }
    // Under review: look again every minute, so an approval shows without leaving the page.
    WhileOnScreen(offer?.pending?.id) {
        if (offer?.pending == null) return@WhileOnScreen
        while (true) { delay(60_000); reload++ }
    }
    // The promo countdown shows minutes: it ticks every 30 s, on screen, and stops when the promo ends (audit A5-11:
    // every second, for ever, after its end too).
    WhileOnScreen(offer?.promoEndsAt) {
        while (true) {
            now = System.currentTimeMillis()
            val ends = offer?.promoEndsAt?.toEpochMilli() ?: break
            if (now >= ends) break
            delay(30_000)
        }
    }
    // An approval refreshes the account once, whatever page shows it.
    LaunchedEffect(offer?.lastDecision?.id, offer?.lastDecision?.status) {
        val decided = offer?.lastDecision ?: return@LaunchedEffect
        if (decided.status == "approved" && PaymentMarks.firstSight(context, decided.id)) onApproved()
    }

    val picker = rememberLauncherOrNull(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherOrNull
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { ReceiptImage.jpeg(context, uri) }
            receipt = bytes
            onMessage(if (bytes == null) context.getString(R.string.pay_attach_failed) else null, bytes == null)
        }
    }

    val loaded = offer
    if (loaded == null) {
        if (failed) SabbaqCard(title = stringResource(R.string.pay_title)) {
            Text(stringResource(R.string.pay_load_failed), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { reload++ }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pay_retry)) }
        } else Text(stringResource(R.string.pay_loading), style = MaterialTheme.typography.bodySmall)
        if (failed) fallback()
        return
    }
    if (!loaded.enabled) { fallback(); return }

    val currency = Money.currencyLabel(loaded.currency)
    val chosen = if (custom) customText.toIntOrNull()?.takeIf { it in 1..24 } else months

    SabbaqCard(title = stringResource(R.string.pay_title), subtitle = stringResource(R.string.pay_sub), modifier = Modifier.testTag("pay-transfer")) {
        val ends = loaded.promoEndsAt
        if (ends != null && ends.toEpochMilli() > now) {
            loaded.promoMessage?.let { Text("🔥 $it", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
            val left = (ends.toEpochMilli() - now) / 1000
            Text(stringResource(R.string.pay_promo_ends, stringResource(R.string.pay_countdown, (left / 86_400).toInt(), ((left % 86_400) / 3_600).toInt(), ((left % 3_600) / 60).toInt())),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("pay-countdown"))
        }

        val pending = loaded.pending
        if (pending != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Icon(Icons.Outlined.HourglassTop, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.pay_pending_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(stringResource(R.string.pay_pending, pending.months, Payments.money(pending.amountMinor), currency, pending.reference),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("pay-pending"))
            SabbaqButton(stringResource(R.string.pay_refresh), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
            // A request sent with a wrong number is withdrawn and sent again (0138, audit 15 §8.4).
            var askCancel by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            val cancelScope = androidx.compose.runtime.rememberCoroutineScope()
            val cancelFailed = stringResource(R.string.pay_cancel_failed)
            SabbaqButton(stringResource(R.string.pay_cancel), onClick = { askCancel = true }, style = SabbaqButtonStyle.Secondary,
                modifier = Modifier.testTag("pay-cancel"))
            if (askCancel) androidx.compose.material3.AlertDialog(onDismissRequest = { askCancel = false },
                title = { Text(stringResource(R.string.pay_cancel)) }, text = { Text(stringResource(R.string.pay_cancel_q)) },
                confirmButton = { androidx.compose.material3.TextButton(onClick = {
                    askCancel = false
                    cancelScope.launch {
                        SupabaseClient.driverRpc("cancel_my_payment_request").fold({ reload++ }, { onMessage(cancelFailed, true) })
                    }
                }) { Text(stringResource(R.string.pay_cancel)) } },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { askCancel = false }) { Text(stringResource(R.string.ss_cancel)) } })
            WhatsAppButton(loaded, accountLabel, expired, onMessage)
            return@SabbaqCard
        }
        loaded.lastDecision?.let { decided ->
            if (decided.status == "rejected") {
                Text(stringResource(R.string.pay_rejected), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                decided.note?.let { Text(stringResource(R.string.pay_rejected_note, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            } else if (decided.status == "approved" && PaymentMarks.recent(decided.reviewedAt)) {
                Text(stringResource(R.string.pay_approved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }

        // Plan selector.
        Text(stringResource(R.string.pay_choose), style = MaterialTheme.typography.labelLarge)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            loaded.plans.forEach { p ->
                SabbaqChip(selected = !custom && months == p.months, onClick = { custom = false; months = p.months },
                    label = { Text(planLabel(p.months)) }, modifier = Modifier.testTag("pay-plan-${p.months}"))
            }
        }
        SabbaqChip(selected = custom, onClick = { custom = true }, label = { Text(stringResource(R.string.pay_custom)) })
        if (custom) OutlinedTextField(value = customText, onValueChange = { customText = app.sabbaq.core.engine.JeenyLexicon.latinDigits(it).filter { c -> c in '0'..'9' }.take(2) },
            label = { Text(stringResource(R.string.pay_custom_months)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        val amount = chosen?.let(loaded::amountFor)
        if (chosen != null && amount != null) {
            val full = loaded.fullFor(chosen) ?: amount
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Payments.money(amount)} $currency", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("pay-amount"))
                if (full > amount) Text("${Payments.money(full)} $currency", style = MaterialTheme.typography.bodyMedium,
                    textDecoration = TextDecoration.LineThrough, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val pct = loaded.discountFor(chosen)
            if (pct > 0) Text(stringResource(R.string.pay_discount, pct), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            // A longer plan as a monthly price and what it saves against paying month by month (audit 31-18).
            if (chosen > 1) {
                Text(stringResource(R.string.pay_per_month, Payments.money(amount / chosen), currency), style = MaterialTheme.typography.bodySmall)
                if (full > amount) Text(stringResource(R.string.pay_you_save, Payments.money(full - amount), currency),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }

        // Bank details.
        Text(stringResource(R.string.pay_bank_title), style = MaterialTheme.typography.labelLarge)
        loaded.bankName?.let { Text(stringResource(R.string.pay_bank_name, it), style = MaterialTheme.typography.bodyMedium) }
        loaded.accountName?.let { Text(stringResource(R.string.pay_account_name, it), style = MaterialTheme.typography.bodyMedium) }
        loaded.iban?.let { iban ->
            CopyRow(stringResource(R.string.pay_iban_label), Payments.groupedIban(iban), iban, "pay-iban", onMessage)
            Text(stringResource(R.string.pay_steps_iban), style = MaterialTheme.typography.bodySmall)
        }
        loaded.cliq?.let { alias ->
            CopyRow(stringResource(R.string.pay_cliq_label), alias, alias, "pay-cliq", onMessage)
            Text(stringResource(R.string.pay_steps_cliq), style = MaterialTheme.typography.bodySmall)
        }
        loaded.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

        // Payment form.
        OutlinedTextField(value = reference, onValueChange = { reference = it.take(48) },
            label = { Text(stringResource(R.string.pay_reference)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            modifier = Modifier.fillMaxWidth().testTag("pay-reference"))
        val photo = receipt
        if (photo != null) {
            // A small sampled copy, decoded off the main thread (audit 04 4.11: the whole picture was decoded on it).
            val thumb by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(photo, 0, photo.size, bounds)
                        var sample = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) sample *= 2
                        BitmapFactory.decodeByteArray(photo, 0, photo.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                    }.getOrNull()
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                thumb?.let { Image(it, contentDescription = stringResource(R.string.pay_attached), modifier = Modifier.size(64.dp)) }
                Column {
                    Text(stringResource(R.string.pay_attached), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { receipt = null; ReceiptCleanup.abandon(receiptOnce) }) { Text(stringResource(R.string.pay_attach_remove)) }
                }
            }
        }
        SabbaqButton(stringResource(if (photo == null) R.string.pay_attach else R.string.pay_attach_change),
            icon = Icons.Outlined.AddPhotoAlternate, style = SabbaqButtonStyle.Secondary, enabled = !sending && picker != null,
            onClick = { picker?.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
        val texts = errorTexts()
        SabbaqButton(stringResource(R.string.pay_send), icon = Icons.AutoMirrored.Outlined.Send, busy = sending, enabled = !sending,
            modifier = Modifier.testTag("pay-send"), onClick = {
                val m = chosen ?: run { onMessage(texts["bad_months"], true); return@SabbaqButton }
                if (Payments.cleanReference(reference) == null) { onMessage(texts["bad_reference"], true); return@SabbaqButton }
                // Set before the call: a second tap in the same instant sends nothing (audit A5-13).
                if (sending) return@SabbaqButton
                sending = true
                scope.launch {
                    try {
                        val path = photo?.let { bytes ->
                            receiptOnce.path(bytes, { SupabaseClient.uploadReceipt(it) }, { SupabaseClient.deleteReceipt(it) }).getOrElse { onMessage(texts["receipt"], true); return@launch }
                        }
                        Payments.submit(m, reference, path).fold({ error ->
                            if (error == null) { receiptOnce.committed(); reference = ""; receipt = null; onMessage(texts["sent"], false); reload++ }
                            else onMessage(texts[error] ?: texts["unknown"], true)
                        }, { onMessage(texts["network"], true) })
                    } finally { sending = false }
                }
            })
        WhatsAppButton(loaded, accountLabel, expired, onMessage)
    }
}

/** «تفعيل عبر واتساب», or «تجديد الاشتراك عبر واتساب» once the subscription ended. */
@Composable
private fun WhatsAppButton(offer: Payments.Offer, accountLabel: String?, expired: Boolean, onMessage: (String?, Boolean) -> Unit) {
    val context = LocalContext.current
    val number = offer.validWhatsapp
    val missing = stringResource(R.string.pay_whatsapp_missing)
    val failed = stringResource(R.string.pay_whatsapp_failed)
    val text = stringResource(if (expired) R.string.pay_whatsapp_renew_message else R.string.pay_whatsapp_message, accountLabel ?: "—")
    SabbaqButton(stringResource(if (expired) R.string.pay_whatsapp_renew else R.string.pay_whatsapp), style = SabbaqButtonStyle.Secondary,
        modifier = Modifier.testTag("pay-whatsapp"), onClick = {
            if (number == null) { onMessage(missing, true); return@SabbaqButton }
            val url = "https://wa.me/$number?text=" + URLEncoder.encode(text, "UTF-8").replace("+", "%20")
            if (runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isFailure) onMessage(failed, true)
        })
}

@Composable
private fun CopyRow(label: String, shown: String, value: String, tag: String, onMessage: (String?, Boolean) -> Unit) {
    val context = LocalContext.current
    val copied = stringResource(R.string.pay_copied)
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(shown, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).testTag(tag))
        TextButton(onClick = { copy(context, value); onMessage(copied, false) }, modifier = Modifier.heightIn(min = 48.dp)) {
            androidx.compose.material3.Icon(Icons.Outlined.ContentCopy, contentDescription = null)
            Text(stringResource(R.string.pay_copy))
        }
    }
}

@Composable
private fun planLabel(months: Int): String = when (months) {
    1 -> stringResource(R.string.pay_plan_month)
    3 -> stringResource(R.string.pay_plan_quarter)
    12 -> stringResource(R.string.pay_plan_year)
    else -> stringResource(R.string.pay_plan_months, months)
}

@Composable
private fun errorTexts(): Map<String, String> = mapOf(
    "sent" to stringResource(R.string.pay_sent),
    "bad_reference" to stringResource(R.string.pay_err_reference),
    "bad_months" to stringResource(R.string.pay_err_months),
    "pending_exists" to stringResource(R.string.pay_err_pending),
    "reference_used" to stringResource(R.string.pay_err_used),
    "too_many" to stringResource(R.string.pay_err_too_many),
    "transfer_off" to stringResource(R.string.pay_err_off),
    "bad_receipt" to stringResource(R.string.pay_err_receipt),
    "receipt_used" to stringResource(R.string.pay_err_receipt_used),
    "receipt" to stringResource(R.string.pay_err_receipt),
    "banned" to stringResource(R.string.pay_err_account),
    "rejected" to stringResource(R.string.pay_err_account),
    "no_driver" to stringResource(R.string.pay_err_account),
    "network" to stringResource(R.string.pay_err_network),
    "unknown" to stringResource(R.string.pay_err_unknown),
)

private fun copy(context: Context, text: String) {
    runCatching { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Sabbaq", text)) }
}

/** Which approvals this phone already acted on, so an approval refreshes the account once. */
internal object PaymentMarks {
    private const val PREFS = "sabbaq_payments"
    private const val KEY = "approved_seen"

    fun firstSight(context: Context, requestId: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY, 0L) >= requestId) return false
        prefs.edit().putLong(KEY, requestId).apply()
        return true
    }

    /** Another account on this phone starts with nothing seen (audit 04 4.11: its lower request ids were «seen»). */
    fun clear(context: Context) {
        runCatching { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply() }
    }

    /** An approval is worth a line on the page for a week after it was given. */
    fun recent(reviewedAt: String?): Boolean {
        val at = reviewedAt?.let(Payments::instant) ?: return false
        return System.currentTimeMillis() - at.toEpochMilli() < 7L * 24 * 60 * 60 * 1000
    }
}

/** Deletes an abandoned receipt photo outside the card's own scope, which ends with the card. */
private object ReceiptCleanup {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    fun abandon(once: app.sabbaq.payments.ReceiptOnce) {
        scope.launch { once.abandon { SupabaseClient.deleteReceipt(it) } }
    }
}
