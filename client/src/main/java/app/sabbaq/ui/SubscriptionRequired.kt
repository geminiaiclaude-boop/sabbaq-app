package app.sabbaq.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.network.LicenseState
import app.sabbaq.network.SubscriptionSnapshot
import app.sabbaq.network.SupabaseClient
import app.sabbaq.payments.Payments
import app.sabbaq.ui.theme.LocalSabbaqBrand
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Which of the three situations the page explains; pure, so the wording follows the server's state. */
internal enum class AccessGap {
    /** A trial or subscription existed and has ended. */
    ENDED,
    /** No trial or subscription yet (a new account). */
    NEVER,
    /**
     * The account's status is «pending» (Gemini 279 #261): the server answers it before any trial or payment (0156), so
     * it was told «no subscription yet» even with one. It waits for the administration, a transfer or a code.
     */
    PENDING,
    /** Suspended or rejected by the administration: no payment is offered. */
    CLOSED;

    /** No access was ever opened on this account: the ways to subscribe, not to renew. */
    val firstAccess: Boolean get() = this == NEVER || this == PENDING

    companion object {
        fun of(state: LicenseState?): AccessGap = when (state) {
            LicenseState.BANNED, LicenseState.REJECTED -> CLOSED
            LicenseState.EXPIRED, LicenseState.ACTIVE, LicenseState.TRIAL -> ENDED
            LicenseState.PENDING -> PENDING
            else -> NEVER
        }

        /**
         * A free trial the server still offers this account. Signing in starts it by itself, but an
         * account already signed in never passed through that step and stayed on this page without it.
         */
        fun trialWaiting(eligible: Boolean?, enabled: Boolean?, days: Int?): Boolean =
            eligible == true && enabled == true && (days ?: 0) > 0

        /**
         * Why an account that never had access has none (owner, 2026-11-10): a new account on a phone whose free trial
         * was already used was told to «renew» as if it had been subscribed. [TRIAL_USED] says the trial was spent on
         * this phone or account, [TRIAL_OFF] that the administration offers no trial now, [NONE] simply no subscription yet.
         */
        fun neverReason(eligible: Boolean?, enabled: Boolean?): NeverReason = when {
            enabled == false -> NeverReason.TRIAL_OFF
            eligible == false -> NeverReason.TRIAL_USED
            else -> NeverReason.NONE
        }

        /** When access ended, if the server said: the paid end, else the trial end, else the lease end. */
        fun endedAt(snapshot: SubscriptionSnapshot?): Instant? =
            snapshot?.proUntil ?: snapshot?.trialUntil ?: snapshot?.validUntil
    }
}

internal enum class NeverReason { TRIAL_USED, TRIAL_OFF, NONE }

/**
 * The work page without access (the reference app's SubscriptionExpiredScreen, made explicit for
 * the driver): what happened and when, what it means (the engine is stopped, every setting is kept),
 * and the ways back — the plans and bank transfer, an activation code, or WhatsApp — with a request
 * already under review shown instead of asking again. A suspended or rejected account is told to
 * contact the administration and offered no payment. The page asks the server every minute, so an
 * approval or extension opens the app again by itself.
 */
@Composable
internal fun SubscriptionRequiredPage(snapshot: SubscriptionSnapshot?, onOpenAccount: () -> Unit, onOpenSupport: () -> Unit = {},
                                      /** After each check of the server: the screen above reads the access again and opens (audit A5-02). */
                                      onAccessChecked: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gap = AccessGap.of(snapshot?.state)
    val missing = stringResource(R.string.pay_whatsapp_missing)
    val failed = stringResource(R.string.pay_whatsapp_failed)
    val waText = stringResource(R.string.pay_whatsapp_renew_message, SupabaseClient.accountLabel() ?: "—")
    var offer by remember { mutableStateOf<Payments.Offer?>(null) }
    var startingTrial by remember { mutableStateOf(false) }
    // The licence asked every minute while the page is on screen, not in the background (audit A5-11).
    var trialTried by remember { mutableStateOf(false) }
    WhileOnScreen {
        while (true) {
            runCatching { SupabaseClient.revalidateLicense() }
            val latest = SupabaseClient.subscriptionSnapshot()
            if (!trialTried && AccessGap.trialWaiting(latest?.trialEligible, latest?.trialEnabled, latest?.trialDays)) {
                startingTrial = true
                val started = runCatching { SupabaseClient.startTrial() }.getOrElse { Result.failure(it) }
                // Only the server's answer settles it; a failed request is tried again at the next minute.
                trialTried = TrialRetry.settled(started)
                if (started.getOrNull() == true) {
                    if (SupabaseClient.hasValidLicense()) Celebrations.accessGranted(SupabaseClient.subscriptionSnapshot())
                }
                startingTrial = false
            }
            // The page that holds this one reads the new state now: it was read only on resume, so an approval or a trial
            // that started left the driver on this page until the app was reopened.
            onAccessChecked()
            Payments.offer().getOrNull()?.let { offer = it }
            delay(60_000)
        }
    }
    val whatsapp = offer?.validWhatsapp
    val pending = offer?.pending
    // One chat at a time (audit 04 4.16: quick taps opened WhatsApp several times).
    var openingWhatsapp by remember { mutableStateOf(false) }
    val openWhatsapp: () -> Unit = openWhatsapp@{
        if (openingWhatsapp) return@openWhatsapp
        openingWhatsapp = true
        scope.launch {
            try {
            val number = SupportContact.pick(whatsapp, null) ?: SupportContact.whatsapp()
            if (number == null) { toast(context, missing); return@launch }
            val url = "https://wa.me/$number?text=" + java.net.URLEncoder.encode(waText, "UTF-8").replace("+", "%20")
            if (runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }.isFailure) {
                toast(context, failed)
            }
            } finally {
                openingWhatsapp = false
            }
        }
    }

    Column(Modifier.fillMaxWidth().testTag("subscription-required"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. What happened, and when.
        SabbaqHeroSurface(scene = false) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(LocalSabbaqBrand.current.signature), contentAlignment = Alignment.Center) {
                    Icon(when (gap) { AccessGap.CLOSED -> Icons.Outlined.Block; AccessGap.ENDED -> Icons.Outlined.HourglassEmpty; AccessGap.NEVER, AccessGap.PENDING -> Icons.Outlined.Key },
                        contentDescription = null, tint = LocalSabbaqBrand.current.onSignature, modifier = Modifier.size(30.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(when (gap) { AccessGap.CLOSED -> R.string.pay_closed_title; AccessGap.ENDED -> R.string.pay_expired_title; AccessGap.NEVER -> R.string.pay_required_title
                        AccessGap.PENDING -> R.string.pay_account_pending_title }),
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                    val ended = AccessGap.endedAt(snapshot)
                    // Formatted once per date and language, not on every composition (audit 04 7.4).
                    val endedText = remember(ended, app.sabbaq.LocaleManager.isArabic()) {
                        ended?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofPattern("d MMMM yyyy", sabbaqDateLocale()))
                    }
                    if (gap == AccessGap.ENDED && endedText != null) {
                        Text(stringResource(R.string.pay_gap_ended_on, endedText),
                            style = MaterialTheme.typography.bodyMedium, color = LocalSabbaqBrand.current.onHeroMuted)
                    }
                }
            }
            Text(stringResource(when (gap) {
                AccessGap.CLOSED -> R.string.pay_closed_body
                AccessGap.ENDED -> R.string.pay_gap_lead
                AccessGap.PENDING -> R.string.pay_account_pending_lead
                AccessGap.NEVER -> when (AccessGap.neverReason(snapshot?.trialEligible, snapshot?.trialEnabled)) {
                    NeverReason.TRIAL_USED -> R.string.pay_never_trial_used
                    NeverReason.TRIAL_OFF -> R.string.pay_never_trial_off
                    NeverReason.NONE -> R.string.pay_never_lead
                }
            }), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("subscription-required-lead"))
            if (startingTrial) Text(stringResource(R.string.pay_trial_starting), style = MaterialTheme.typography.bodyMedium,
                color = LocalSabbaqBrand.current.onHeroMuted, modifier = Modifier.testTag("subscription-trial-starting"))
        }

        // What Sabbaq did for the driver, from this phone's numbers (audit 33-18), before what renewing brings back.
        if (gap == AccessGap.ENDED) ValueBackedRenewalCard()

        // 2. What it means for the driver.
        SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.pay_gap_means_title)) {
            GapLine(Icons.Outlined.PauseCircle, stringResource(R.string.pay_gap_engine_t),
                stringResource(if (gap.firstAccess) R.string.pay_never_engine_b else R.string.pay_gap_engine_b))
            if (gap != AccessGap.CLOSED) {
                GapLine(Icons.Outlined.TaskAlt, stringResource(R.string.pay_gap_kept_t), stringResource(R.string.pay_gap_kept_b))
                GapLine(Icons.Outlined.Bolt, stringResource(R.string.pay_gap_back_t), stringResource(R.string.pay_gap_back_b))
            } else {
                GapLine(Icons.Outlined.Chat, stringResource(R.string.pay_gap_closed_t), stringResource(R.string.pay_gap_closed_b))
            }
        }

        if (gap == AccessGap.CLOSED) {
            SabbaqButton(stringResource(R.string.pay_contact_admin), onClick = openWhatsapp, modifier = Modifier.fillMaxWidth())
            // The support chat stays open to a blocked account on purpose (0048): a second way that needs no number.
            SabbaqButton(stringResource(R.string.pay_message_support), onClick = onOpenSupport, style = SabbaqButtonStyle.Secondary,
                modifier = Modifier.fillMaxWidth().testTag("subscription-closed-support"))
            CheckingNote()
            return@Column
        }

        // 3. A transfer already sent: say so instead of asking again.
        if (pending != null) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Schedule, contentDescription = null)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.pay_gap_pending_t), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.pay_gap_pending_b, pending.reference), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // 4. How to come back, in order.
        SabbaqCard(title = stringResource(if (gap.firstAccess) R.string.pay_never_how_title else R.string.pay_gap_how_title)) {
            GapStep(1, stringResource(if (gap.firstAccess) R.string.pay_never_step1 else R.string.pay_gap_step1))
            GapStep(2, stringResource(R.string.pay_gap_step2))
            GapStep(3, stringResource(R.string.pay_gap_step3))
            SabbaqButton(stringResource(if (gap.firstAccess) R.string.ac_subscribe_now else R.string.pay_renew), onClick = onOpenAccount, modifier = Modifier.fillMaxWidth().testTag("expired-renew"))
            SabbaqButton(stringResource(if (gap.firstAccess) R.string.pay_whatsapp_subscribe else R.string.pay_whatsapp_renew), style = SabbaqButtonStyle.Secondary, onClick = openWhatsapp, modifier = Modifier.fillMaxWidth(),
                enabled = !openingWhatsapp)
            SabbaqButton(stringResource(R.string.pay_gap_have_code), style = SabbaqButtonStyle.Secondary, icon = Icons.Outlined.Key, onClick = onOpenAccount,
                modifier = Modifier.fillMaxWidth())
        }
        CheckingNote()
    }
}

@Composable
private fun GapLine(icon: ImageVector, title: String, body: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun GapStep(number: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Text(number.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimary)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun CheckingNote() {
    Text(stringResource(R.string.pay_gap_checking), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp))
}

private fun toast(context: android.content.Context, text: String) {
    runCatching { android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show() }
}
