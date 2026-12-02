package app.sabbaq.ui.admin

import app.sabbaq.admin.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminInputs
import app.sabbaq.admin.AdminPolicy
import app.sabbaq.admin.AdminPolicyDiff
import app.sabbaq.admin.AdminRepository
import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqSectionTitle
import kotlinx.coroutines.launch

private data class PolicyErrors(
    val trialDays: String? = null,
    val price: String? = null,
    val subscriptionDays: String? = null,
    val contact: String? = null,
    val whatsapp: String? = null,
) {
    val any get() = listOf(trialDays, price, subscriptionDays, contact, whatsapp).any { it != null }
}

/**
 * «سياسة العرض»: the trial, the price in Saudi riyals (sent as whole halalas), the subscription
 * length, the purchase link and the WhatsApp number. The form only ever shows values the server
 * confirmed: it stays disabled until a policy loads, and any unconfirmed save disables it again
 * until the policy is reloaded.
 */
@Composable
internal fun AdminPolicySection(session: AdminSession, part: PolicyPart, onOpenDriver: (String) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var confirmed by remember { mutableStateOf<AdminPolicy?>(null) }
    var everLoaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var errors by remember { mutableStateOf(PolicyErrors()) }
    var trialEnabled by remember { mutableStateOf(false) }
    var trialDays by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var subscriptionDays by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var whatsapp by remember { mutableStateOf("") }

    fun invalidate(message: String) {
        confirmed = null
        notice = failure(message)
    }

    // The policy as loaded and as edited, waiting for the confirmation of what changes.
    var confirmSave by remember { mutableStateOf<Pair<AdminPolicy, AdminPolicy>?>(null) }
    fun handleFailure(error: Throwable?, fallback: String) {
        if (SupabaseClient.featureFailureOf(error) == FeatureFailure.REJECTED) {
            invalidate(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_1))
        } else {
            val text = session.failureOf(error, fallback)
            confirmed = null
            notice = text
        }
    }

    suspend fun load(announce: Boolean): Boolean {
        loading = true
        if (announce) notice = info(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_2))
        val result = AdminRepository.policy()
        loading = false
        return result.fold(
            onSuccess = { policy ->
                confirmed = policy
                everLoaded = true
                trialEnabled = policy.trialEnabled
                trialDays = policy.trialDays.toString()
                price = AdminInputs.minorToSar(policy.priceMinor)
                subscriptionDays = policy.subscriptionDays.toString()
                contact = policy.contactUrl.orEmpty()
                whatsapp = policy.whatsapp?.let { "+$it" }.orEmpty()
                errors = PolicyErrors()
                notice = if (announce) success(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_3)) else null
                true
            },
            onFailure = {
                handleFailure(it, if (SupabaseClient.featureFailureOf(it) == FeatureFailure.UNAVAILABLE)
                    app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_4) else app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_5))
                false
            },
        )
    }

    /** The offer policy and the WhatsApp number in one server operation, refused if another administrator saved since (audit 20 H-04). */
    fun savePolicy(next: AdminPolicy) {
        scope.launch {
            saving = true
            notice = info(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_6))
            val result = AdminRepository.savePolicy(next)
            saving = false
            result.fold(
                onSuccess = { if (load(announce = false)) notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_7)) },
                onFailure = { handleFailure(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_8)) },
            )
        }
    }
    confirmSave?.let { (was, next) ->
        val ar = LocaleManager.isArabic()
        AdminConfirm(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_9),
            AdminPolicyDiff.lines(was, next, ar).ifEmpty { listOf(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_10)) }.joinToString("\n"),
            app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_11), onConfirm = { confirmSave = null; savePolicy(next) }, onDismiss = { confirmSave = null }, destructive = true)
    }

    LaunchedEffect(reload, part) { if (part.loadsOfferPolicy) load(announce = true) }

    val editable = confirmed != null && !loading && !saving
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("admin-policy"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (part) {
            PolicyPart.OFFER -> Unit
            PolicyPart.REFERRALS -> { AdminReferralCard(session, onOpenDriver); AdminReferralReport(session); return@Column }
            PolicyPart.RELEASES -> { AdminReleaseCard(session); AdminVersionReportCard(session); return@Column }
            PolicyPart.PLACES -> { AdminGeocodeCard(session); AdminZonesCard(session); return@Column }
            PolicyPart.LEARNING -> { AdminLearningCard(session); AdminSamplesCard(session); return@Column }
        }
        SabbaqSectionTitle(stringResource(R.string.adm_g_policy_1), app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_12))
        if (confirmed == null) Text(if (everLoaded) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_13) else app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_14),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AdminNoticeLine(notice)
        SabbaqCard(title = stringResource(R.string.adm_g_policy_2)) {
            Text(offerPreview(trialEnabled, trialDays, price, subscriptionDays, whatsapp.isNotBlank() || contact.isNotBlank()),
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("admin-policy-preview"))
        }
        SabbaqCard(title = stringResource(R.string.adm_g_policy_3)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.adm_g_policy_4), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.adm_g_policy_5),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Switch(checked = trialEnabled, onCheckedChange = { trialEnabled = it }, enabled = editable)
                    Text(if (confirmed == null) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_15) else if (trialEnabled) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_16) else app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_17), style = MaterialTheme.typography.labelSmall)
                }
            }
            AdminField(stringResource(R.string.adm_g_policy_6), trialDays, { trialDays = it; errors = errors.copy(trialDays = null) }, enabled = editable,
                maxLength = 3, keyboard = KeyboardType.Number, hint = stringResource(R.string.adm_g_policy_7), error = errors.trialDays)
        }
        SabbaqCard(title = stringResource(R.string.adm_g_policy_8),
            subtitle = stringResource(R.string.adm_g_policy_9)) {
            AdminField(stringResource(R.string.adm_g_policy_10), price, { price = it; errors = errors.copy(price = null) }, enabled = editable,
                maxLength = 12, keyboard = KeyboardType.Decimal, ltr = true, error = errors.price,
                hint = stringResource(R.string.adm_g_policy_11))
            AdminField(stringResource(R.string.adm_g_policy_12), subscriptionDays, { subscriptionDays = it; errors = errors.copy(subscriptionDays = null) }, enabled = editable,
                maxLength = 3, keyboard = KeyboardType.Number, error = errors.subscriptionDays,
                hint = stringResource(R.string.adm_g_policy_13))
        }
        SabbaqCard(title = stringResource(R.string.adm_g_policy_14),
            subtitle = stringResource(R.string.adm_g_policy_15)) {
            AdminField(stringResource(R.string.adm_g_policy_16), contact, { contact = it; errors = errors.copy(contact = null) }, enabled = editable,
                maxLength = 2048, keyboard = KeyboardType.Uri, ltr = true, error = errors.contact,
                hint = stringResource(R.string.adm_g_policy_17))
            AdminField(stringResource(R.string.adm_g_policy_18), whatsapp, { whatsapp = it; errors = errors.copy(whatsapp = null) }, enabled = editable,
                maxLength = 20, keyboard = KeyboardType.Phone, ltr = true, error = errors.whatsapp,
                hint = stringResource(R.string.adm_g_policy_19))
        }
        SabbaqCard {
            Text(confirmed?.let { app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_18, (formatFull(it.updatedAt)).toString()) } ?: "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SabbaqButton(stringResource(R.string.adm_g_policy_20), enabled = editable, busy = saving, busyText = stringResource(R.string.adm_g_policy_21), modifier = Modifier.testTag("admin-policy-save"), onClick = {
                val base = confirmed
                if (base == null) {
                    invalidate(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_19))
                    return@SabbaqButton
                }
                val parsedTrial = AdminInputs.boundedInt(trialDays, 1, 365)
                val parsedPrice = AdminInputs.sarToMinor(price)
                val parsedDays = AdminInputs.boundedInt(subscriptionDays, 1, 365)
                val cleanContact = contact.trim()
                val parsedWhatsapp = AdminInputs.whatsapp(whatsapp)
                errors = PolicyErrors(
                    trialDays = if (parsedTrial == null) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_20) else null,
                    price = if (parsedPrice == null) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_21) else null,
                    subscriptionDays = if (parsedDays == null) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_22) else null,
                    contact = if (cleanContact.isNotEmpty() && !AdminInputs.isHttpsContact(cleanContact)) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_23) else null,
                    whatsapp = if (parsedWhatsapp is AdminInputs.Whatsapp.Invalid) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_24) else null,
                )
                if (errors.any || parsedTrial == null || parsedPrice == null || parsedDays == null) {
                    notice = failure(app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_25))
                    return@SabbaqButton
                }
                val next = base.copy(
                    trialEnabled = trialEnabled, trialDays = parsedTrial, priceMinor = parsedPrice, subscriptionDays = parsedDays,
                    contactUrl = cleanContact.ifEmpty { null }, whatsapp = (parsedWhatsapp as? AdminInputs.Whatsapp.Valid)?.digits,
                )
                // Every driver's offer changes: what changes is said and confirmed first (audit 20 H-04).
                confirmSave = base to next
            })
            SabbaqButton(stringResource(R.string.adm_g_policy_22), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !loading && !saving,
                busy = loading, busyText = stringResource(R.string.adm_g_policy_23))
        }
    }
}

/** The settings subjects this section shows, one view each. */
internal enum class PolicyPart {
    OFFER, REFERRALS, RELEASES, PLACES, LEARNING;

    /** Only the offer part shows the offer policy: the others loaded it (and said so) for nothing. */
    val loadsOfferPolicy: Boolean get() = this == OFFER
}

/** One sentence of the offer as typed, so the administrator sees the result before saving. */
internal fun offerPreview(trialOn: Boolean, trialDays: String, price: String, days: String, hasChannel: Boolean): String {
    val ar = LocaleManager.isArabic()
    fun span(raw: String) = raw.trim().toIntOrNull()?.let { app.sabbaq.ui.ArabicCount.days(it) } ?: raw
    val trial = if (trialOn && trialDays.isNotBlank()) (if (ar) "تجربة مجانية لمدة ${span(trialDays)}، ثم " else "$trialDays-day free trial, then ") else ""
    val plan = if (price.isNotBlank() && days.isNotBlank()) app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_26, (price).toString(), (span(days)).toString())
        else app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_27)
    val channel = if (hasChannel) "" else app.sabbaq.admin.AdminText.get(R.string.adm_t_policy_28)
    return trial + plan + channel
}
