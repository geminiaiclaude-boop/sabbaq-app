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

/** This phone's standing: whether access is confirmed here and the app version; the support code is in «معرّفك». */
@Composable
internal fun DeviceCard(leaseInMemory: Boolean, state: LicenseState?) {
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
internal fun HelpCard(onOpenSupport: (() -> Unit)?) {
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
internal fun PrivacyCard(identity: String?, onSignOut: (() -> Unit)?) {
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
internal fun CrashReportCard() {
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
internal fun DeleteAccountDialog(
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

/**
 * The account's own details (0096): the name the administration and colleagues see, the phone number a Google account
 * adds once, and, for a phone sign-in, a new password given with the current one.
 */
@Composable
internal fun AccountDetailsCard(profile: SupabaseClient.AccountProfile, onMessage: (String?, Boolean) -> Unit, onNameChanged: (String) -> Unit) {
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
internal fun SubscriptionHistoryCard() {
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
                    "refunded" -> (if (ar) "مسترد" else "Reversed") + (s(t, "note")?.let { " — $it" } ?: "")
                    "cancelled" -> if (ar) "ألغيته" else "You cancelled it"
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
internal fun ActivationCodeCard(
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

internal fun subscriptionRequestError(error: Throwable?): String {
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

internal fun directCodeError(error: Throwable?): String {
    val ar = LocaleManager.isArabic()
    return when (error?.message) {
        "الرمز غير صحيح أو استُخدم مسبقًا" -> if (ar) "رمز التفعيل غير صحيح أو استُخدم مسبقًا. راجعه ثم أعد المحاولة." else "The activation code is incorrect or already used. Check it and try again."
        "محاولات كثيرة؛ يرجى الانتظار قبل المحاولة مجددًا" -> if (ar) "محاولات كثيرة؛ انتظر قليلًا ثم أعد المحاولة." else "Too many attempts; wait a little, then try again."
        "هذا الحساب مرتبط بجهاز آخر" -> if (ar) "نُقل حسابك إلى جهاز آخر. سجّل الدخول هنا مجددًا لنقله إلى هذا الجهاز." else "Your account moved to another device. Sign in here again to move it to this device."
        "انتهت الجلسة؛ سجّل الدخول من جديد" -> if (ar) "انتهت الجلسة؛ سجّل الدخول من جديد ثم أعد إرسال رمز التفعيل." else "Your session ended; sign in again, then resend the activation code."
        else -> if (ar) "تعذر إرسال رمز التفعيل. تحقق من الرمز والاتصال ثم أعد المحاولة." else "Could not send the activation code. Check the code and the connection, then try again."
    }
}
