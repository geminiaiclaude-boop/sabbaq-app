package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import app.sabbaq.admin.AdminRepository
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch

/** Each referrer by month (0145, audit 20 §8.8): invited, paid, refused as fraud and the days earned; a mostly refused one in red. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminReferralReport(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var months by remember { mutableIntStateOf(3) }
    var rows by remember { mutableStateOf<List<AdminRepository.ReferrerMonth>?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(months, reload) {
        AdminRepository.referralReport(months).fold({ rows = it; message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل تقرير المُحيلين." else "Could not load the referrers report.")
        })
    }
    SabbaqCard(title = stringResource(R.string.ad_ref_report), subtitle = stringResource(R.string.ad_ref_report_sub)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 3, 6, 12).forEach { m -> app.sabbaq.ui.SabbaqChip(selected = months == m, onClick = { months = m }, label = { Text(stringResource(R.string.ad_ref_report_months, m)) }) }
        }
        val list = rows
        if (list != null && list.isEmpty()) Text(stringResource(R.string.ad_ref_report_none), style = MaterialTheme.typography.bodySmall)
        list?.groupBy { it.month }?.forEach { (month, group) ->
            Text(month, style = MaterialTheme.typography.titleSmall)
            group.forEach { r ->
                Text(stringResource(R.string.ad_ref_report_line, r.name ?: "—", r.code ?: "—", r.invited, r.rewarded, r.refused, r.days),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (r.suspicious) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary)
    }
}

/** «الإحالات والمكافآت»: on/off, reward days, claim window, totals and the top referrers. */
@Composable
internal fun AdminReferralCard(session: AdminSession, onOpenDriver: (String) -> Unit = {}) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<AdminRepository.ReferralSettings?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    // A notice in its own tone (audit 20 M-05: the line was always red, and a save said nothing).
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    // The settings waiting for the administrator's yes: every new referral follows them.
    var confirmSave by remember { mutableStateOf<Triple<Boolean, Int, Int>?>(null) }
    var enabled by remember { mutableStateOf(true) }
    var days by remember { mutableStateOf("") }
    var window by remember { mutableStateOf("") }

    fun show(s: AdminRepository.ReferralSettings) { state = s; enabled = s.enabled; days = s.rewardDays.toString(); window = s.claimWindowDays.toString() }

    LaunchedEffect(reload) {
        busy = true
        AdminRepository.referralSettings().fold({ show(it); message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل إعدادات الإحالات." else "Could not load the referral settings.")
        })
        busy = false
    }

    SabbaqCard(title = stringResource(app.sabbaq.R.string.ref_nav),
        modifier = Modifier.testTag("admin-referrals")) {
        state?.let { s ->
            Text(stringResource(R.string.ad_referrals_rewards_paid_rejected_as, s.claims, s.rewarded, s.rejected),
                style = MaterialTheme.typography.labelMedium)
            // The share refused as fraud (same phone, device or person), and the twenty the server ranks (audit 20 M-05).
            if (s.claims > 0) Text(stringResource(R.string.ad_referrals_refused_share, s.rejected * 100 / s.claims),
                style = MaterialTheme.typography.bodySmall,
                color = if (s.rejected * 100 / s.claims >= 30) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            // A referrer opens their page (Gemini 279 #202); a server before 0193 sends no id and the row stays text.
            s.top.forEach { t ->
                val line = "${t.name} (${t.code}): ${t.rewarded}/${t.invited}"
                if (t.id != null) TextButton(onClick = { onOpenDriver(t.id) }, modifier = Modifier.testTag("admin-ref-top-${t.code}")) {
                    Text(line, style = MaterialTheme.typography.bodySmall)
                } else Text(line, style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ad_accept_new_referrals), modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = state != null && !busy, modifier = Modifier.testTag("admin-ref-enabled"))
        }
        AdminField(stringResource(R.string.ad_reward_days_per_paid_referral), days, { days = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = state != null && !busy)
        AdminField(stringResource(R.string.ad_days_after_sign_up_to), window, { window = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = state != null && !busy)
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_save_referral_settings), enabled = state != null && !busy, busy = busy,
            modifier = Modifier.testTag("admin-ref-save"), onClick = {
                val d = app.sabbaq.admin.AdminInputs.normalizeDigits(days).trim().toIntOrNull()
                val w = app.sabbaq.admin.AdminInputs.normalizeDigits(window).trim().toIntOrNull()
                if (d == null || d !in 1..90 || w == null || w !in 1..30) {
                    message = failure(if (ar) "أيام المكافأة بين 1 و90، والمهلة بين 1 و30." else "Reward days 1–90, window 1–30.")
                    return@SabbaqButton
                }
                confirmSave = Triple(enabled, d, w)
            })
        confirmSave?.let { (on, d, w) ->
            val s = state
            AdminConfirm(if (ar) "حفظ إعدادات الإحالات؟" else "Save the referral settings?",
                buildList {
                    if (s != null && s.enabled != on) add(if (ar) (if (on) "تُقبل الإحالات الجديدة." else "تتوقف الإحالات الجديدة.") else (if (on) "New referrals are accepted." else "New referrals stop."))
                    if (s != null && s.rewardDays != d) add(if (ar) "أيام المكافأة: ${s.rewardDays} ← $d" else "Reward days: ${s.rewardDays} ← $d")
                    if (s != null && s.claimWindowDays != w) add(if (ar) "المهلة: ${s.claimWindowDays} ← $w" else "Window: ${s.claimWindowDays} ← $w")
                }.ifEmpty { listOf(if (ar) "لا شيء يتغير." else "Nothing changes.") }.joinToString("\n"),
                if (ar) "حفظ" else "Save", onConfirm = {
                    confirmSave = null
                    scope.launch {
                        busy = true
                        AdminRepository.saveReferralSettings(on, d, w).fold({ show(it); message = success(if (ar) "حُفظت إعدادات الإحالات." else "The referral settings were saved.") }, {
                            message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.")
                        })
                        busy = false
                    }
                }, onDismiss = { confirmSave = null }, destructive = true)
        }
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}
