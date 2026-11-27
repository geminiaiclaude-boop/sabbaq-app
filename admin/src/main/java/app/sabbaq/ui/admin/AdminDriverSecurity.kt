package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AdminSecurity
import app.sabbaq.admin.BlockInfo
import app.sabbaq.admin.LinkedAccounts
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone
import kotlinx.coroutines.launch

/**
 * A driver's sign-in and identity (audit 14 §8.1, 8.3–8.5, 0137): sign them out everywhere without blocking, move
 * them to a new number, why the account is refused (digest by digest, with the other blocked accounts behind each,
 * and lifting one), and the other accounts on the same phone, device, fingerprint or number.
 */
@Composable
internal fun AdminDriverSecurityCard(session: AdminSession, driverId: String, name: String, onChanged: () -> Unit) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var block by remember(driverId) { mutableStateOf<Result<BlockInfo>?>(null) }
    var linked by remember(driverId) { mutableStateOf<Result<LinkedAccounts>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<String?>(null) }
    var reason by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var verified by remember { mutableStateOf(false) }
    var digest by remember { mutableStateOf<String?>(null) }
    val full = session.role == AdminRoles.FULL
    val signOut = AdminRoles.can(session.role, AdminRoles.Ability.SIGN_OUT)
    val links = AdminRoles.can(session.role, AdminRoles.Ability.LINKED_ACCOUNTS)

    LaunchedEffect(driverId, reload) {
        if (full) block = AdminRepository.blockInfo(driverId)
        if (links) linked = AdminRepository.linkedAccounts(driverId)
    }

    fun run(done: String, failed: String, call: suspend () -> Result<*>) {
        scope.launch {
            busy = true
            call().fold(
                onSuccess = { AdminToast.show(success(done)); reload++; onChanged() },
                onFailure = { AdminToast.show(session.failureOf(it, failed)) },
            )
            busy = false
        }
    }

    if (!signOut && !full && !links) return
    SabbaqCard(title = stringResource(R.string.ad_sec_title), modifier = Modifier.testTag("admin-driver-security")) {
        if (signOut || full) {
            AdminField(stringResource(R.string.ad_sec_reason), reason, { reason = it.take(200) }, enabled = !busy)
        }
        if (signOut) SabbaqButton(stringResource(R.string.ad_sec_sign_out), style = SabbaqButtonStyle.Secondary, enabled = !busy,
            modifier = Modifier.testTag("admin-sign-out-driver"), onClick = { ask = "sign_out" })
        if (full) {
            AdminField(stringResource(R.string.ad_sec_new_phone), phone, { phone = it.take(20) }, enabled = !busy)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = verified, onCheckedChange = { verified = it }, enabled = !busy)
                Text(stringResource(R.string.ad_sec_verified), style = MaterialTheme.typography.bodySmall)
            }
            SabbaqButton(stringResource(R.string.ad_sec_change_phone), style = SabbaqButtonStyle.Secondary, enabled = !busy && phone.isNotBlank(),
                modifier = Modifier.testTag("admin-change-phone"), onClick = { ask = "phone" })
        }

        if (full) block?.let { r ->
            HorizontalDivider()
            Text(stringResource(R.string.ad_sec_block_title), style = MaterialTheme.typography.titleSmall)
            r.fold(
                onSuccess = { b ->
                    if (b.matches.isEmpty()) Text(stringResource(if (b.refused) R.string.ad_sec_refused_no_digest else R.string.ad_sec_no_block),
                        style = MaterialTheme.typography.bodySmall)
                    b.matches.forEach { m ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            AdminFact(AdminSecurity.kindLabel(m.kind, ar), m.digest.take(12) + "…", ltr = true)
                            m.reason?.let { AdminFact(stringResource(R.string.ad_sec_block_reason), it) }
                            if (m.others.isNotEmpty()) AdminFact(stringResource(R.string.ad_sec_block_others),
                                m.others.joinToString("، ") { it.name ?: it.id.take(8) })
                            SabbaqButton(stringResource(R.string.ad_sec_unblock_digest), style = SabbaqButtonStyle.Secondary,
                                enabled = !busy && reason.isNotBlank(), fillWidth = false, onClick = { digest = m.digest; ask = "digest" })
                        }
                    }
                    if (b.matches.isNotEmpty() && reason.isBlank()) Text(stringResource(R.string.ad_sec_reason_needed),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                onFailure = { SabbaqMessage(stringResource(R.string.ad_sec_load_failed), tone = SabbaqTone.Error) },
            )
        }

        if (links) linked?.let { r ->
            HorizontalDivider()
            Text(stringResource(R.string.ad_sec_linked_title), style = MaterialTheme.typography.titleSmall)
            r.fold(
                onSuccess = { l ->
                    if (AdminSecurity.fingerprintWarning(l)) SabbaqMessage(stringResource(R.string.ad_sec_fingerprints_warning, l.fingerprints + l.pastCap), tone = SabbaqTone.Error)
                    if (l.accounts.isEmpty()) Text(stringResource(R.string.ad_sec_no_linked), style = MaterialTheme.typography.bodySmall)
                    l.accounts.forEach { a ->
                        AdminFact(a.name ?: a.id.take(8), a.links.joinToString("، ") { AdminSecurity.linkLabel(it, ar) } +
                            (a.status?.let { " · $it" } ?: ""))
                    }
                },
                onFailure = { SabbaqMessage(stringResource(R.string.ad_sec_load_failed), tone = SabbaqTone.Error) },
            )
        }
    }

    when (ask) {
        "sign_out" -> AdminConfirm(stringResource(R.string.ad_sec_sign_out), stringResource(R.string.ad_sec_sign_out_q, name),
            stringResource(R.string.ad_sec_sign_out), onConfirm = {
                ask = null
                run(stringResource0(ar, "سُجّل خروج $name من كل الجوالات.", "$name was signed out on every phone."),
                    stringResource0(ar, "تعذر تسجيل الخروج.", "Could not sign out.")) { AdminRepository.signOutDriver(driverId, reason) }
            }, onDismiss = { ask = null })
        "phone" -> AdminConfirm(stringResource(R.string.ad_sec_change_phone), stringResource(R.string.ad_sec_change_phone_q, name, phone),
            stringResource(R.string.ad_sec_change_phone), onConfirm = {
                ask = null
                run(stringResource0(ar, "تغيّر رقم $name، وسُجّل خروجه ليدخل بالرقم الجديد.", "$name's number was changed; they sign in again with it."),
                    stringResource0(ar, "تعذر تغيير الرقم.", "Could not change the number.")) {
                    AdminRepository.changeDriverPhone(driverId, phone, verified).onSuccess { phone = ""; verified = false }
                }
            }, onDismiss = { ask = null }, destructive = true)
        "digest" -> AdminConfirm(stringResource(R.string.ad_sec_unblock_digest), stringResource(R.string.ad_sec_unblock_digest_q),
            stringResource(R.string.ad_sec_unblock_digest), onConfirm = {
                ask = null
                val d = digest ?: return@AdminConfirm
                run(stringResource0(ar, "رُفع الحظر عن هذه البصمة.", "That digest's block was lifted."),
                    stringResource0(ar, "تعذر رفع الحظر عن البصمة.", "Could not lift that digest's block.")) { AdminRepository.unblockDigest(d, reason) }
            }, onDismiss = { ask = null }, destructive = true)
    }
}

/** Words built in an event, outside the composition (the panel's rule for texts made on a tap). */
private fun stringResource0(ar: Boolean, arabic: String, english: String) = if (ar) arabic else english
