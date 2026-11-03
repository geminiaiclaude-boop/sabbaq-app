package app.sabbaq.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.payments.Payments
import kotlinx.coroutines.launch
import java.net.URLEncoder

/**
 * The reference app's subscription by bank transfer (0029): plans, the administration's IBAN with
 * a copy button, the transfer reference, and WhatsApp as the other way. Shown only once the
 * administration switched transfers on; a pending request replaces the form until it is reviewed.
 */
@Composable
internal fun TransferPaymentCard(accountLabel: String?, onMessage: (String?, Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<Payments.Offer?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var months by remember { mutableIntStateOf(1) }
    var custom by remember { mutableStateOf(false) }
    var customText by remember { mutableStateOf("") }
    var reference by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }

    LaunchedEffect(reload) { offer = Payments.offer().getOrNull() }
    val o = offer?.takeIf { it.enabled } ?: return

    val chosen = if (custom) customText.toIntOrNull()?.takeIf { it in 1..24 } else months
    // The server prices a custom length with the discount of its tier (1, 3 or 12 months).
    val tier = o.plans.lastOrNull { (chosen ?: 1) >= it.months } ?: o.plans.firstOrNull()
    val amount = chosen?.let { m -> o.plans.firstOrNull { it.months == m }?.amountMinor
        ?: tier?.let { maxOf(1, Math.round(o.monthMinor.toDouble() * m * (100 - it.discountPct) / 100).toInt()) } }
    val currency = if (o.currency == "SAR") stringResource(R.string.pay_currency_sar) else o.currency

    SabbaqCard(title = stringResource(R.string.pay_title), subtitle = stringResource(R.string.pay_sub),
        icon = Icons.Outlined.AccountBalance, modifier = Modifier.testTag("pay-transfer")) {
        o.promoMessage?.let { Text("🔥 $it", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }

        val pending = o.pending
        if (pending != null) {
            Text(stringResource(R.string.pay_pending, pending.months, Payments.money(pending.amountMinor), currency, pending.reference),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("pay-pending"))
            SabbaqButton(stringResource(R.string.pay_refresh), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
            return@SabbaqCard
        }
        o.requests.firstOrNull()?.takeIf { it.status == "rejected" }?.let { r ->
            Text(stringResource(R.string.pay_rejected, r.reference, r.note ?: "—"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        Text(stringResource(R.string.pay_choose), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            o.plans.forEach { p ->
                FilterChip(selected = !custom && months == p.months, onClick = { custom = false; months = p.months },
                    label = { Text(planLabel(p.months)) })
            }
            FilterChip(selected = custom, onClick = { custom = true }, label = { Text(stringResource(R.string.pay_custom)) })
        }
        if (custom) OutlinedTextField(value = customText, onValueChange = { customText = it.filter(Char::isDigit).take(2) },
            label = { Text(stringResource(R.string.pay_custom_months)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())

        if (amount != null) {
            val full = o.monthMinor * (chosen ?: 1)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${Payments.money(amount)} $currency", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if (full > amount) Text("${Payments.money(full)} $currency", style = MaterialTheme.typography.bodyMedium,
                    textDecoration = TextDecoration.LineThrough, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val pct = tier?.discountPct ?: 0
            if (pct > 0) Text(stringResource(R.string.pay_discount, pct), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }

        Text(stringResource(R.string.pay_bank_title), style = MaterialTheme.typography.labelLarge)
        o.bankName?.let { Text(stringResource(R.string.pay_bank_name, it), style = MaterialTheme.typography.bodyMedium) }
        o.accountName?.let { Text(stringResource(R.string.pay_account_name, it), style = MaterialTheme.typography.bodyMedium) }
        o.iban?.let { iban ->
            Text(Payments.groupedIban(iban), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("pay-iban"))
            val copied = stringResource(R.string.pay_iban_copied)
            SabbaqButton(stringResource(R.string.pay_copy_iban), icon = Icons.Outlined.ContentCopy, style = SabbaqButtonStyle.Secondary,
                onClick = { copy(context, iban); onMessage(copied, false) })
        }
        o.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(stringResource(R.string.pay_steps), style = MaterialTheme.typography.bodySmall)

        OutlinedTextField(value = reference, onValueChange = { reference = it.take(48) },
            label = { Text(stringResource(R.string.pay_reference)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            modifier = Modifier.fillMaxWidth().testTag("pay-reference"))
        val messages = errorTexts()
        SabbaqButton(stringResource(R.string.pay_send), icon = Icons.AutoMirrored.Outlined.Send, busy = sending,
            enabled = !sending && chosen != null, modifier = Modifier.testTag("pay-send"), onClick = {
                val m = chosen ?: return@SabbaqButton
                if (Payments.cleanReference(reference) == null) { onMessage(messages["bad_reference"], true); return@SabbaqButton }
                scope.launch {
                    sending = true
                    Payments.submit(m, reference).fold({ error ->
                        if (error == null) { reference = ""; onMessage(messages["sent"], false); reload++ }
                        else onMessage(messages[error] ?: messages["unknown"], true)
                    }, { onMessage(messages["network"], true) })
                    sending = false
                }
            })

        o.whatsapp?.takeIf { Regex("^[1-9][0-9]{7,14}$").matches(it) }?.let { number ->
            val text = stringResource(R.string.pay_whatsapp_message, accountLabel ?: "—")
            val failed = stringResource(R.string.pay_whatsapp_failed)
            SabbaqButton(stringResource(R.string.pay_whatsapp), style = SabbaqButtonStyle.Secondary, onClick = {
                val url = "https://wa.me/$number?text=" + URLEncoder.encode(text, "UTF-8").replace("+", "%20")
                if (runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isFailure) onMessage(failed, true)
            })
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
    "pending_exists" to stringResource(R.string.pay_err_pending),
    "reference_used" to stringResource(R.string.pay_err_used),
    "too_many" to stringResource(R.string.pay_err_too_many),
    "transfer_off" to stringResource(R.string.pay_err_off),
    "network" to stringResource(R.string.pay_err_network),
    "unknown" to stringResource(R.string.pay_err_unknown),
)

private fun copy(context: Context, text: String) {
    runCatching { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("IBAN", text)) }
}
