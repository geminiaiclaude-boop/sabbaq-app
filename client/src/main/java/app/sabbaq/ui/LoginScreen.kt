package app.sabbaq.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** مراحل محلية للعرض فقط؛ الجلسة والـ lease يظلان حصرًا داخل SupabaseClient. */
internal enum class AuthJourney {
    Idle,
    Authenticating,
    CheckingRole,
    CheckingLicense,
    AwaitingAccess,
    StartingTrial,
    ActivatingCode,
    /** Signed in, but the account is bound to another device; offer to move it here. */
    DeviceTransfer
}

/** The phone sign-in's pages (0060): the number, then sign in (registered) or sign up (new). */
internal enum class PhoneStage { Enter, SignIn, SignUp }

/**
 * The sign-in journey that must outlive the screen: MainActivity declares no configChanges, so a rotation or a language
 * switch recreated the screen and its plain remember dropped a driver in the middle of a check or of the device move
 * back to the empty form, with the session still set. The journey, the move's session and the coroutines that drive
 * them live here (one per activity, from MainActivity's ViewModelProvider); the session token stays in memory, never
 * in a saved bundle.
 */
class LoginFlowModel : androidx.lifecycle.ViewModel() {
    internal var journey by mutableStateOf(AuthJourney.Idle)
    /** A transfer-approval check is on its way. */
    internal var confirmingPaid = false
    var googleFlow by mutableStateOf(false)
    var transferToken by mutableStateOf<String?>(null)
    var transferDeviceId by mutableStateOf<String?>(null)
    var transferring by mutableStateOf(false)
    var transferError by mutableStateOf<String?>(null)
    var transferLimitReached by mutableStateOf(false)
    var errorMessage by mutableStateOf<String?>(null)
    // What the screen's network calls write: held here, where the call lives, so a rotation mid-call does not lose the
    // answer in a composition that is gone (audit A5-03: the automatic trial never started after a rotation).
    var infoMessage by mutableStateOf<String?>(null)
    var offerErrorMessage by mutableStateOf<String?>(null)
    var offer by mutableStateOf<PublicOffer?>(null)
    var loadingOffer by mutableStateOf(false)
    var activationError by mutableStateOf<String?>(null)
    var autoTrial by mutableStateOf(false)
    internal var infoSeeded = false
    val scope: kotlinx.coroutines.CoroutineScope get() = viewModelScope

    /** A finished sign-in leaves nothing for the next visit to the page. */
    fun reset() {
        journey = AuthJourney.Idle; googleFlow = false; transferToken = null; transferDeviceId = null
        transferring = false; transferError = null; transferLimitReached = false; errorMessage = null
        infoMessage = null; offerErrorMessage = null; offer = null; loadingOffer = false; activationError = null
        autoTrial = false; infoSeeded = false
    }
}

@Composable
fun LoginScreen(
    onLoginSuccess: () -> Unit,
    /**
     * The administration app's sign-in (owner, 2026-11-23): only an administrator's account enters, with no licence,
     * trial or device binding; any other account is signed out again with the reason. The drivers' app never sets it.
     */
    adminSignIn: Boolean = false,
    initialIntent: AccessIntent = AccessIntent.None,
    /** Why the driver is here when the app sent them (a resume the server refused). */
    initialInfo: String? = null,
    // Always the activity's own (audit 04 4.2): a default made here lived outside any ViewModelStore and was never cleared.
    flow: LoginFlowModel,
) {
    val context = LocalContext.current
    val scope = flow.scope
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val phoneFocus = remember { FocusRequester() }
    val nameFocus = remember { FocusRequester() }

    // The number, then the sign-in page (registered) or the sign-up page (new), 0060; no SMS code.
    var phone by rememberSaveable { mutableStateOf("") }
    var phoneStage by rememberSaveable { mutableStateOf(PhoneStage.Enter) }
    var driverName by rememberSaveable { mutableStateOf("") }
    // The password never survives the screen; «forgot» asks for the administration's six-digit code (0060).
    var password by remember { mutableStateOf("") }
    var passwordValidationRequested by remember { mutableStateOf(false) }
    var resetCode by remember { mutableStateOf("") }
    var forgot by remember { mutableStateOf(false) }
    var phoneValidationRequested by remember { mutableStateOf(false) }
    var nameValidationRequested by remember { mutableStateOf(false) }
    var errorMessage by flow::errorMessage
    // Seeded once in an effect, not while composing (audit 04 4.2).
    LaunchedEffect(flow) { if (!flow.infoSeeded) { flow.infoSeeded = true; flow.infoMessage = initialInfo } }
    var infoMessage by flow::infoMessage
    var offerErrorMessage by flow::offerErrorMessage
    var offer by flow::offer
    var loadingOffer by flow::loadingOffer
    var journey by flow::journey
    // Which sign-in method owns the current busy state, so only its button shows progress.
    var googleFlow by flow::googleFlow
    var activationCode by rememberSaveable { mutableStateOf("") }
    var activationValidationRequested by remember { mutableStateOf(false) }
    var activationError by flow::activationError
    // The driver's choice before signing in (trial / subscribe / existing subscription).
    var accessIntent by rememberSaveable { mutableStateOf(initialIntent) }
    val knownSubscriber = remember { Settings.knownSubscriber }
    // Set when a new driver signs in with a trial on offer; the trial then starts by itself.
    var autoTrial by flow::autoTrial

    // Device move: kept only for the signed-in session that hit «مرتبط بجهاز آخر».
    var transferToken by flow::transferToken
    var transferDeviceId by flow::transferDeviceId
    var transferring by flow::transferring
    var transferError by flow::transferError
    var transferLimitReached by flow::transferLimitReached

    val isBusy = journey != AuthJourney.Idle && journey != AuthJourney.AwaitingAccess &&
        journey != AuthJourney.DeviceTransfer
    val awaitingAccess = journey == AuthJourney.AwaitingAccess ||
        journey == AuthJourney.StartingTrial || journey == AuthJourney.ActivatingCode
    // The owner's sequence (2026-11-03): welcome, then sign-in straight away; no choice page first.
    val choosing = false
    // Back steps back through the form only (audit A5-01): from «forgot» to the password, from the password page to the
    // number, from a chosen intent to none. Otherwise it reaches the app shell, where two presses leave; it swallowed
    // every press before, so a driver on this screen could not leave the app.
    val backStep = !isBusy && !knownSubscriber && !awaitingAccess && journey != AuthJourney.DeviceTransfer &&
        (forgot || phoneStage != PhoneStage.Enter || accessIntent != AccessIntent.None)
    BackHandler(enabled = backStep) {
        when {
            forgot -> { forgot = false; resetCode = "" }
            phoneStage != PhoneStage.Enter -> { phoneStage = PhoneStage.Enter; password = ""; passwordValidationRequested = false }
            else -> accessIntent = AccessIntent.None
        }
    }

    fun hideKeyboard() {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    fun clearPhoneInput() {
        phone = ""
        phoneStage = PhoneStage.Enter
        driverName = ""
        password = ""
        passwordValidationRequested = false
        resetCode = ""
        forgot = false
        phoneValidationRequested = false
        nameValidationRequested = false
    }

    fun resetMessages() {
        errorMessage = null
        infoMessage = null
    }

    fun abandonAccess() {
        transferToken = null
        transferDeviceId = null
        transferError = null
        transferLimitReached = false
        activationCode = ""
        activationError = null
        activationValidationRequested = false
        offer = null
        offerErrorMessage = null
        loadingOffer = false
        clearPhoneInput()
        SupabaseClient.clearSession()
        journey = AuthJourney.Idle
    }

    fun completeLogin() {
        // لا تقبل نتيجة RPC وحدها؛ لا انتقال قبل أن تكون المهلة الذاكرية صالحة الآن.
        if (!SupabaseClient.hasValidLicense()) {
            SupabaseClient.clearSession()
            errorMessage = context.getString(R.string.login_err_access_confirm)
            journey = AuthJourney.Idle
            return
        }
        // A fresh sign-in never starts monitoring by itself; a driver who left it on gets it
        // back through the service, which re-checks the license before re-opening the gate.
        if (!Settings.monitoringWanted) Settings.isActive = false
        KeeperService.resumeIfWanted(context)
        // A paid subscription on this device hides the free-trial choice on later sign-ins.
        if (SupabaseClient.subscriptionSnapshot()?.state == LicenseState.ACTIVE) Settings.knownSubscriber = true
        activationCode = ""
        clearPhoneInput()
        journey = AuthJourney.Idle
        onLoginSuccess()
    }

    /**
     * A signed-in driver without access (trial used up, subscription ended, or no trial offered)
     * enters the app as the reference app lets them: the work page then shows «انتهى اشتراكك»
     * with the ways to subscribe, and the engine stays off until the server grants access.
     */
    fun enterWithoutAccess() {
        Settings.isActive = false
        activationCode = ""
        clearPhoneInput()
        journey = AuthJourney.Idle
        onLoginSuccess()
    }

    /** An administrator in the administration app: kept signed in for its next start, no licence asked. */
    fun completeAdminLogin() {
        AndroidSettings.Secure.getString(context.contentResolver, AndroidSettings.Secure.ANDROID_ID)
            ?.takeIf { it.isNotBlank() }?.let { SupabaseClient.persistAdminSession(it) }
        clearPhoneInput()
        journey = AuthJourney.Idle
        onLoginSuccess()
    }

    suspend fun refreshPublicOffer() {
        loadingOffer = true
        offerErrorMessage = null
        SupabaseClient.fetchPublicOffer().fold(
            onSuccess = { offer = it },
            onFailure = {
                offer = null
                offerErrorMessage = context.getString(R.string.login_err_offer_details)
            }
        )
        loadingOffer = false
    }

    // The public offer (trial length, price) feeds the choice cards before sign-in; the administration has none.
    LaunchedEffect(Unit) { if (offer == null && !adminSignIn) refreshPublicOffer() }

    /** The administration app: the server says whether this account is an administrator; nobody else enters. */
    fun checkAdmin(token: String) {
        journey = AuthJourney.CheckingRole
        scope.launch {
            try {
                val adminResult = SupabaseClient.isAdmin(token)
                when {
                    adminResult.isFailure -> {
                        SupabaseClient.clearSession()
                        errorMessage = context.getString(R.string.login_err_confirm_account)
                    }
                    adminResult.getOrThrow() -> completeAdminLogin()
                    else -> {
                        // Google sign-in made a server session (and a driver profile) for this account: the session
                        // ends on the server too; the profile stays, as for any account that signed in once.
                        SupabaseClient.revokeSession()
                        errorMessage = context.getString(R.string.login_err_not_admin)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SupabaseClient.clearSession()
                errorMessage = context.getString(R.string.login_err_confirm_account)
            } finally {
                if (journey == AuthJourney.CheckingRole) journey = AuthJourney.Idle
            }
        }
    }

    fun checkRoleAndLicense(token: String) {
        if (adminSignIn) return checkAdmin(token)
        journey = AuthJourney.CheckingLicense
        scope.launch {
            try {
                val deviceId = AndroidSettings.Secure.getString(
                    context.contentResolver,
                    AndroidSettings.Secure.ANDROID_ID
                )?.takeIf { it.isNotBlank() }
                if (deviceId == null) {
                    SupabaseClient.clearSession()
                    errorMessage = context.getString(R.string.login_err_identify_device)
                    return@launch
                }

                val licenseResult = SupabaseClient.checkLicenseAndBindDevice(token, deviceId)
                when {
                    licenseResult.getOrNull() == true -> completeLogin()
                    licenseResult.isSuccess -> {
                        // No access yet: a new driver's trial starts by itself and is celebrated;
                        // anyone else enters to the subscription page. The server decides access.
                        journey = AuthJourney.AwaitingAccess
                        refreshPublicOffer()
                        if (canStartTrial(SupabaseClient.subscriptionSnapshot(), offer)) autoTrial = true
                        else if (offer != null) enterWithoutAccess()
                    }
                    else -> {
                        val failure = licenseResult.exceptionOrNull()
                        if (failure is LicenseStateException && failure.state == LicenseState.DEVICE_MISMATCH) {
                            // Not a dead end: the signed-in owner can move the account here.
                            transferToken = token
                            transferDeviceId = deviceId
                            transferError = null
                            transferLimitReached = false
                            journey = AuthJourney.DeviceTransfer
                        } else {
                            SupabaseClient.clearSession()
                            errorMessage = licenseErrorMessage(context, failure)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SupabaseClient.clearSession()
                errorMessage = context.getString(R.string.login_err_account_access)
            } finally {
                if (journey != AuthJourney.AwaitingAccess && journey != AuthJourney.Idle &&
                    journey != AuthJourney.DeviceTransfer) {
                    journey = AuthJourney.Idle
                }
            }
        }
    }

    fun transferDeviceHere() {
        val token = transferToken ?: return
        val device = transferDeviceId ?: return
        if (transferring) return
        transferring = true
        transferError = null
        scope.launch {
            try {
                SupabaseClient.transferDevice(token, device).fold(
                    onSuccess = {
                        transferToken = null
                        transferDeviceId = null
                        checkRoleAndLicense(token)
                    },
                    onFailure = { failure ->
                        transferLimitReached = failure is DeviceTransferLimitException
                        transferError = when (failure) {
                            is DeviceTransferLimitException -> failure.retryAfter
                                ?.let { context.getString(R.string.login_err_transfer_limit_until, it) }
                                ?: context.getString(R.string.login_err_transfer_limit)
                            else -> failure.message ?: context.getString(R.string.login_err_transfer_generic)
                        }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                transferError = context.getString(R.string.login_err_transfer_retry)
            } finally {
                transferring = false
            }
        }
    }

    fun submitGoogle() {
        if (journey != AuthJourney.Idle) return
        hideKeyboard()
        resetMessages()
        journey = AuthJourney.Authenticating
        googleFlow = true
        scope.launch {
            try {
                val result = SupabaseClient.signInWithGoogle(context)
                if (result.isFailure) {
                    errorMessage = googleErrorMessage(context, result.exceptionOrNull())
                    return@launch
                }
                clearPhoneInput()
                checkRoleAndLicense(result.getOrThrow())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unexpected exception's message is English/internal text; never show it.
                SupabaseClient.clearSession()
                errorMessage = context.getString(R.string.login_err_google_runtime)
            } finally {
                if (journey == AuthJourney.Authenticating) journey = AuthJourney.Idle
            }
        }
    }

    fun androidId(): String? = AndroidSettings.Secure.getString(context.contentResolver, AndroidSettings.Secure.ANDROID_ID)
        ?.takeIf { it.isNotBlank() }

    /** «متابعة»: a registered number opens the sign-in page, a new one the sign-up page (0060). */
    fun continueWithPhone() {
        if (journey != AuthJourney.Idle) return
        phoneValidationRequested = true
        if (!SaudiLoginInput.isSupportedMobile(phone)) return
        hideKeyboard()
        resetMessages()
        journey = AuthJourney.Authenticating
        googleFlow = false
        scope.launch {
            try {
                val result = SupabaseClient.phoneRegistered(phone)
                if (result.isFailure) {
                    errorMessage = codedMessage(result.exceptionOrNull()) ?: context.getString(R.string.login_err_otp_send)
                    return@launch
                }
                // The administration app signs in existing accounts only: a new number is never an administrator.
                if (adminSignIn && !result.getOrThrow()) {
                    errorMessage = context.getString(R.string.login_err_not_admin)
                    return@launch
                }
                phoneStage = if (result.getOrThrow()) PhoneStage.SignIn else PhoneStage.SignUp
                nameValidationRequested = false
                passwordValidationRequested = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorMessage = SupabaseClient.phoneAccessMessage("server")
            } finally {
                if (journey == AuthJourney.Authenticating) journey = AuthJourney.Idle
            }
        }
    }

    /** «تسجيل الدخول» or «إنشاء الحساب»: the number and its password open the account from any phone. */
    fun enterWithPhone() {
        if (journey != AuthJourney.Idle || phoneStage == PhoneStage.Enter) return
        val signUp = phoneStage == PhoneStage.SignUp
        nameValidationRequested = signUp
        passwordValidationRequested = true
        if (signUp && driverName.trim().length < 2) return
        if (!SaudiLoginInput.isUsablePassword(password)) return
        if (forgot && resetCode.length != 6) return
        val deviceId = androidId()
        hideKeyboard()
        resetMessages()
        journey = AuthJourney.Authenticating
        googleFlow = false
        scope.launch {
            try {
                val result = SupabaseClient.phoneSignIn(phone, password, deviceId, if (signUp) driverName.trim() else null,
                    resetCode.takeIf { forgot && !signUp })
                password = ""
                resetCode = ""
                if (result.isFailure) {
                    val message = result.exceptionOrNull()?.message.orEmpty()
                    // The number changed hands between the check and now: show the page that fits it.
                    if ("[P-TAKEN]" in message) phoneStage = PhoneStage.SignIn
                    if ("[P-NOT-REGISTERED]" in message) phoneStage = PhoneStage.SignUp
                    errorMessage = codedMessage(result.exceptionOrNull()) ?: SupabaseClient.phoneAccessMessage("server")
                    return@launch
                }
                clearPhoneInput()
                checkRoleAndLicense(result.getOrThrow())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SupabaseClient.clearSession()
                errorMessage = SupabaseClient.phoneAccessMessage("server")
            } finally {
                if (journey == AuthJourney.Authenticating) journey = AuthJourney.Idle
            }
        }
    }

    fun startTrial() {
        if (journey != AuthJourney.AwaitingAccess || !canStartTrial(SupabaseClient.subscriptionSnapshot(), offer)) return
        hideKeyboard()
        activationError = null
        journey = AuthJourney.StartingTrial
        scope.launch {
            try {
                val result = SupabaseClient.startTrial()
                if (result.getOrNull() == true && SupabaseClient.hasValidLicense()) {
                    Celebrations.accessGranted(SupabaseClient.subscriptionSnapshot())
                    completeLogin()
                } else {
                    activationError = trialErrorMessage(context, result.exceptionOrNull())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                activationError = context.getString(R.string.login_err_trial_start)
            } finally {
                if (journey != AuthJourney.Idle) journey = AuthJourney.AwaitingAccess
            }
        }
    }

    LaunchedEffect(autoTrial) {
        if (autoTrial) { autoTrial = false; startTrial() }
    }

    fun submitActivationCode() {
        if (journey != AuthJourney.AwaitingAccess) return
        activationValidationRequested = true
        if (UiFormValidation.activationCodeError(activationCode) != null) return

        hideKeyboard()
        activationError = null
        journey = AuthJourney.ActivatingCode
        scope.launch {
            try {
                val redeemed = SupabaseClient.redeemCode(activationCode)
                activationCode = ""
                if (redeemed.getOrNull() != true) {
                    activationError = activationErrorMessage(context, redeemed.exceptionOrNull())
                    return@launch
                }
                val revalidated = SupabaseClient.revalidateLicense()
                if (revalidated.getOrNull() == true && SupabaseClient.hasValidLicense()) {
                    Celebrations.accessGranted(SupabaseClient.subscriptionSnapshot())
                    completeLogin()
                } else {
                    activationError = licenseErrorMessage(context, revalidated.exceptionOrNull())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                activationError = context.getString(R.string.login_err_code_confirm)
            } finally {
                if (journey != AuthJourney.Idle) journey = AuthJourney.AwaitingAccess
            }
        }
    }

    /** A bank transfer approved by the administration (0029): confirm the account and enter. */
    fun confirmPaidAccess() {
        // One check at a time (audit 04 4.3: every tap sent another licence request).
        if (journey != AuthJourney.AwaitingAccess || flow.confirmingPaid) return
        flow.confirmingPaid = true
        scope.launch {
            try {
                val revalidated = runCatching { SupabaseClient.revalidateLicense() }.getOrNull()
                if (revalidated?.getOrNull() == true && SupabaseClient.hasValidLicense()) {
                    Celebrations.accessGranted(SupabaseClient.subscriptionSnapshot())
                    completeLogin()
                } else {
                    activationError = licenseErrorMessage(context, revalidated?.exceptionOrNull())
                }
            } finally {
                flow.confirmingPaid = false
            }
        }
    }

    val phoneError = if (phoneValidationRequested && !SaudiLoginInput.isSupportedMobile(phone)) {
        stringResource(R.string.login_err_mobile_format)
    } else {
        null
    }
    val nameError = if (nameValidationRequested && driverName.trim().length < 2) stringResource(R.string.login_err_name) else null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 22.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 620.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                AuthBrandHero()
                SabbaqDepthContent(target = awaitingAccess, order = { if (it) 1 else 0 }, label = "auth-flow") { isPendingAccess ->
                    if (isPendingAccess) {
                        PendingAccessCard(
                            isBusy = isBusy,
                            journey = journey,
                            offer = offer,
                            loadingOffer = loadingOffer,
                            offerError = offerErrorMessage,
                            actionError = activationError,
                            activationCode = activationCode,
                            activationCodeError = if (activationValidationRequested) {
                                UiFormValidation.activationCodeError(activationCode)
                            } else {
                                null
                            },
                            showTrial = canStartTrial(SupabaseClient.subscriptionSnapshot(), offer),
                            intent = accessIntent,
                            onRetryOffer = {
                                if (!loadingOffer && journey == AuthJourney.AwaitingAccess) {
                                    scope.launch {
                                        refreshPublicOffer()
                                        // What the first answer would have done (audit 04 4.3): a driver with no trial
                                        // to start enters instead of staying on this card once the offer loads.
                                        if (canStartTrial(SupabaseClient.subscriptionSnapshot(), offer)) autoTrial = true
                                        else if (offer != null) enterWithoutAccess()
                                    }
                                }
                            },
                            onStartTrial = ::startTrial,
                            onActivationCodeChange = {
                                activationCode = UiFormValidation.normalizeActivationCode(it.take(128))
                                activationError = null
                            },
                            onActivateCode = ::submitActivationCode,
                            onPaidAccess = ::confirmPaidAccess,
                            onOpenPurchaseContact = { url ->
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                    .onFailure {
                                        activationError = context.getString(R.string.login_err_open_contact)
                                    }
                            },
                            onCancel = ::abandonAccess
                        )
                    } else if (journey == AuthJourney.DeviceTransfer) {
                        DeviceTransferCard(
                            busy = transferring,
                            error = transferError,
                            supportUrl = if (transferLimitReached) offer?.adminWhatsapp?.let { PurchaseLink.supportChatUrl(it) } else null,
                            onTransfer = ::transferDeviceHere,
                            onOpenSupport = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                            onCancel = ::abandonAccess,
                        )
                    } else SabbaqDepthContent(
                        // Two pages: first the choice, then a sign-in / sign-up page shaped by it.
                        target = choosing,
                        order = { if (it) 0 else 1 },
                        label = "access-step",
                    ) { onChoicePage ->
                    if (onChoicePage) Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        AccessChoiceCard(
                            offer = offer,
                            knownSubscriber = knownSubscriber,
                            selected = accessIntent,
                            onSelect = { accessIntent = it },
                        )
                        Text(stringResource(R.string.login_works_with), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SupportedPlatformsRow()
                    } else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (!adminSignIn) AccessIntentBanner(accessIntent, offer)
                        AuthenticationCard(
                            title = when {
                                adminSignIn -> stringResource(R.string.login_title_admin)
                                else -> when (accessIntent) {
                                AccessIntent.Trial -> stringResource(R.string.login_title_trial)
                                AccessIntent.Subscribe -> stringResource(R.string.login_title_subscribe)
                                else -> stringResource(R.string.login_title_signin)
                                }
                            },
                            phone = phone,
                            stage = phoneStage,
                            name = driverName,
                            phoneError = phoneError,
                            nameError = nameError,
                            serverError = errorMessage,
                            // A forced update is never a dead end: the button downloads and installs it (or opens the page).
                            onUpdate = if (errorMessage != null && SupabaseClient.appUpdateRequired) ({
                                infoMessage = context.getString(R.string.login_update_downloading)
                                scope.launch { startForcedUpdate(context) }
                            }) else null,
                            infoMessage = infoMessage,
                            isBusy = isBusy,
                            googleBusy = isBusy && googleFlow,
                            journey = journey,
                            phoneFocus = phoneFocus,
                            nameFocus = nameFocus,
                            onPhoneChange = {
                                if (phone != it && phoneStage != PhoneStage.Enter) phoneStage = PhoneStage.Enter
                                phone = it.take(32)
                                phoneValidationRequested = false
                                errorMessage = null
                            },
                            password = password,
                            passwordError = if (passwordValidationRequested && !SaudiLoginInput.isUsablePassword(password)) stringResource(R.string.login_err_password) else null,
                            resetCode = resetCode,
                            // A sign-in refused for a short code said nothing: the button did not answer at all.
                            resetError = passwordValidationRequested && forgot && resetCode.length != 6,
                            forgot = forgot && phoneStage == PhoneStage.SignIn,
                            onPasswordChange = { password = it.take(72); passwordValidationRequested = false; errorMessage = null },
                            onResetChange = { resetCode = SaudiLoginInput.resetCode(it); errorMessage = null },
                            onForgot = { forgot = !forgot; resetCode = ""; errorMessage = null },
                            onNameChange = {
                                driverName = it.take(80)
                                nameValidationRequested = false
                                errorMessage = null
                            },
                            onGoogle = ::submitGoogle,
                            onContinue = ::continueWithPhone,
                            onEnter = ::enterWithPhone,
                            onOtherNumber = {
                                phoneStage = PhoneStage.Enter
                                forgot = false
                                password = ""
                                resetCode = ""
                                errorMessage = null
                            },
                        )
                    }
                    }
                }
                Text(
                    stringResource(R.string.login_privacy_consent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SabbaqLegalLinks(showDeletion = false)
            }
        }
    }
}

@Composable
private fun AuthBrandHero() {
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
private fun AccessIntentBanner(intent: AccessIntent, offer: PublicOffer?) {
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
private fun AuthenticationCard(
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
private fun DeviceTransferCard(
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
private fun PendingAccessCard(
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

/** تطبيع واجهة فقط؛ يبقى التحقق الحاسم وتطبيع E.164 في NetworkInputValidator. */
internal object SaudiLoginInput {
    fun isSaudiMobile(value: String): Boolean {
        val compact = normalizeDigits(value).filterNot { it.isWhitespace() || it == '-' || it == '(' || it == ')' }
        return Regex("^(?:\\+9665|009665|9665|05|5)\\d{8}$").matches(compact)
    }

    /** A Saudi 05… or a Jordanian 07[789]… mobile, as the phone sign-in accepts (0060). */
    fun isSupportedMobile(value: String): Boolean {
        val compact = normalizeDigits(value).filterNot { it.isWhitespace() || it == '-' || it == '(' || it == ')' }
        return isSaudiMobile(value) || Regex("^(?:\\+9627|009627|9627|07)[789]\\d{7}$").matches(compact)
    }

    /** 6 to 72 characters, no space at either end: the server's rule for a phone sign-in password (0060). */
    fun isUsablePassword(value: String): Boolean = value.length in 6..72 && value.trim() == value

    fun otpDigits(value: String): String = normalizeDigits(value).filter(Char::isDigit)

    /**
     * The six-digit password reset code as typed, Arabic-Indic digits read as Latin: Kotlin's isDigit keeps «٣», which
     * the server never matches, so a code typed on an Arabic keyboard was refused.
     */
    fun resetCode(value: String): String = otpDigits(value).take(6)

    fun normalizeOtp(value: String): String = otpDigits(value)

    fun isSixDigitOtp(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.any { character ->
                character !in '0'..'9' && character !in '\u0660'..'\u0669' && character !in '\u06f0'..'\u06f9'
            }) {
            return false
        }
        return Regex("^\\d{6}$").matches(normalizeOtp(trimmed))
    }

    private fun normalizeDigits(value: String): String = buildString {
        value.forEach { character ->
            when (character) {
                in '0'..'9' -> append(character)
                in '\u0660'..'\u0669' -> append('0' + (character.code - '\u0660'.code))
                in '\u06f0'..'\u06f9' -> append('0' + (character.code - '\u06f0'.code))
                else -> append(character)
            }
        }
    }
}

private fun canStartTrial(snapshot: app.sabbaq.network.SubscriptionSnapshot?, offer: PublicOffer?): Boolean =
    snapshot?.trialEligible == true &&
        snapshot.trialEnabled == true &&
        offer?.trialEnabled == true &&
        offer.trialDays > 0

private fun formatOfferPrice(minor: Int, currency: String, sarLabel: String): String {
    val riyals = minor / 100
    val halalas = (minor % 100).toString().padStart(2, '0')
    val currencyLabel = if (currency.equals("SAR", ignoreCase = true)) sarLabel else Money.label(currency)
    return "$riyals.$halalas $currencyLabel"
}

private fun googleErrorMessage(context: Context, error: Throwable?): String {
    val msg = error?.message?.trim()
    if (!msg.isNullOrBlank()) {
        return msg
    }
    return context.getString(R.string.login_err_google_unknown)
}

/** A message already written for the driver, carrying its support code («… [OTP-EXPIRED]»), is shown as is. */
private fun codedMessage(error: Throwable?): String? = error?.message?.takeIf { Regex("""\[[A-Z0-9-]{3,24}]""").containsMatchIn(it) }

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

/** The forced update from the sign-in screen: the release this phone knows, downloaded and installed; else the download page. */
private suspend fun startForcedUpdate(context: Context) {
    val release = app.sabbaq.fleet.FleetRepository.release.value
    val started = release.state(app.sabbaq.BuildConfig.VERSION_CODE.toLong()) != app.sabbaq.core.UpdateState.NONE &&
        runCatching { app.sabbaq.fleet.ApkUpdater.update(context.applicationContext, release) }.getOrDefault(false)
    if (!started) PublicLinks.open(context, PublicLinks.DOWNLOAD)
}

private fun licenseErrorMessage(context: Context, error: Throwable?): String = when (error?.message) {
    "الحساب مرتبط بجهاز آخر" -> context.getString(R.string.login_err_device_other)
    "تم حظر أو رفض الحساب" -> context.getString(R.string.login_err_banned)
    "حساب السائق غير مكتمل؛ أعد تسجيل الدخول أو تواصل مع الإدارة" -> context.getString(R.string.login_err_incomplete_relogin)
    "حساب السائق غير مكتمل؛ تواصل مع الإدارة" -> context.getString(R.string.login_err_incomplete_admin)
    "يلزم تحديث التطبيق قبل استخدام الخدمة" -> updateRequiredMessage(context)
    else -> codedMessage(error) ?: context.getString(R.string.login_err_license_generic)
}

/**
 * What a failed trial start says. The texts it matched before were never produced by the network layer: its failures
 * carry CustomerErrorMessages text with a code in brackets ([REQ-429], [SRV-503]…) or the session texts below, and
 * all of them fell to the generic sentence.
 */
internal object TrialError {
    enum class Kind { CANNOT, RELOGIN, RATE, CODED, GENERIC }

    private val SESSION = setOf(
        "انتهت الجلسة؛ سجّل الدخول من جديد",
        "أعد تسجيل الدخول قبل بدء تجربتك.",
        "تحقق من الترخيص والجهاز قبل بدء التجربة",
    )

    fun kind(message: String?): Kind {
        val m = message?.trim().orEmpty()
        val code = Regex("""\[([A-Z0-9-]{3,24})]""").find(m)?.groupValues?.get(1)
        return when {
            m == "تعذر بدء التجربة" -> Kind.CANNOT
            m in SESSION -> Kind.RELOGIN
            m == "تم تجاوز حد المحاولات؛ يرجى الانتظار" || code == "REQ-429" || code?.contains("RATE") == true -> Kind.RATE
            code != null -> Kind.CODED
            else -> Kind.GENERIC
        }
    }
}

private fun trialErrorMessage(context: Context, error: Throwable?): String = when (TrialError.kind(error?.message)) {
    TrialError.Kind.CANNOT -> context.getString(R.string.login_err_trial_cannot)
    TrialError.Kind.RELOGIN -> context.getString(R.string.login_err_trial_relogin)
    TrialError.Kind.RATE -> context.getString(R.string.login_err_trial_rate)
    TrialError.Kind.CODED -> codedMessage(error) ?: context.getString(R.string.login_err_trial_generic2)
    TrialError.Kind.GENERIC -> context.getString(R.string.login_err_trial_generic2)
}

private fun activationErrorMessage(context: Context, error: Throwable?): String = when (error?.message) {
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
