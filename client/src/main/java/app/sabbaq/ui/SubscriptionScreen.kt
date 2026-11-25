package app.sabbaq.ui

import androidx.compose.ui.platform.testTag
import kotlinx.serialization.json.put
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Share
import app.sabbaq.CrashLog
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.sabbaq.BuildConfig
import app.sabbaq.R
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import app.sabbaq.LocaleManager
import androidx.compose.ui.res.stringResource
import app.sabbaq.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Surface
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import app.sabbaq.ui.theme.LocalSabbaqBrand
import app.sabbaq.network.LicenseState
import app.sabbaq.network.PublicOffer
import app.sabbaq.network.SubscriptionSnapshot
import app.sabbaq.network.SupabaseClient
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow

/**
 * شاشة اشتراك لا تنشئ صلاحية محلية: كل الحالة والتواريخ المعروضة صادرة من آخر
 * `license_status` للخادم، وكل منح تجربة/كود يعاد فحصه عبر العميل الشبكي.
 */
@Composable
fun SubscriptionScreen(
    licenseInMemory: Boolean,
    externalMessage: String?,
    externalMessageIsError: Boolean,
    onLicenseChanged: (Boolean) -> Unit,
    onMessage: (String?, Boolean) -> Unit,
    onAccountDeleted: () -> Unit = {},
    onOpenSupport: (() -> Unit)? = null,
    onOpenReferrals: (() -> Unit)? = null,
    onSignOut: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf<SupabaseClient.AccountProfile?>(null) }
    // A failed read showed an empty «الحساب» section: no name, no password change, no error and no retry.
    var profileFailed by remember { mutableStateOf(false) }
    var profileReload by remember { mutableIntStateOf(0) }
    // The account page starts asynchronous reads on first composition. Keep a destructive
    // confirmation open if that work causes the screen to be recreated.
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }

    fun deleteAccount() {
        if (isDeleting) return
        isDeleting = true
        deleteError = null
        scope.launch {
            try {
                SupabaseClient.deleteAccount().fold(
                    onSuccess = {
                        showDeleteDialog = false
                        onAccountDeleted()
                    },
                    onFailure = { deleteError = DeletionErrorText.shown(it.message, LocaleManager.isArabic()) },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                deleteError = (if (LocaleManager.isArabic()) "تعذر حذف الحساب الآن. تحقق من الاتصال ثم أعد المحاولة." else "Could not delete the account now. Check the connection and try again.")
            } finally {
                isDeleting = false
            }
        }
    }

    LaunchedEffect(profileReload) {
        // Display only: a failed read never changes access; it shows a retry instead of an empty section.
        val read = SupabaseClient.accountIdentity()
        read.getOrNull()?.let { profile = it }
        profileFailed = profile == null && read.isFailure
    }
    // Back on the page after a failed read (the network came back), it is read again by itself.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (profileFailed) profileReload++
    }

    if (showDeleteDialog) {
        DeleteAccountDialog(
            isDeleting = isDeleting,
            error = deleteError,
            onConfirm = ::deleteAccount,
            onDismiss = { if (!isDeleting) { showDeleteDialog = false; deleteError = null } },
        )
    }
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(SupabaseClient.subscriptionSnapshot()) }
    var offer by remember { mutableStateOf<PublicOffer?>(null) }
    var isLoadingOffer by remember { mutableStateOf(false) }
    var isRefreshingLicense by remember { mutableStateOf(false) }
    var isStartingTrial by remember { mutableStateOf(false) }
    // A rotation or language switch kept the code typed on the sign-in page but lost it here.
    var activationCode by rememberSaveable { mutableStateOf("") }
    var isRedeemingCode by remember { mutableStateOf(false) }

    suspend fun refreshLicense(showResult: Boolean) {
        if (isRefreshingLicense) return
        if (!SupabaseClient.hasRedeemableSession()) {
            snapshot = SupabaseClient.subscriptionSnapshot()
            onLicenseChanged(SupabaseClient.hasValidLicense())
            if (showResult) {
                onMessage((if (LocaleManager.isArabic()) "سجّل الدخول مجددًا ثم حدّث حالة الوصول." else "Sign in again, then refresh the access status."), true)
            }
            return
        }

        isRefreshingLicense = true
        try {
            val result = SupabaseClient.revalidateLicense()
            snapshot = SupabaseClient.subscriptionSnapshot()
            onLicenseChanged(SupabaseClient.hasValidLicense())
            if (snapshot?.state == LicenseState.ACTIVE) Settings.knownSubscriber = true
            if (showResult) {
                when (result.getOrNull()) {
                    true -> onMessage((if (LocaleManager.isArabic()) "تم تحديث حالة الوصول إلى حسابك." else "Your account's access status has been updated."), false)
                    false -> onMessage((if (LocaleManager.isArabic()) "تغيّرت حالة الوصول، لكنها لا تتيح استخدام الخدمة الآن." else "The access status changed, but it does not allow using the service now."), true)
                    null -> onMessage(subscriptionRequestError(result.exceptionOrNull()), true)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            snapshot = SupabaseClient.subscriptionSnapshot()
            onLicenseChanged(SupabaseClient.hasValidLicense())
            if (showResult) onMessage((if (LocaleManager.isArabic()) "تعذر تحديث حالة الوصول. تحقق من الاتصال ثم أعد المحاولة." else "Could not refresh the access status. Check the connection and try again."), true)
        } finally {
            isRefreshingLicense = false
        }
    }

    suspend fun loadOffer() {
        if (isLoadingOffer) return
        isLoadingOffer = true
        offer = null // لا نُبقي سعرًا أو مدة قديمين عند فشل طلب الخادم.
        try {
            offer = SupabaseClient.fetchPublicOffer().getOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // يظل العرض null؛ لا قيمة سعر/مدة بديلة عند فشل العميل أو الشبكة.
            offer = null
        } finally {
            isLoadingOffer = false
        }
    }

    fun beginTrial() {
        if (isStartingTrial || isRefreshingLicense || !SupabaseClient.hasRedeemableSession()) return
        isStartingTrial = true
        onMessage(null, false)
        scope.launch {
            try {
                val result = SupabaseClient.startTrial()
                snapshot = SupabaseClient.subscriptionSnapshot()
                onLicenseChanged(SupabaseClient.hasValidLicense())
                when (result.getOrNull()) {
                    true -> {
                        onMessage((if (LocaleManager.isArabic()) "بدأت التجربة. يمكنك الآن استكشاف أدوات سبّاق حتى موعد انتهائها الظاهر في حالة الوصول." else "The trial has started. You can now explore Sabbaq's tools until its end date shown in the access status."), false)
                        if (SupabaseClient.hasValidLicense()) Celebrations.accessGranted(snapshot)
                    }
                    false -> onMessage((if (LocaleManager.isArabic()) "تغيّرت حالة التجربة، لكنها غير متاحة للاستخدام الآن." else "The trial status changed, but it is not available for use now."), true)
                    null -> onMessage(subscriptionRequestError(result.exceptionOrNull()), true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snapshot = SupabaseClient.subscriptionSnapshot()
                onLicenseChanged(SupabaseClient.hasValidLicense())
                onMessage((if (LocaleManager.isArabic()) "تعذر بدء التجربة الآن. تحقق من الاتصال ثم أعد المحاولة." else "Could not start the trial now. Check the connection and try again."), true)
            } finally {
                isStartingTrial = false
            }
        }
    }

    fun redeemDirectCode() {
        if (isRedeemingCode || isRefreshingLicense) return
        val validationError = UiFormValidation.activationCodeError(activationCode)
        when {
            validationError != null -> {
                onMessage(validationError, true)
                return
            }
            !SupabaseClient.hasRedeemableSession() -> {
                onMessage((if (LocaleManager.isArabic()) "سجّل الدخول مجددًا ثم أرسل رمز التفعيل." else "Sign in again, then send the activation code."), true)
                return
            }
        }

        isRedeemingCode = true
        onMessage(null, false)
        scope.launch {
            try {
                val redemption = SupabaseClient.redeemCode(activationCode)
                if (redemption.getOrNull() != true) {
                    snapshot = SupabaseClient.subscriptionSnapshot()
                    onLicenseChanged(SupabaseClient.hasValidLicense())
                    onMessage(directCodeError(redemption.exceptionOrNull()), true)
                    return@launch
                }

                // قبول الكود ليس lease: لا نعلن الصلاحية قبل إعادة فحص license_status.
                val revalidation = SupabaseClient.revalidateLicense()
                snapshot = SupabaseClient.subscriptionSnapshot()
                onLicenseChanged(SupabaseClient.hasValidLicense())
                if (revalidation.getOrNull() == true && SupabaseClient.hasValidLicense()) {
                    activationCode = ""
                    onMessage((if (LocaleManager.isArabic()) "تم تفعيل الوصول إلى حسابك." else "Access to your account has been activated."), false)
                    if (snapshot?.state == LicenseState.ACTIVE) Settings.knownSubscriber = true
                    Celebrations.accessGranted(snapshot)
                } else {
                    onMessage(
                        if (revalidation.isFailure) subscriptionRequestError(revalidation.exceptionOrNull())
                        else (if (LocaleManager.isArabic()) "تمت معالجة الرمز، لكن لا يمكن تأكيد الوصول إلى حسابك الآن." else "The code was processed, but access to your account cannot be confirmed now."),
                        true,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snapshot = SupabaseClient.subscriptionSnapshot()
                onLicenseChanged(SupabaseClient.hasValidLicense())
                onMessage((if (LocaleManager.isArabic()) "تعذر تأكيد رمز التفعيل. تحقق من الاتصال ثم أعد المحاولة." else "Could not confirm the activation code. Check the connection and try again."), true)
            } finally {
                isRedeemingCode = false
            }
        }
    }

    LaunchedEffect(Unit) {
        // لا يوجد تجاوز مصادقة: العميل الشبكي يرفض الجلسة أو الجهاز غير المربوط.
        refreshLicense(showResult = false)
    }
    LaunchedEffect(Unit) { loadOffer() }

    // A paying subscriber is never sold to: no trial, no purchase steps. Until the server
    // answers, a device that already saw this account subscribed is treated as subscribed.
    val subscribed = snapshot?.state == LicenseState.ACTIVE ||
        (snapshot == null && Settings.knownSubscriber)

    Column(
        modifier = Modifier
            .widthIn(max = 900.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AccountHeader(
            profile = profile,
            snapshot = snapshot,
            leaseInMemory = licenseInMemory,
            periodDays = if (snapshot?.state == LicenseState.TRIAL) snapshot?.trialDays else offer?.subscriptionDays,
            isRefreshing = isRefreshingLicense,
            onRefresh = { scope.launch { refreshLicense(showResult = true) } },
        )

        SabbaqAnimatedMessage(externalMessage, if (externalMessageIsError) SabbaqTone.Error else SabbaqTone.Info)

        AccountSectionHeader(stringResource(R.string.sub_sec_account))
        val shownProfile = profile
        when {
            shownProfile != null ->
                AccountDetailsCard(shownProfile, onMessage = onMessage, onNameChanged = { name -> profile = shownProfile.copy(displayName = name) })
            profileFailed -> AccountReadFailedCard(onRetry = { profileFailed = false; profileReload++ })
        }

        AccountSectionHeader(stringResource(R.string.sub_sec_subscription))
        if (!subscribed) TrialCard(
            snapshot = snapshot,
            isStarting = isStartingTrial,
            isBusy = isRefreshingLicense || isRedeemingCode,
            hasBoundSession = SupabaseClient.hasRedeemableSession(),
            onStart = ::beginTrial,
        )
        val busy = isRefreshingLicense || isStartingTrial || isRedeemingCode
        // The reference app's way to subscribe and renew: plans, bank transfer, reference, review (0029).
        // The older WhatsApp/page steps show only while transfers are off for the driver's country.
        RenewalGate(subscribed = subscribed, subscribedUntil = snapshot?.proUntil ?: snapshot?.validUntil) {
            TransferPaymentCard(
                accountLabel = SupabaseClient.accountLabel() ?: profile?.identity,
                expired = snapshot?.state == LicenseState.EXPIRED,
                onMessage = onMessage,
                onApproved = { scope.launch { refreshLicense(showResult = true) } },
                fallback = {
                    PurchaseOfferCard(
                        offer = offer,
                        subscribed = subscribed,
                        isLoadingOffer = isLoadingOffer,
                        isBusy = busy,
                        onRetryOffer = { scope.launch { loadOffer() } },
                        onOpenContact = { contactUrl ->
                            val contactUri = Uri.parse(contactUrl)
                            val isSafeContact = contactUri.scheme == "https" &&
                                !contactUri.host.isNullOrBlank() && contactUri.userInfo.isNullOrBlank()
                            val opened = isSafeContact && runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, contactUri))
                            }.isSuccess
                            if (!opened) onMessage((if (LocaleManager.isArabic()) "تعذر فتح قناة التواصل. أعد المحاولة أو تواصل مع الإدارة." else "Could not open the contact channel. Try again or contact the administration."), true)
                        },
                    )
                },
            )
        }
        ActivationCodeCard(
            subscribed = subscribed,
            isBusy = busy,
            activationCode = activationCode,
            onCodeChange = {
                activationCode = UiFormValidation.normalizeActivationCode(it.take(128))
                onMessage(null, false)
            },
            onRedeem = ::redeemDirectCode,
        )

        SubscriptionHistoryCard()

        AccountSectionHeader(stringResource(R.string.sub_sec_device))
        DeviceCard(leaseInMemory = licenseInMemory, state = snapshot?.state)

        AccountSectionHeader(stringResource(R.string.sub_sec_help))
        HelpCard(onOpenSupport = onOpenSupport)
        onOpenReferrals?.let { open ->
            SabbaqCard(title = stringResource(R.string.sub_invite_title), subtitle = stringResource(R.string.sub_invite_sub)) {
                SabbaqButton(stringResource(R.string.sub_invite_open), onClick = open, style = SabbaqButtonStyle.Secondary,
                    modifier = Modifier.testTag("account-invite"))
            }
        }
        // Next to contacting the administration, where it is used (UX review 2026-11-09).
        AccountIdCard()
        CrashReportCard()

        AccountSectionHeader(stringResource(R.string.sub_sec_privacy))
        PrivacyCard(identity = profile?.identity, onSignOut = onSignOut)
        SabbaqCard(title = stringResource(R.string.sub_delete_title), destructive = true) {
            Text(
                stringResource(R.string.sub_delete_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SabbaqButton(
                text = stringResource(R.string.sub_delete_btn),
                onClick = { deleteError = null; showDeleteDialog = true },
                style = SabbaqButtonStyle.Secondary,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                icon = Icons.Outlined.DeleteForever,
            )
        }
    }
}

/**
 * Who is signed in and where their access stands, at a glance: avatar, name and masked sign-in,
 * the plan badge, days left with a bar for the period, and when the server last confirmed it.
 */
@Composable
private fun AccountHeader(
    profile: SupabaseClient.AccountProfile?,
    snapshot: SubscriptionSnapshot?,
    leaseInMemory: Boolean,
    periodDays: Int?,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val brand = LocalSabbaqBrand.current
    val status = snapshot?.state?.let(::licenseStatePresentation)
    val until = when (snapshot?.state) {
        LicenseState.TRIAL -> snapshot?.trialUntil ?: snapshot?.validUntil
        LicenseState.ACTIVE -> snapshot?.proUntil ?: snapshot?.validUntil
        else -> null
    }
    val now = Instant.now()
    val daysLeft = until?.let { CelebrationCopy.daysLeft(it, now) }
    SabbaqHeroSurface(scene = false) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(56.dp).clip(CircleShape).background(brand.signature), contentAlignment = Alignment.Center) {
                val initial = profile?.displayName?.firstOrNull { it.isLetter() }
                if (initial != null) Text(initial.toString(), style = MaterialTheme.typography.headlineSmall, color = brand.onSignature)
                else Icon(Icons.Outlined.Person, contentDescription = null, tint = brand.onSignature, modifier = Modifier.size(30.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    profile?.displayName ?: stringResource(R.string.sub_your_account),
                    style = MaterialTheme.typography.titleLarge,
                    color = brand.onHero,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                profile?.let {
                    val registeredAccountCd = stringResource(R.string.sub_registered_account, it.identity)
                    Text(
                        (if (it.viaGoogle) stringResource(R.string.sub_via_google) else "") + it.identity,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                        color = brand.onHeroMuted,
                        modifier = Modifier.semantics { contentDescription = registeredAccountCd },
                    )
                }
            }
            PlanBadge(snapshot?.state)
        }
        Text(
            when {
                snapshot == null -> stringResource(R.string.sub_header_update_hint)
                status?.isOperational == true && leaseInMemory -> CelebrationCopy.validity(until, now) ?: status?.label.orEmpty()
                status?.isOperational == true -> stringResource(R.string.sub_header_unconfirmed)
                else -> status?.label ?: stringResource(R.string.sub_header_no_status)
            },
            style = MaterialTheme.typography.titleMedium,
            color = brand.onHero,
        )
        if (daysLeft != null && periodDays != null && periodDays > 0) {
            val daysLeftCd = stringResource(R.string.sub_days_left_cd, ArabicCount.days(daysLeft.toInt()))
            val fraction = (daysLeft.toFloat() / periodDays).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)
                    .semantics { contentDescription = daysLeftCd },
                color = if (daysLeft <= RENEWAL_WINDOW_DAYS) MaterialTheme.colorScheme.errorContainer else brand.heroAccent,
                trackColor = brand.onHero.copy(alpha = 0.18f),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                snapshot?.serverTime?.let { stringResource(R.string.sub_last_check, formatSaudiDate(it)) } ?: stringResource(R.string.sub_not_checked),
                style = MaterialTheme.typography.labelSmall,
                color = brand.onHeroMuted,
                modifier = Modifier.weight(1f),
            )
            SabbaqButton(
                text = stringResource(R.string.sub_refresh),
                onClick = onRefresh,
                busy = isRefreshing,
                busyText = stringResource(R.string.sub_refreshing),
                style = SabbaqButtonStyle.Text,
                icon = Icons.Outlined.Refresh,
                fillWidth = false,
                colors = ButtonDefaults.textButtonColors(contentColor = brand.onHero),
            )
        }
    }
}

@Composable
private fun PlanBadge(state: LicenseState?) {
    val brand = LocalSabbaqBrand.current
    val (label, container, ink) = when (state) {
        LicenseState.ACTIVE -> Triple("PRO", brand.signature, brand.onSignature)
        LicenseState.TRIAL -> Triple(stringResource(R.string.sub_plan_trial), brand.onHero.copy(alpha = 0.2f), brand.onHero)
        null -> return
        else -> Triple(stringResource(R.string.sub_plan_inactive), brand.onHero.copy(alpha = 0.12f), brand.onHeroMuted)
    }
    Surface(shape = CircleShape, color = container, contentColor = ink) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
private fun AccountSectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp).semantics { heading() },
    )
}

/** One labelled row inside an account card: icon, label, value and an optional trailing action. */
@Composable
private fun AccountRow(
    icon: ImageVector,
    label: String,
    value: String? = null,
    valueLtr: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(MaterialTheme.shapes.medium)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            value?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = if (valueLtr) TextDirection.Ltr else TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
        if (onClick != null && trailing == null) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** This phone's standing: whether access is confirmed here and the app version; the support code is in «معرّفك». */
@Composable
private fun DeviceCard(leaseInMemory: Boolean, state: LicenseState?) {
    SabbaqCard {
        AccountRow(
            icon = Icons.Outlined.Smartphone,
            label = stringResource(R.string.sub_this_phone),
            value = when {
                leaseInMemory -> stringResource(R.string.sub_phone_linked)
                state == LicenseState.DEVICE_MISMATCH -> stringResource(R.string.sub_phone_mismatch)
                else -> stringResource(R.string.sub_phone_unverified)
            },
            trailing = { SabbaqStatusPill(if (leaseInMemory) stringResource(R.string.ss_ready_pill) else stringResource(R.string.sub_unconfirmed), ready = leaseInMemory) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        AccountRow(icon = Icons.Outlined.Info, label = stringResource(R.string.sub_app_version), value = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", valueLtr = true)
    }
}

@Composable
private fun HelpCard(onOpenSupport: (() -> Unit)?) {
    if (onOpenSupport == null) return
    SabbaqCard {
        AccountRow(
            icon = Icons.Outlined.SupportAgent,
            label = stringResource(R.string.sub_contact_support),
            value = stringResource(R.string.sub_contact_support_sub),
            onClick = onOpenSupport,
        )
    }
}

@Composable
private fun PrivacyCard(identity: String?, onSignOut: (() -> Unit)?) {
    val context = LocalContext.current
    SabbaqCard {
        AccountRow(
            icon = Icons.Outlined.PrivacyTip,
            label = stringResource(R.string.sub_privacy_policy),
            value = stringResource(R.string.sub_privacy_policy_sub),
            onClick = { PublicLinks.open(context, PublicLinks.PRIVACY_POLICY) },
        )
        identity?.let {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            AccountRow(icon = Icons.Outlined.VerifiedUser, label = stringResource(R.string.sub_secure_login), value = stringResource(R.string.sub_secure_login_sub, it))
        }
        onSignOut?.let { signOut ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            AccountRow(icon = Icons.AutoMirrored.Outlined.Logout, label = stringResource(R.string.sub_sign_out), value = stringResource(R.string.sub_sign_out_sub), onClick = signOut)
        }
    }
}

/**
 * Appears only after a crash was recorded on this device. Sharing is the driver's explicit
 * choice through the system share sheet; nothing is uploaded automatically.
 */
@Composable
private fun CrashReportCard() {
    val context = LocalContext.current
    var report by remember { mutableStateOf(CrashLog.read(context)) }
    val text = report ?: return
    SabbaqCard(style = SabbaqCardStyle.Muted, 
        title = stringResource(R.string.sub_crash_title),
        subtitle = stringResource(R.string.sub_crash_sub),
    ) {
        SabbaqButton(
            text = stringResource(R.string.sub_crash_share),
            onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, (if (LocaleManager.isArabic()) "تقرير عطل سبّاق" else "Sabbaq crash report"))
                    .putExtra(Intent.EXTRA_TEXT, text)
                runCatching { context.startActivity(Intent.createChooser(send, context.getString(R.string.sub_crash_chooser))) }
            },
            style = SabbaqButtonStyle.Secondary,
            icon = Icons.Outlined.Share,
        )
        SabbaqButton(
            text = stringResource(R.string.sub_crash_delete),
            onClick = { if (CrashLog.clear(context)) report = null },
            style = SabbaqButtonStyle.Text,
        )
    }
}

/** Typed confirmation keeps a destructive, irreversible action from being a single mis-tap. */
@Composable
private fun DeleteAccountDialog(
    isDeleting: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by remember { mutableStateOf("") }
    val confirmed = AccountDeletionConfirmation.matches(typed)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.sub_del_dlg_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.sub_del_dlg_body))
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(32) },
                    enabled = !isDeleting,
                    singleLine = true,
                    label = { Text(stringResource(R.string.sub_del_dlg_type, AccountDeletionConfirmation.WORD)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { SabbaqMessage(it, tone = SabbaqTone.Error) }
            }
        },
        confirmButton = {
            SabbaqButton(
                text = stringResource(R.string.sub_del_dlg_confirm),
                onClick = onConfirm,
                enabled = confirmed,
                busy = isDeleting,
                busyText = stringResource(R.string.sub_deleting),
                style = SabbaqButtonStyle.Destructive,
                fillWidth = false,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isDeleting, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ss_cancel)) }
        },
    )
}

/** The word the driver types; normalised so Arabic keyboard variants of the same word match. */
internal object AccountDeletionConfirmation {
    val WORD: String get() = if (LocaleManager.isArabic()) "حذف" else "DELETE"
    fun matches(input: String): Boolean = input.trim().replace("ـ", "").equals(WORD, ignoreCase = true)
}

private fun formatSaudiDate(value: Instant): String =
    DateTimeFormatter.ofPattern(if (LocaleManager.isArabic()) "dd MMMM yyyy، HH:mm" else "dd MMMM yyyy, HH:mm", sabbaqDateLocale())
        .withZone(ZoneId.of("Asia/Riyadh"))
        .format(value)

@Composable
private fun TrialCard(
    snapshot: SubscriptionSnapshot?,
    isStarting: Boolean,
    isBusy: Boolean,
    hasBoundSession: Boolean,
    onStart: () -> Unit,
) {
    val presentation = CustomerCommerceCopy.trialPresentation(snapshot)
    SabbaqCard(
        title = stringResource(R.string.sub_trial_title),
        subtitle = stringResource(R.string.sub_trial_sub),
    ) {
        Text(presentation.detail)
        if (presentation.canStart) {
            SabbaqButton(
                text = stringResource(R.string.sub_trial_start),
                onClick = onStart,
                enabled = !isBusy && hasBoundSession,
                busy = isStarting,
                busyText = stringResource(R.string.sub_trial_starting),
            )
        }
    }
}

/**
 * Subscribers see their membership, not an offer. Renewal stays one tap away, and opens by itself
 * in the last days so access never lapses by surprise.
 */
@Composable
private fun RenewalGate(subscribed: Boolean, subscribedUntil: Instant?, content: @Composable () -> Unit) {
    val daysLeft = subscribedUntil?.let { CelebrationCopy.daysLeft(it, Instant.now()) }
    var renewOpen by rememberSaveable { mutableStateOf(false) }
    val showRenewal = !subscribed || renewOpen || (daysLeft != null && daysLeft <= RENEWAL_WINDOW_DAYS)
    if (subscribed && !showRenewal) {
        SabbaqCard {
            AccountRow(
                icon = Icons.Outlined.WorkspacePremium,
                label = stringResource(R.string.sub_renew_early),
                value = stringResource(R.string.sub_renew_early_sub),
                onClick = { renewOpen = true },
            )
        }
        return
    }
    content()
}

/** The older purchase steps (WhatsApp or a page), while bank transfer is off for the driver's country. */
@Composable
private fun PurchaseOfferCard(
    offer: PublicOffer?,
    subscribed: Boolean,
    isLoadingOffer: Boolean,
    isBusy: Boolean,
    onRetryOffer: () -> Unit,
    onOpenContact: (String) -> Unit,
) {
    SabbaqCard(
        title = if (subscribed) stringResource(R.string.sub_renew_title) else stringResource(R.string.sub_subscribe_title),
        subtitle = stringResource(R.string.sub_subscribe_sub),
    ) {
        when {
            isLoadingOffer -> {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.sub_preparing_price))
            }
            offer == null -> {
                Text(stringResource(R.string.sub_offer_unavailable))
                TextButton(onClick = onRetryOffer, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.ss_retry))
                }
            }
            else -> {
                Text(
                    CustomerCommerceCopy.offerSummary(offer),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!subscribed && offer.trialEnabled && offer.trialDays > 0) Text(
                    stringResource(R.string.sub_trial_maybe, ArabicCount.days(offer.trialDays)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                PurchaseSteps(offer = offer, enabled = !isBusy, onOpenPurchase = onOpenContact)
            }
        }
    }
}

/** The account details could not be read: said, with a retry. */
@Composable
private fun AccountReadFailedCard(onRetry: () -> Unit) {
    SabbaqCard(title = stringResource(R.string.sub_sec_account), modifier = Modifier.testTag("account-details-failed")) {
        Text(stringResource(R.string.sub_account_failed), color = MaterialTheme.colorScheme.error)
        SabbaqButton(stringResource(R.string.ss_retry), onClick = onRetry, style = SabbaqButtonStyle.Secondary, fillWidth = false)
    }
}

/**
 * The account's own details (0096): the name the administration and colleagues see, the phone number a Google account
 * adds once, and, for a phone sign-in, a new password given with the current one.
 */
@Composable
private fun AccountDetailsCard(profile: SupabaseClient.AccountProfile, onMessage: (String?, Boolean) -> Unit, onNameChanged: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val ar = LocaleManager.isArabic()
    // Kept across a rotation (audit 04 4.12: turning the phone closed the dialog).
    var editingName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var changingPassword by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    SabbaqCard(title = stringResource(R.string.sub_details_title)) {
        AccountRow(icon = Icons.Outlined.Person, label = stringResource(R.string.sub_name),
            value = profile.displayName ?: stringResource(R.string.sub_name_none))
        TextButton(onClick = { editingName = true }, modifier = Modifier.testTag("account-name-edit")) { Text(stringResource(R.string.sub_name_edit)) }
        if (profile.viaGoogle) AddPhoneCard(onMessage = onMessage, framed = false)
        else TextButton(onClick = { changingPassword = true }, modifier = Modifier.testTag("account-password-change")) {
            Text(stringResource(R.string.sub_password_change))
        }
    }
    if (editingName) NameDialog(profile.displayName.orEmpty(), onDismiss = { editingName = false }) { name, done ->
        // Any throw still answers the dialog, which waits busy and cannot be closed until it does (audit A5-13).
        scope.launch { try {
            SupabaseClient.driverRpc("set_my_name", kotlinx.serialization.json.buildJsonObject { put("p_name", name) }).fold({ body ->
                val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
                val saved = (o?.get("name") as? kotlinx.serialization.json.JsonPrimitive)?.content
                if (saved != null) { onNameChanged(saved); onMessage(if (ar) "حُفظ اسمك." else "Your name was saved.", false); editingName = false; done(null) }
                else done(if (ar) "اكتب اسمًا من حرفين إلى 60 حرفًا." else "Write a name of 2 to 60 characters.")
            }, { done(if (ar) "تعذر حفظ الاسم. تحقق من الاتصال ثم أعد المحاولة." else "Could not save the name. Check the connection, then try again.") })
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
            done(if (ar) "تعذر حفظ الاسم. أعد المحاولة." else "Could not save the name. Try again.")
        } }
    }
    if (changingPassword) PasswordDialog(onDismiss = { changingPassword = false }) { current, next, done ->
        scope.launch { try {
            SupabaseClient.driverRpc("change_my_password", kotlinx.serialization.json.buildJsonObject { put("p_current", current); put("p_new", next) }).fold({ body ->
                val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
                if ((o?.get("ok") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true") {
                    onMessage(if (ar) "تغيّرت كلمة المرور. استعملها في الدخول القادم." else "The password changed. Use it at your next sign-in.", false)
                    changingPassword = false; done(null)
                } else done(when ((o?.get("error") as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                    "wrong_password" -> if (ar) "كلمة المرور الحالية غير صحيحة." else "The current password is wrong."
                    "weak_password" -> if (ar) "كلمة المرور الجديدة 6 أحرف على الأقل." else "The new password needs at least 6 characters."
                    "too_many" -> if (ar) "محاولات كثيرة خاطئة. أعد المحاولة بعد ساعة." else "Too many wrong tries. Try again in an hour."
                    else -> if (ar) "تعذر تغيير كلمة المرور." else "Could not change the password."
                })
            }, { done(if (ar) "تعذر تغيير كلمة المرور. تحقق من الاتصال ثم أعد المحاولة." else "Could not change the password. Check the connection, then try again.") })
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
            done(if (ar) "تعذر تغيير كلمة المرور. أعد المحاولة." else "Could not change the password. Try again.")
        } }
    }
}

@Composable
private fun NameDialog(current: String, onDismiss: () -> Unit, onSave: (String, (String?) -> Unit) -> Unit) {
    var name by remember { mutableStateOf(current) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.sub_name_edit)) },
        text = {
            OutlinedTextField(name, { name = it.take(60); error = null }, singleLine = true, enabled = !busy, isError = error != null,
                label = { Text(stringResource(R.string.sub_name)) }, supportingText = { error?.let { Text(it) } },
                modifier = Modifier.fillMaxWidth().testTag("account-name-field"))
        },
        confirmButton = { TextButton(enabled = !busy && name.isNotBlank(), onClick = { busy = true; onSave(name.trim()) { e -> busy = false; error = e } }) {
            Text(stringResource(R.string.sub_save)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onSave: (String, String, (String?) -> Unit) -> Unit) {
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // «Show», as on the sign-in page (audit 04 5.8): a typo in a hidden password was refused with no way to see it.
    var shown by remember { mutableStateOf(false) }
    val hidden = if (shown) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation()
    val toggle: @Composable () -> Unit = {
        TextButton(onClick = { shown = !shown }) {
            Text(stringResource(if (shown) R.string.login_phone_password_hide else R.string.login_phone_password_show))
        }
    }
    val keys = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.sub_password_change)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(current, { current = it.take(72); error = null }, singleLine = true, enabled = !busy, visualTransformation = hidden,
                    keyboardOptions = keys, label = { Text(stringResource(R.string.sub_password_current)) }, trailingIcon = toggle, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(next, { next = it.take(72); error = null }, singleLine = true, enabled = !busy, visualTransformation = hidden,
                    keyboardOptions = keys, isError = error != null, label = { Text(stringResource(R.string.sub_password_new)) }, trailingIcon = toggle,
                    supportingText = { Text(error ?: stringResource(R.string.sub_password_hint)) }, modifier = Modifier.fillMaxWidth())
            }
        },
        // The sign-in's own rule (6 to 72, no space at either end), which the server applies too.
        confirmButton = { TextButton(enabled = !busy && current.isNotEmpty() && SaudiLoginInput.isUsablePassword(next),
            onClick = { busy = true; onSave(current, next) { e -> busy = false; error = e } }) { Text(stringResource(R.string.sub_save)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}

/** The driver's own subscription history (0096): transfer requests with their outcome, and the activation codes used. */
@Composable
private fun SubscriptionHistoryCard() {
    val ar = LocaleManager.isArabic()
    var rows by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) {
        failed = false
        SupabaseClient.driverRpc("my_subscription_history").fold({ body ->
            // An answer that is not the history is a failure with «retry», not «no history» (audit 04 4.12).
            val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
                ?: run { failed = true; return@fold }
            fun s(e: kotlinx.serialization.json.JsonObject, k: String) = (e[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString || k != "note" }?.content
            // One reading of the server's time for the date shown and the order (audit A5-20: the order read it raw, so a
            // «2026-11-20 14:30:00+00» row sorted first or last at random).
            fun instantOf(v: String?): Instant? = v?.let { raw ->
                val x = raw.trim().replace(" ", "T").let { t -> Regex("([+-]\\d{2})$").replace(t) { m -> m.value + ":00" } }
                runCatching { Instant.parse(x) }.getOrNull()
                    ?: runCatching { java.time.OffsetDateTime.parse(x).toInstant() }.getOrNull()
                    ?: runCatching { Instant.parse(x + "Z") }.getOrNull()
            }
            fun day(v: String?) = instantOf(v)?.let { runCatching { formatSaudiDate(it) }.getOrNull() } ?: ""
            val out = ArrayList<Pair<Instant?, Pair<String, String>>>()
            (o?.get("transfers") as? kotlinx.serialization.json.JsonArray)?.forEach { e ->
                val t = e as? kotlinx.serialization.json.JsonObject ?: return@forEach
                val months = s(t, "months")?.toIntOrNull() ?: 0
                val amount = s(t, "amount_minor")?.toIntOrNull() ?: 0
                val cur = s(t, "currency").orEmpty()
                val status = when (s(t, "status")) {
                    "approved" -> if (ar) "مقبول" else "Approved"
                    "rejected" -> (if (ar) "مرفوض" else "Rejected") + (s(t, "note")?.let { " — $it" } ?: "")
                    else -> if (ar) "قيد المراجعة" else "Under review"
                }
                val title = (if (ar) "تحويل بنكي · ${app.sabbaq.ui.ArabicCount.months(months)}" else "Bank transfer · ${app.sabbaq.ui.ArabicCount.months(months)}") +
                    " · " + Money.format(amount) + " " + Money.label(cur, ar)
                out += instantOf(s(t, "created_at")) to (title to "${day(s(t, "created_at"))} · $status")
            }
            (o?.get("codes") as? kotlinx.serialization.json.JsonArray)?.forEach { e ->
                val c = e as? kotlinx.serialization.json.JsonObject ?: return@forEach
                val days = s(c, "days")?.toIntOrNull() ?: 0
                out += instantOf(s(c, "redeemed_at")) to
                    ((if (ar) "رمز تفعيل · ${ArabicCount.days(days)}" else "Activation code · ${ArabicCount.days(days)}") to day(s(c, "redeemed_at")))
            }
            rows = out.sortedByDescending { it.first ?: Instant.EPOCH }.map { it.second }
        }, { failed = true })
    }
    SabbaqCard(title = stringResource(R.string.sub_history_title), subtitle = stringResource(R.string.sub_history_sub), modifier = Modifier.testTag("account-history")) {
        val list = rows
        when {
            list == null && failed -> {
                Text(stringResource(R.string.sub_history_failed), color = MaterialTheme.colorScheme.error)
                SabbaqButton(stringResource(R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            }
            list == null -> Text(stringResource(R.string.ref_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            list.isEmpty() -> Text(stringResource(R.string.sub_history_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> list.forEachIndexed { i, (title, line) ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * A Google account with no phone number adds one (0096): the administration then calls or WhatsApps the driver. Once
 * added it is shown masked; a change goes through the administration.
 */
@Composable
private fun AddPhoneCard(onMessage: (String?, Boolean) -> Unit, framed: Boolean = true) {
    val scope = rememberCoroutineScope()
    var masked by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    // A failed read showed the add-phone field to a driver who has a number; saving then answered has_phone.
    var readFailed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var phone by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val ar = LocaleManager.isArabic()
    LaunchedEffect(reload) {
        readFailed = false
        SupabaseClient.driverRpc("my_phone").fold({ body ->
            val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
            if (o == null) {
                readFailed = true
            } else {
                masked = (o["masked"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                loaded = true
            }
        }, { readFailed = true })
    }
    if (!loaded && !readFailed) return
    val body: @Composable () -> Unit = body@{
        val shown = masked
        if (!framed) Text(stringResource(R.string.sub_phone_title), style = MaterialTheme.typography.labelLarge)
        if (!loaded) {
            Text(stringResource(R.string.sub_phone_read_failed), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("account-phone-failed"))
            SabbaqButton(stringResource(R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            return@body
        }
        if (shown != null) {
            Text(shown, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("account-phone"))
            if (!framed) Text(stringResource(R.string.sub_phone_added_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@body
        }
        if (!framed) Text(stringResource(R.string.sub_phone_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = phone,
            onValueChange = { phone = it.filter { c -> c.isDigit() || c == '+' || c == ' ' }.take(16); error = null },
            label = { Text(stringResource(R.string.sub_phone_field)) },
            placeholder = { Text(stringResource(R.string.sub_phone_placeholder)) },
            singleLine = true,
            enabled = !busy,
            isError = error != null,
            supportingText = { error?.let { Text(it) } },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().testTag("account-phone-field"),
        )
        SabbaqButton(
            text = stringResource(R.string.sub_phone_save), enabled = phone.isNotBlank() && !busy, busy = busy,
            onClick = {
                // Set before the call (no second tap gets in) and cleared whatever it does (audit A5-13).
                if (busy) return@SabbaqButton
                busy = true
                scope.launch { try {
                    SupabaseClient.driverRpc("set_my_phone", kotlinx.serialization.json.buildJsonObject { put("p_phone", phone.trim()) }).fold({ body ->
                        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
                        val ok = (o?.get("ok") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
                        if (ok) {
                            val digits = phone.filter { it.isDigit() }
                            masked = "•••• " + digits.takeLast(4)
                            onMessage(if (ar) "أُضيف رقم جوالك إلى حسابك." else "Your phone number was added to your account.", false)
                        } else error = when ((o?.get("error") as? kotlinx.serialization.json.JsonPrimitive)?.content) {
                            "bad_phone" -> if (ar) "اكتب رقمًا سعوديًا (05…) أو أردنيًا (07…)." else "Enter a Saudi (05…) or Jordanian (07…) number."
                            "taken" -> if (ar) "هذا الرقم مسجّل لحساب آخر. تواصل مع الإدارة إن كان رقمك." else "This number belongs to another account. Contact the administration if it is yours."
                            "has_phone" -> if (ar) "لحسابك رقم جوال؛ تغييره من الإدارة." else "Your account has a phone number; the administration changes it."
                            else -> if (ar) "تعذر حفظ الرقم. أعد المحاولة." else "Could not save the number. Try again."
                        }
                    }, { error = if (ar) "تعذر حفظ الرقم. تحقق من الاتصال ثم أعد المحاولة." else "Could not save the number. Check the connection, then try again." })
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (_: Exception) {
                    // Any other failure says so instead of closing the app (audit 04 4.12).
                    error = if (ar) "تعذر حفظ الرقم. أعد المحاولة." else "Could not save the number. Try again."
                } finally { busy = false } }
            },
            modifier = Modifier.testTag("account-phone-save"),
        )
    }
    if (framed) SabbaqCard(title = stringResource(R.string.sub_phone_title),
        subtitle = if (!loaded) null else stringResource(if (masked != null) R.string.sub_phone_added_sub else R.string.sub_phone_sub)) { body() }
    else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { body() }
}

@Composable
private fun ActivationCodeCard(
    subscribed: Boolean,
    isBusy: Boolean,
    activationCode: String,
    onCodeChange: (String) -> Unit,
    onRedeem: () -> Unit,
) {
    // A subscriber renews early with a code: its days are added after the current end (0084), nothing is lost.
    SabbaqCard(
        title = stringResource(if (subscribed) R.string.sub_renew_code_title else R.string.sub_have_code_title),
        subtitle = stringResource(if (subscribed) R.string.sub_renew_code_sub else R.string.sub_have_code_sub),
    ) {
        ActivationCodeField(
            value = activationCode,
            onValueChange = onCodeChange,
            enabled = !isBusy,
            error = null,
            onDone = onRedeem,
        )
        SabbaqButton(
            text = stringResource(R.string.sub_activate_btn),
            onClick = onRedeem,
            enabled = activationCode.isNotBlank() && !isBusy,
        )
    }
}

private const val RENEWAL_WINDOW_DAYS = 5L

internal data class CustomerTrialPresentation(
    val detail: String,
    val canStart: Boolean,
)

/**
 * Why deleting the account failed, in the language of the screen: the reasons come in Arabic from the sign-in layer
 * whatever the app's language, and an English screen showed them as they came.
 */
internal object DeletionErrorText {
    private val ENGLISH = mapOf(
        "انتهت الجلسة؛ سجّل الدخول من جديد" to "Your session ended; sign in again.",
        "حسابات الإدارة لا تُحذف من التطبيق؛ تواصل مع مسؤول النظام." to "Administration accounts are not deleted from the app; contact the system administrator.",
        "لم يعد هذا الحساب موجودًا." to "This account no longer exists.",
        "لا يمكن حذف حساب محظور من التطبيق. تواصل مع إدارة سبّاق." to "A blocked account cannot be deleted from the app. Contact Sabbaq's administration.",
        "تعذر حذف صور الإيصالات. تحقق من الاتصال ثم أعد المحاولة." to "Could not delete the receipt photos. Check the connection and try again.",
        "تعذر حذف صور الدعم ورسائله الصوتية. تحقق من الاتصال ثم أعد المحاولة." to "Could not delete the support photos and voice notes. Check the connection and try again.",
    )

    fun shown(message: String?, ar: Boolean): String {
        val m = message?.trim().orEmpty()
        val arabic = m.any { it in '\u0600'..'\u06FF' }
        if (m.isNotEmpty() && arabic == ar) return m
        if (!ar && arabic) ENGLISH[m]?.let { return it }
        return if (ar) "تعذر حذف الحساب الآن. حاول مجددًا بعد قليل." else "Could not delete the account now. Try again shortly."
    }
}

/** نصوص تجارية تقرأ قيم العرض وحالة الحساب كما تصل، من دون قيم بديلة في العميل. */
internal object CustomerCommerceCopy {
    fun offerSummary(offer: PublicOffer): String {
        val currencyLabel = Money.label(offer.currency)
        return if (LocaleManager.isArabic())
            "${Money.format(offer.priceMinor)} $currencyLabel لمدة ${ArabicCount.days(offer.subscriptionDays)}"
        else
            "${Money.format(offer.priceMinor)} $currencyLabel for ${ArabicCount.days(offer.subscriptionDays)}"
    }

    fun trialPresentation(snapshot: SubscriptionSnapshot?): CustomerTrialPresentation = when {
        snapshot == null -> CustomerTrialPresentation(
            detail = if (LocaleManager.isArabic()) "حدّث حالة الاشتراك لمعرفة ما إذا كانت التجربة متاحة لحسابك." else "Refresh the subscription status to see whether a trial is available for your account.",
            canStart = false,
        )
        snapshot.state == LicenseState.TRIAL -> CustomerTrialPresentation(
            detail = snapshot.trialUntil?.let {
                if (LocaleManager.isArabic()) "تجربتك فعّالة حتى ${formatSaudiDate(it)} بتوقيت المملكة العربية السعودية."
                else "Your trial is active until ${formatSaudiDate(it)} Saudi time."
            } ?: (if (LocaleManager.isArabic()) "تجربتك فعّالة. حدّث حالة الوصول لعرض تاريخ انتهائها." else "Your trial is active. Refresh the access status to see its end date."),
            canStart = false,
        )
        snapshot.trialEnabled == false -> CustomerTrialPresentation(
            detail = if (LocaleManager.isArabic()) "لا تتوفر تجربة لحسابك حاليًا." else "No trial is available for your account currently.",
            canStart = false,
        )
        snapshot.trialEligible == false -> CustomerTrialPresentation(
            detail = if (LocaleManager.isArabic()) "لا يتوفر لهذا الحساب استحقاق تجربة جديدة." else "This account is not eligible for a new trial.",
            canStart = false,
        )
        snapshot.trialEnabled != true || snapshot.trialEligible != true || (snapshot.trialDays ?: 0) <= 0 ->
            CustomerTrialPresentation(
                detail = if (LocaleManager.isArabic()) "لا نستطيع تأكيد تفاصيل التجربة لحسابك الآن. حدّث الحالة ثم أعد المحاولة." else "We cannot confirm your account's trial details now. Refresh the status and try again.",
                canStart = false,
            )
        else -> CustomerTrialPresentation(
            // The trial starts by itself after sign-in when the account may have one (LoginScreen autoTrial,
            // AccessGap.trialWaiting); this button is for when that did not happen.
            detail = if (LocaleManager.isArabic()) "تجربة لمدة ${ArabicCount.days(snapshot.trialDays)}. تبدأ وحدها بعد تسجيل الدخول متى أمكن، أو اضغط «ابدأ التجربة» لتبدأها الآن." else "A ${ArabicCount.days(snapshot.trialDays)} trial. It starts by itself after you sign in when it can, or press «Start the trial» to start it now.",
            canStart = true,
        )
    }
}

private data class LicenseStatePresentation(val label: String, val isOperational: Boolean)

private fun licenseStatePresentation(state: LicenseState): LicenseStatePresentation {
    val ar = LocaleManager.isArabic()
    return when (state) {
        LicenseState.ACTIVE -> LicenseStatePresentation(if (ar) "اشتراك فعّال" else "Active subscription", true)
        LicenseState.TRIAL -> LicenseStatePresentation(if (ar) "تجربة فعّالة" else "Active trial", true)
        LicenseState.PENDING -> LicenseStatePresentation(if (ar) "بانتظار تفعيل الوصول" else "Awaiting access activation", false)
        LicenseState.EXPIRED -> LicenseStatePresentation(if (ar) "انتهى الوصول" else "Access has ended", false)
        LicenseState.DEVICE_MISMATCH -> LicenseStatePresentation(if (ar) "حسابك مفعّل على جهاز آخر؛ سجّل الدخول هنا لنقله" else "Your account is active on another device; sign in here to move it", false)
        LicenseState.BANNED -> LicenseStatePresentation(if (ar) "لا يمكن استخدام الحساب حاليًا" else "The account cannot be used currently", false)
        LicenseState.REJECTED -> LicenseStatePresentation(if (ar) "لا يمكن استخدام الحساب حاليًا" else "The account cannot be used currently", false)
        LicenseState.UNREGISTERED -> LicenseStatePresentation(if (ar) "أكمل بيانات حسابك" else "Complete your account details", false)
    }
}

private fun subscriptionRequestError(error: Throwable?): String {
    val ar = LocaleManager.isArabic()
    return when (error?.message) {
        "انتهت الجلسة؛ سجّل الدخول من جديد" -> if (ar) "انتهت الجلسة؛ سجّل الدخول من جديد ثم أعد التحقق." else "Your session ended; sign in again, then re-verify."
        "تحقق من الترخيص والجهاز قبل المتابعة" -> if (ar) "لا يمكن تأكيد الحساب على هذا الجهاز." else "The account cannot be confirmed on this device."
        "الحساب مرتبط بجهاز آخر" -> if (ar) "الحساب مرتبط بجهاز آخر" else "The account is linked to another device."
        "تم حظر أو رفض الحساب" -> if (ar) "تم حظر أو رفض الحساب" else "The account has been banned or rejected."
        "يلزم تحديث التطبيق قبل استخدام الخدمة" -> if (ar) "يلزم تحديث التطبيق قبل استخدام الخدمة" else "The app must be updated before using the service."
        else -> if (ar) "تعذر تأكيد حالة الوصول. تحقق من الاتصال ثم أعد المحاولة." else "Could not confirm the access status. Check the connection and try again."
    }
}

private fun directCodeError(error: Throwable?): String {
    val ar = LocaleManager.isArabic()
    return when (error?.message) {
        "الرمز غير صحيح أو استُخدم مسبقًا" -> if (ar) "رمز التفعيل غير صحيح أو استُخدم مسبقًا. راجعه ثم أعد المحاولة." else "The activation code is incorrect or already used. Check it and try again."
        "محاولات كثيرة؛ يرجى الانتظار قبل المحاولة مجددًا" -> if (ar) "محاولات كثيرة؛ انتظر قليلًا ثم أعد المحاولة." else "Too many attempts; wait a little, then try again."
        "هذا الحساب مرتبط بجهاز آخر" -> if (ar) "نُقل حسابك إلى جهاز آخر. سجّل الدخول هنا مجددًا لنقله إلى هذا الجهاز." else "Your account moved to another device. Sign in here again to move it to this device."
        "انتهت الجلسة؛ سجّل الدخول من جديد" -> if (ar) "انتهت الجلسة؛ سجّل الدخول من جديد ثم أعد إرسال رمز التفعيل." else "Your session ended; sign in again, then resend the activation code."
        else -> if (ar) "تعذر إرسال رمز التفعيل. تحقق من الرمز والاتصال ثم أعد المحاولة." else "Could not send the activation code. Check the code and the connection, then try again."
    }
}
