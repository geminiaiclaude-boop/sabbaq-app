package app.sabbaq.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.sabbaq.R
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.saveable.rememberSaveable
import app.sabbaq.Settings
import app.sabbaq.network.DeviceTransferLimitException
import app.sabbaq.network.LicenseState
import app.sabbaq.network.LicenseStateException
import app.sabbaq.network.PublicOffer
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.KeeperService
import app.sabbaq.ui.theme.LocalSabbaqBrand
import app.sabbaq.ui.theme.SabbaqDepthContent
import app.sabbaq.ui.theme.sabbaqEntrance
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.HorizontalDivider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AuthBrandHero() {
    val brand = LocalSabbaqBrand.current
    SabbaqHeroSurface(Modifier.sabbaqEntrance(0)) {
        SabbaqBrand(onHero = true)
        Text(
            text = stringResource(R.string.login_hero_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = brand.onHeroMuted,
        )
    }
}

/** Reminds the driver what they chose on the previous page, and what happens after signing in. */
@Composable
internal fun AccessIntentBanner(intent: AccessIntent, offer: PublicOffer?) {
    val text = when (intent) {
        AccessIntent.Trial -> offer?.takeIf { it.trialEnabled && it.trialDays > 0 }
            ?.let { stringResource(R.string.login_intent_trial_days, pluralStringResource(R.plurals.days_count, it.trialDays, it.trialDays)) }
            ?: stringResource(R.string.login_intent_trial)
        AccessIntent.Subscribe -> stringResource(R.string.login_intent_subscribe)
        else -> null
    } ?: return
    SabbaqMessage(text, tone = SabbaqTone.Info)
}

@Composable
private fun OrDivider() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(stringResource(R.string.login_or), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun AuthenticationCard(
    title: String,
    phone: String,
    stage: PhoneStage,
    name: String,
    phoneError: String?,
    nameError: String?,
    serverError: String?,
    onUpdate: (() -> Unit)?,
    infoMessage: String?,
    isBusy: Boolean,
    googleBusy: Boolean,
    journey: AuthJourney,
    phoneFocus: FocusRequester,
    nameFocus: FocusRequester,
    password: String,
    passwordError: String?,
    resetCode: String,
    resetError: Boolean,
    forgot: Boolean,
    onPasswordChange: (String) -> Unit,
    onResetChange: (String) -> Unit,
    onForgot: () -> Unit,
    onPhoneChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onGoogle: () -> Unit,
    onContinue: () -> Unit,
    onEnter: () -> Unit,
    onOtherNumber: () -> Unit,
) {
    SabbaqCard(
        title = title,
        subtitle = stringResource(R.string.login_card_subtitle)) {
        SabbaqButton(
            text = stringResource(R.string.login_continue_google),
            onClick = onGoogle,
            busy = googleBusy,
            busyText = authProgressLabel(journey),
            enabled = !isBusy,
        )
        OrDivider()
        SabbaqSectionTitle(
            title = when (stage) {
                PhoneStage.Enter -> stringResource(R.string.login_mobile)
                PhoneStage.SignIn -> stringResource(R.string.login_phone_signin_title)
                PhoneStage.SignUp -> stringResource(R.string.login_phone_signup_title)
            },
            subtitle = when (stage) {
                PhoneStage.Enter -> stringResource(R.string.login_phone_prompt)
                PhoneStage.SignIn -> stringResource(R.string.login_phone_signin_body)
                PhoneStage.SignUp -> stringResource(R.string.login_phone_signup_body)
            }
        )
        OutlinedTextField(
            value = phone,
            onValueChange = onPhoneChange,
            enabled = !isBusy,
            singleLine = true,
            label = { Text(stringResource(R.string.login_mobile)) },
            placeholder = { Text(stringResource(R.string.login_phone_placeholder)) },
            leadingIcon = { Icon(Icons.Outlined.Phone, contentDescription = null) },
            isError = phoneError != null,
            supportingText = phoneError?.let { { Text(it) } },
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone,
                imeAction = if (stage == PhoneStage.SignUp) ImeAction.Next else ImeAction.Done),
            keyboardActions = KeyboardActions(
                onNext = { nameFocus.requestFocus() },
                onDone = { if (stage == PhoneStage.Enter) onContinue() else onEnter() }
            ),
            modifier = Modifier.fillMaxWidth().focusRequester(phoneFocus)
        )
        if (stage == PhoneStage.SignUp) {
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                enabled = !isBusy,
                singleLine = true,
                label = { Text(stringResource(R.string.login_phone_name)) },
                isError = nameError != null,
                supportingText = nameError?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onEnter() }),
                modifier = Modifier.fillMaxWidth().focusRequester(nameFocus)
            )
        }

        if (stage != PhoneStage.Enter) {
            if (forgot) {
                OutlinedTextField(
                    value = resetCode,
                    onValueChange = onResetChange,
                    enabled = !isBusy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.login_phone_reset_label)) },
                    isError = resetError,
                    supportingText = { Text(stringResource(R.string.login_phone_reset_hint)) },
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            var shown by remember { mutableStateOf(false) }
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                enabled = !isBusy,
                singleLine = true,
                label = { Text(stringResource(if (forgot) R.string.login_phone_new_password else R.string.login_phone_password)) },
                leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null) },
                trailingIcon = {
                    TextButton(onClick = { shown = !shown }) {
                        Text(stringResource(if (shown) R.string.login_phone_password_hide else R.string.login_phone_password_show))
                    }
                },
                visualTransformation = if (shown) androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                isError = passwordError != null,
                supportingText = { Text(passwordError ?: stringResource(R.string.login_phone_password_hint)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onEnter() }),
                modifier = Modifier.fillMaxWidth()
            )
            if (stage == PhoneStage.SignIn) {
                TextButton(onClick = onForgot, enabled = !isBusy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (forgot) R.string.login_phone_remembered else R.string.login_phone_forgot))
                }
            }
        }

        SabbaqAnimatedMessage(infoMessage, SabbaqTone.Success)
        SabbaqAnimatedMessage(serverError, SabbaqTone.Error)
        if (onUpdate != null) {
            Button(onClick = onUpdate, enabled = !isBusy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.login_update_now))
            }
        }

        when (stage) {
            PhoneStage.Enter -> SabbaqButton(
                text = stringResource(R.string.login_phone_continue),
                onClick = onContinue,
                enabled = !isBusy,
                busy = isBusy && !googleBusy,
                busyText = stringResource(R.string.login_phone_checking),
                style = SabbaqButtonStyle.Secondary,
            )
            else -> {
                SabbaqButton(
                    text = if (stage == PhoneStage.SignIn) stringResource(R.string.login_phone_signin) else stringResource(R.string.login_phone_signup),
                    onClick = onEnter,
                    enabled = !isBusy,
                    busy = isBusy && !googleBusy,
                    busyText = stringResource(R.string.login_phone_signing_in),
                )
                SabbaqButton(
                    text = stringResource(R.string.login_phone_other_number),
                    onClick = onOtherNumber,
                    enabled = !isBusy,
                    style = SabbaqButtonStyle.Text,
                    icon = Icons.Outlined.Autorenew,
                )
            }
        }
    }
}

/**
 * Shown instead of a dead-end error when the account is bound to another device: the
 * driver just proved who they are, so they may move it here (server-limited).
 */
@Composable
internal fun DeviceTransferCard(
    busy: Boolean,
    error: String?,
    supportUrl: String?,
    onTransfer: () -> Unit,
    onOpenSupport: (String) -> Unit,
    onCancel: () -> Unit,
) {
    SabbaqCard(
        title = stringResource(R.string.login_transfer_title),
        subtitle = stringResource(R.string.login_transfer_subtitle),
    ) {
        Text(
            stringResource(R.string.login_transfer_body),
            style = MaterialTheme.typography.bodyMedium,
        )
        SabbaqAnimatedMessage(error, SabbaqTone.Error)
        if (supportUrl != null) {
            SabbaqButton(stringResource(R.string.login_transfer_whatsapp), onClick = { onOpenSupport(supportUrl) },
                icon = Icons.AutoMirrored.Outlined.Chat)
        } else {
            SabbaqButton(
                text = stringResource(R.string.login_transfer_here),
                onClick = onTransfer,
                busy = busy,
                busyText = stringResource(R.string.login_transfer_busy),
                icon = Icons.Outlined.PhonelinkSetup,
            )
        }
        TextButton(onClick = onCancel, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.login_signout_return))
        }
    }
}

@Composable
internal fun PendingAccessCard(
    isBusy: Boolean,
    journey: AuthJourney,
    offer: PublicOffer?,
    loadingOffer: Boolean,
    offerError: String?,
    actionError: String?,
    activationCode: String,
    activationCodeError: String?,
    showTrial: Boolean,
    intent: AccessIntent,
    onRetryOffer: () -> Unit,
    onStartTrial: () -> Unit,
    onActivationCodeChange: (String) -> Unit,
    onActivateCode: () -> Unit,
    onPaidAccess: () -> Unit,
    onOpenPurchaseContact: (String) -> Unit,
    onCancel: () -> Unit
) {
    // Every way in is one tap away; the first page's choice only decides which tab opens first.
    val tabs = AccessTab.entries.toList()
    var tab by rememberSaveable { mutableStateOf(intent.toTab().takeIf { it in tabs } ?: tabs.first()) }
    SabbaqCard(
        title = stringResource(R.string.login_start_title),
        subtitle = stringResource(R.string.login_start_subtitle)) {
        if (tabs.size > 1) SabbaqTabs(tabs = tabs, selected = tab, onSelect = { tab = it })
        offerError?.let {
            SabbaqMessage(message = it, isError = true)
            TextButton(
                onClick = onRetryOffer,
                enabled = !isBusy && !loadingOffer,
                modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.login_retry)) }
        }

        when (tab) {
            AccessTab.Trial -> when {
                loadingOffer -> SabbaqStatusPill(text = stringResource(R.string.login_trial_preparing), ready = false)
                showTrial -> {
                    SabbaqSectionTitle(
                        title = stringResource(R.string.login_trial_card_title),
                        subtitle = stringResource(R.string.login_trial_card_subtitle, pluralStringResource(R.plurals.days_count, offer?.trialDays ?: 0, offer?.trialDays ?: 0))
                    )
                    SabbaqButton(
                        text = stringResource(R.string.login_start_trial),
                        onClick = onStartTrial,
                        enabled = !isBusy,
                        busy = journey == AuthJourney.StartingTrial,
                        busyText = stringResource(R.string.login_confirming_trial),
                    )
                    actionError?.let { SabbaqMessage(message = it, isError = true) }
                }
                else -> {
                    // Never a silent dead end: say why, and offer the next step.
                    SabbaqMessage(
                        if (offer?.trialEnabled == false) stringResource(R.string.login_trial_unavailable)
                        else stringResource(R.string.login_trial_used)
                    )
                    SabbaqButton(stringResource(R.string.login_show_subscription), onClick = { tab = AccessTab.Subscribe }, style = SabbaqButtonStyle.Secondary)
                }
            }
            AccessTab.Subscribe -> {
                var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
                TransferPaymentCard(
                    accountLabel = SupabaseClient.accountLabel(),
                    expired = false,
                    onMessage = { text, isError -> message = text?.let { it to isError } },
                    onApproved = onPaidAccess,
                    fallback = {
                        DirectAccessOptions(
                            offer = offer,
                            isBusy = isBusy,
                            journey = journey,
                            activationCode = activationCode,
                            activationCodeError = activationCodeError,
                            actionError = actionError,
                            onActivationCodeChange = onActivationCodeChange,
                            onActivateCode = onActivateCode,
                            onOpenPurchaseContact = onOpenPurchaseContact
                        )
                    },
                )
                message?.let { (text, isError) -> SabbaqMessage(message = text, isError = isError) }
                actionError?.let { SabbaqMessage(message = it, isError = true) }
            }
            AccessTab.Code -> {
                SabbaqSectionTitle(
                    title = stringResource(R.string.login_code_title),
                    subtitle = stringResource(R.string.login_code_subtitle)
                )
                ActivationCodeField(
                    value = activationCode,
                    onValueChange = onActivationCodeChange,
                    enabled = !isBusy,
                    error = activationCodeError,
                    onDone = onActivateCode,
                )
                SabbaqAnimatedMessage(actionError, SabbaqTone.Error)
                SabbaqButton(
                    text = stringResource(R.string.login_activate),
                    onClick = onActivateCode,
                    enabled = !isBusy,
                    busy = journey == AuthJourney.ActivatingCode,
                    busyText = stringResource(R.string.login_verifying),
                )
            }
        }

        TextButton(
            onClick = onCancel,
            enabled = !isBusy,
            modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)
        ) { Text(stringResource(R.string.login_other_account)) }
    }
}

@Composable
private fun DirectAccessOptions(
    offer: PublicOffer?,
    isBusy: Boolean,
    journey: AuthJourney,
    activationCode: String,
    activationCodeError: String?,
    actionError: String?,
    onActivationCodeChange: (String) -> Unit,
    onActivateCode: () -> Unit,
    onOpenPurchaseContact: (String) -> Unit
) {
    SabbaqSectionTitle(
        title = stringResource(R.string.login_subscription_title),
        subtitle = offer?.let {
            stringResource(R.string.login_subscription_price, formatOfferPrice(it.priceMinor, it.currency, stringResource(R.string.currency_sar)), pluralStringResource(R.plurals.days_count, it.subscriptionDays, it.subscriptionDays))
        } ?: stringResource(R.string.login_subscription_no_price)
    )
    PurchaseSteps(offer = offer, enabled = !isBusy, onOpenPurchase = onOpenPurchaseContact)
    ActivationCodeField(
        value = activationCode,
        onValueChange = onActivationCodeChange,
        enabled = !isBusy,
        error = activationCodeError,
        onDone = onActivateCode,
    )
    SabbaqAnimatedMessage(actionError, SabbaqTone.Error)
    SabbaqButton(
        text = stringResource(R.string.login_activate),
        onClick = onActivateCode,
        enabled = !isBusy,
        busy = journey == AuthJourney.ActivatingCode,
        busyText = stringResource(R.string.login_verifying),
    )
}

internal fun canStartTrial(snapshot: app.sabbaq.network.SubscriptionSnapshot?, offer: PublicOffer?): Boolean =
    snapshot?.trialEligible == true &&
        snapshot.trialEnabled == true &&
        offer?.trialEnabled == true &&
        offer.trialDays > 0

// The amount as every other screen writes it (audit 04 7.9: «15.00» here, «15» on the account page).
private fun formatOfferPrice(minor: Int, currency: String, sarLabel: String): String {
    val currencyLabel = if (currency.equals("SAR", ignoreCase = true)) sarLabel else Money.label(currency)
    return "${Money.format(minor)} $currencyLabel"
}

internal fun googleErrorMessage(context: Context, error: Throwable?): String {
    val msg = error?.message?.trim()
    if (!msg.isNullOrBlank()) {
        return msg
    }
    return context.getString(R.string.login_err_google_unknown)
}

/** A message already written for the driver, carrying its support code («… [OTP-EXPIRED]»), is shown as is. */
internal fun codedMessage(error: Throwable?): String? = error?.message?.takeIf { Regex("""\[[A-Z0-9-]{3,24}]""").containsMatchIn(it) }

/**
 * The forced update with the installed version, and the newest one when this phone knows it, so a driver who installed
 * an earlier test build (2.0.3-20261111.0824 against .1324, 2026-11-11) sees at once that it is not the newest.
 */
private fun updateRequiredMessage(context: Context): String {
    val newest = app.sabbaq.fleet.FleetRepository.release.value.latestName.trim()
    return if (newest.isNotEmpty() && newest != app.sabbaq.BuildConfig.VERSION_NAME) {
        context.getString(R.string.login_err_update_required_vv, app.sabbaq.BuildConfig.VERSION_NAME, newest)
    } else {
        context.getString(R.string.login_err_update_required_v, app.sabbaq.BuildConfig.VERSION_NAME)
    }
}

internal fun licenseErrorMessage(context: Context, error: Throwable?): String = when (error?.message) {
    "الحساب مرتبط بجهاز آخر" -> context.getString(R.string.login_err_device_other)
    "تم حظر أو رفض الحساب" -> context.getString(R.string.login_err_banned)
    "حساب السائق غير مكتمل؛ أعد تسجيل الدخول أو تواصل مع الإدارة" -> context.getString(R.string.login_err_incomplete_relogin)
    "يلزم تحديث التطبيق قبل استخدام الخدمة" -> updateRequiredMessage(context)
    else -> codedMessage(error) ?: context.getString(R.string.login_err_license_generic)
}

internal fun trialErrorMessage(context: Context, error: Throwable?): String = when (TrialError.kind(error?.message)) {
    TrialError.Kind.CANNOT -> context.getString(R.string.login_err_trial_cannot)
    TrialError.Kind.RELOGIN -> context.getString(R.string.login_err_trial_relogin)
    TrialError.Kind.RATE -> context.getString(R.string.login_err_trial_rate)
    TrialError.Kind.CODED -> codedMessage(error) ?: context.getString(R.string.login_err_trial_generic2)
    TrialError.Kind.GENERIC -> context.getString(R.string.login_err_trial_generic2)
}

internal fun activationErrorMessage(context: Context, error: Throwable?): String = when (error?.message) {
    "رمز التفعيل غير صالح", "الرمز غير صحيح أو استُخدم مسبقًا" -> context.getString(R.string.login_err_code_invalid)
    "انتهت الجلسة؛ سجّل الدخول من جديد" -> context.getString(R.string.login_err_code_session)
    "محاولات كثيرة؛ يرجى الانتظار قبل المحاولة مجددًا" -> context.getString(R.string.login_err_code_rate)
    "هذا الحساب مرتبط بجهاز آخر" -> context.getString(R.string.login_err_code_device)
    else -> context.getString(R.string.login_err_code_generic)
}

@Composable
private fun authProgressLabel(journey: AuthJourney): String = stringResource(when (journey) {
    AuthJourney.Authenticating -> R.string.login_progress_auth
    AuthJourney.CheckingRole -> R.string.login_progress_role
    AuthJourney.CheckingLicense -> R.string.login_progress_license
    AuthJourney.StartingTrial -> R.string.login_progress_trial
    AuthJourney.ActivatingCode -> R.string.login_progress_code
    AuthJourney.AwaitingAccess -> R.string.login_progress_awaiting
    AuthJourney.DeviceTransfer -> R.string.login_progress_transfer
    AuthJourney.Idle -> R.string.login_progress_continue
})
