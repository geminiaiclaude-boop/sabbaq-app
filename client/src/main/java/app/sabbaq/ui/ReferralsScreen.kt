package app.sabbaq.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.network.ReferralSummary
import app.sabbaq.network.ReferredDriver
import app.sabbaq.network.SupabaseClient
import java.net.URLEncoder
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/** Optional invite code on the sign-in screen; it is attached right after the account exists. */
/**
 * «الإحالات والمكافآت»: the driver's own code with copy and WhatsApp share, the totals, entering
 * a colleague's code while allowed, and the drivers who used the code with their state.
 */
@Composable
internal fun ReferralsPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf<ReferralSummary?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var claimCode by rememberSaveable { mutableStateOf("") }
    var claiming by remember { mutableStateOf(false) }
    val outcomeText = claimOutcomeText(Settings.referralClaimOutcome)

    LaunchedEffect(reload) {
        failed = false
        SupabaseClient.myReferrals().fold({ summary = it }, { failed = true })
        if (Settings.referralClaimOutcome != null) { message = outcomeText; Settings.referralClaimOutcome = null }
    }

    SabbaqSectionTitle(title = stringResource(R.string.ref_title), subtitle = stringResource(R.string.ref_subtitle))
    val s = summary
    if (s == null) {
        SabbaqCard {
            Text(stringResource(if (failed) R.string.ref_load_failed else R.string.ref_loading), style = MaterialTheme.typography.bodyMedium)
            if (failed) TextButton(onClick = { reload++ }) { Text(stringResource(R.string.ref_retry)) }
        }
        return
    }
    message?.let { SabbaqCard { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("ref-message")) } }
    if (!s.enabled) SabbaqCard { Text(stringResource(R.string.ref_paused), style = MaterialTheme.typography.bodyMedium) }

    SabbaqCard(title = stringResource(R.string.ref_my_code)) {
        Text(s.myCode, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("ref-my-code"))
        Text(stringResource(R.string.ref_how, s.rewardDays), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SabbaqButton(stringResource(R.string.ref_copy), onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("code", s.myCode))
                message = context.getString(R.string.ref_copied)
            }, style = SabbaqButtonStyle.Secondary, modifier = Modifier.weight(1f).testTag("ref-copy"))
            SabbaqButton(stringResource(R.string.ref_share), onClick = {
                openWhatsApp(context, null, shareText(context, s))
            }, modifier = Modifier.weight(1f).testTag("ref-share"))
        }
        // The same message through any app the phone offers (Telegram, SMS, …), not only WhatsApp.
        SabbaqButton(stringResource(R.string.ref_share_app), onClick = {
            shareApp(context, shareText(context, s))
        }, style = SabbaqButtonStyle.Secondary, modifier = Modifier.fillMaxWidth().testTag("ref-share-app"))
    }

    // Information cards take the lighter supporting strip; the code and the claim stay navy (owner, 2026-11-10).
    // The renewals reward (0153, audit 31-18): units toward the next 30 days.
    var renewals by remember { mutableStateOf<Triple<Int, Int, Int>?>(null) }
    LaunchedEffect(reload) {
        renewals = app.sabbaq.network.SupabaseClient.rpcRaw("my_referral_renewals").getOrNull()?.let { body ->
            runCatching {
                val o = kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject
                fun i(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0
                Triple(i("units"), i("per_award").coerceAtLeast(1), i("awards"))
            }.getOrNull()
        }
    }
    renewals?.let { (units, per, awards) ->
        SabbaqCard(title = stringResource(R.string.ref_renew_title), subtitle = stringResource(R.string.ref_renew_sub, per)) {
            val into = units % per
            androidx.compose.material3.LinearProgressIndicator(progress = { into.toFloat() / per }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.ref_renew_progress, into, per, awards), style = MaterialTheme.typography.bodyMedium)
        }
    }
    SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.ref_stats)) {
        Text(stringResource(R.string.ref_stats_line, s.invited, s.rewarded, s.daysEarned), style = MaterialTheme.typography.bodyMedium)
    }

    if (s.canClaim) {
        SabbaqCard(title = stringResource(R.string.ref_enter_title)) {
            Text(stringResource(R.string.ref_enter_sub, s.claimWindowDays), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = claimCode, onValueChange = { claimCode = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' }.take(20) },
                singleLine = true, label = { Text(stringResource(R.string.ref_code)) }, modifier = Modifier.fillMaxWidth().testTag("ref-claim-code"))
            Text(stringResource(R.string.ref_enter_privacy), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SabbaqButton(stringResource(R.string.ref_enter_action), busy = claiming, enabled = claimCode.length >= 4 && !claiming,
                modifier = Modifier.testTag("ref-claim"), onClick = {
                    // Set before the call and cleared whatever it does (audit A5-13).
                    if (claiming) return@SabbaqButton
                    claiming = true
                    scope.launch {
                        try {
                            SupabaseClient.claimReferralCode(claimCode).fold(
                                { message = claimOutcomeTextFor(context, if (it.ok) "ok" else it.reason); if (it.ok) reload++ },
                                { message = context.getString(R.string.ref_load_failed) })
                        } finally { claiming = false }
                    }
                })
        }
    } else if (s.alreadyClaimed) {
        SabbaqCard { Text(stringResource(R.string.ref_already_linked), style = MaterialTheme.typography.bodyMedium) }
    }

    SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.ref_list_title), subtitle = stringResource(R.string.ref_list_sub)) {
        if (s.referrals.isEmpty()) Text(stringResource(R.string.ref_list_empty), style = MaterialTheme.typography.bodySmall)
        s.referrals.forEachIndexed { i, r -> ReferredRow(r, i) }
    }
}

@Composable
private fun ReferredRow(r: ReferredDriver, index: Int) {
    val context = LocalContext.current
    val date = remember(r.claimedAt) { r.claimedAt?.let { DateTimeFormatter.ofPattern("yyyy/MM/dd").withZone(ZoneId.systemDefault()).format(it) }.orEmpty() }
    Column(Modifier.fillMaxWidth().testTag("ref-row-$index"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.name.ifBlank { "—" }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val (label, color) = when {
            r.status == "rejected_fraud" -> stringResource(R.string.ref_state_rejected) to MaterialTheme.colorScheme.error
            r.subscription == "awaiting_first_payment" -> stringResource(R.string.ref_state_waiting) to MaterialTheme.colorScheme.tertiary
            r.subscription == "active" -> stringResource(R.string.ref_state_active, r.rewardDays) to MaterialTheme.colorScheme.primary
            else -> stringResource(R.string.ref_state_expired) to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Text(label, style = MaterialTheme.typography.bodySmall, color = color)
        if (r.phone != null && r.status != "rejected_fraud" && r.subscription != "active") {
            TextButton(onClick = {
                openWhatsApp(context, r.phone, context.getString(
                    if (r.subscription == "expired") R.string.ref_remind_text else R.string.ref_encourage_text, r.name))
            }, modifier = Modifier.testTag("ref-whatsapp-$index")) {
                Text(stringResource(if (r.subscription == "expired") R.string.ref_remind else R.string.ref_encourage))
            }
        }
    }
}

/**
 * The download link, with the driver's invite code only while referrals reward it: a paused programme must not promise
 * the colleague days that will not come.
 */
private fun shareText(context: Context, s: ReferralSummary): String =
    if (s.enabled) context.getString(R.string.ref_share_text, s.myCode) else context.getString(R.string.ref_share_text_plain)

/** The system share sheet with [text] (the download link, and the driver's invite code while referrals are on). */
private fun shareApp(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching {
        context.startActivity(Intent.createChooser(send, context.getString(R.string.ref_share_app_chooser)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { PublicLinks.cannotOpen(context) }
}

/** WhatsApp chat with [phone] (or the share picker inside WhatsApp when null) with [text]. */
private fun openWhatsApp(context: Context, phone: String?, text: String) {
    // ASCII digits only (audit 04 5.10): isDigit kept Arabic-Indic ones, which wa.me does not read.
    val digits = phone?.filter { it in '0'..'9' }.orEmpty()
    val url = "https://wa.me/$digits?text=" + URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { PublicLinks.cannotOpen(context) }
}

@Composable
private fun claimOutcomeText(code: String?): String? = code?.let { claimOutcomeTextFor(LocalContext.current, it) }

internal fun claimOutcomeTextFor(context: Context, code: String?): String = context.getString(when (code) {
    "ok" -> R.string.ref_claim_ok
    "referrals_paused" -> R.string.ref_claim_paused
    "self_referral" -> R.string.ref_claim_self
    "same_device" -> R.string.ref_claim_device
    "already_claimed" -> R.string.ref_claim_already
    "claim_window_expired" -> R.string.ref_claim_window
    "already_paid" -> R.string.ref_claim_paid
    // Wrong codes count like wrong activation codes (0126).
    "too_many_attempts" -> R.string.ref_claim_too_many
    else -> R.string.ref_claim_invalid
})
