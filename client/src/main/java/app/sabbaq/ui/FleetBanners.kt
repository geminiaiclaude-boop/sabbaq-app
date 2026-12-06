package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.BuildConfig
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.core.UpdateState
import app.sabbaq.fleet.ApkUpdater
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.fleet.FloatingBubble

/** The updater's internal failure codes (ApkUpdater), in the driver's words; never the code itself. */
internal object UpdateFailure {
    enum class Kind(val downloadPage: Boolean) { NETWORK(false), FILE(true), SIGNATURE(true), NOT_NEWER(false) }

    fun of(reason: String): Kind = when {
        reason in setOf("size_mismatch", "hash_mismatch", "too_large", "not_an_apk", "version_mismatch") -> Kind.FILE
        reason in setOf("signature_mismatch", "other_package") -> Kind.SIGNATURE
        reason == "not_newer" -> Kind.NOT_NEWER
        else -> Kind.NETWORK
    }
}

/** The administration's maintenance notice (audit 31-17): what is happening, and that accepting goes on. */
@Composable
internal fun MaintenanceBanner(modifier: Modifier = Modifier) {
    val notice by app.sabbaq.fleet.MaintenanceNotice.notice.collectAsState()
    val n = notice ?: return
    val text = (if (LocaleManager.isArabic()) n.messageAr else n.messageEn).ifEmpty { n.messageAr.ifEmpty { n.messageEn } }
    SabbaqCard(title = stringResource(R.string.maint_title), subtitle = stringResource(R.string.maint_keeps_working),
        modifier = modifier.testTag("maintenance-notice")) {
        Text(text, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium)
    }
}

/**
 * The published release on the dashboard: a newer version is offered with one button; below the
 * administration's minimum the card says accepting has stopped until the update is installed.
 */
@Composable
internal fun UpdateBanner(modifier: Modifier = Modifier) {
    val release by FleetRepository.release.collectAsState()
    val progress by ApkUpdater.progress.collectAsState()
    val state = release.state(BuildConfig.VERSION_CODE.toLong())
    if (state == UpdateState.NONE) return
    val context = LocalContext.current
    val required = state == UpdateState.REQUIRED
    val notes = if (LocaleManager.isArabic()) release.notesAr else release.notesEn
    SabbaqCard(
        title = stringResource(if (required) R.string.upd_required_t else R.string.upd_available_t),
        subtitle = stringResource(if (required) R.string.upd_required_b else R.string.upd_available_b, release.latestName),
        modifier = modifier.testTag(if (required) "update-required" else "update-available"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (notes.isNotBlank()) Text(notes, style = MaterialTheme.typography.bodyMedium)
            when (val p = progress) {
                is ApkUpdater.State.Downloading -> {
                    LinearProgressIndicator(progress = { p.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.upd_downloading, p.percent), style = MaterialTheme.typography.labelSmall)
                }
                is ApkUpdater.State.Failed -> {
                    val kind = UpdateFailure.of(p.reason)
                    Text(stringResource(when (kind) {
                        UpdateFailure.Kind.NETWORK -> R.string.upd_fail_network
                        UpdateFailure.Kind.FILE -> R.string.upd_fail_file
                        UpdateFailure.Kind.SIGNATURE -> R.string.upd_fail_signature
                        UpdateFailure.Kind.NOT_NEWER -> R.string.upd_fail_not_newer
                    }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("update-failed"))
                    // A file that failed its checks (or another signature) is not fixed by trying again: the page.
                    if (kind.downloadPage) androidx.compose.material3.OutlinedButton(
                        onClick = { PublicLinks.open(context, PublicLinks.DOWNLOAD) },
                        modifier = Modifier.fillMaxWidth().testTag("update-download-page"),
                    ) { Text(stringResource(R.string.upd_open_download)) }
                }
                else -> Unit
            }
            // Said only while Android still has to allow it (owner, 2026-12-06: shown to every driver, allowed or not).
            var mayInstall by remember { mutableStateOf(ApkUpdater.mayInstall(context)) }
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                mayInstall = ApkUpdater.mayInstall(context)
                // Back from allowing it: the update goes on, no second press.
                if (mayInstall && ApkUpdater.awaitingInstallPermission) ApkUpdater.start(context, release)
            }
            if (!mayInstall) Text(stringResource(R.string.upd_install_hint), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                onClick = { ApkUpdater.start(context, release) },
                enabled = progress !is ApkUpdater.State.Downloading,
                modifier = Modifier.fillMaxWidth().testTag("update-now"),
            ) { Text(stringResource(R.string.upd_now)) }
        }
    }
}

/**
 * The reference dashboard's «الزر العائم»: shows the floating control; without "display over other
 * apps" it asks for the permission and opens the setting.
 */
@Composable
internal fun FloatingControlButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Shown, hidden or waiting for the overlay permission. The control's own close button changes the choice outside
    // this screen (followed as it changes); the permission changes only in the system settings, so it is read again
    // on every return (audit 04 7.7: a system call every second before).
    val wanted by app.sabbaq.Settings.floatingShown.collectAsState()
    var permitted by remember { mutableStateOf(FloatingBubble.permitted(context)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        val now = FloatingBubble.permitted(context)
        // The permission was just granted in the system settings: the control appears at once.
        if (now && !permitted && app.sabbaq.Settings.floatingBubble) FloatingBubble.attach(context)
        permitted = now
    }
    val state = when {
        !permitted -> FloatingState.NEEDS_PERMISSION
        wanted -> FloatingState.SHOWN
        else -> FloatingState.HIDDEN
    }
    // One button in one look, the design lab's «تسجيل المواطن والمقيم» tab (owner, 2026-11-11): navy, white text, a faint
    // white rim and the navy shadow, in every state. The switch says on or off; the line under the name says shown,
    // hidden, or that the permission is needed.
    val brand = app.sabbaq.ui.theme.LocalSabbaqBrand.current
    val shown = state == FloatingState.SHOWN
    val name = stringResource(R.string.float_button)
    // The whole highlight is the button: a tap anywhere shows or hides the control (or opens its permission).
    val toggle: (Boolean) -> Unit = { on ->
        if (!on) FloatingBubble.hide()
        else if (!FloatingBubble.show(context)) FloatingBubble.openPermission(context)
    }
    androidx.compose.material3.Surface(
        checked = shown,
        onCheckedChange = toggle,
        shape = MaterialTheme.shapes.medium,
        color = brand.cardHeader,
        contentColor = brand.onCardHeader,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        shadowElevation = 6.dp,
        // Its texts are read (the name and shown, hidden or needs permission); a description hid the state (audit 04 7.8).
        modifier = modifier.fillMaxWidth().testTag("floating-control-card"),
    ) {
        androidx.compose.foundation.layout.Row(
            Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 1)
                Text(
                    stringResource(when (state) {
                        FloatingState.SHOWN -> R.string.float_state_on
                        FloatingState.HIDDEN -> R.string.float_state_off
                        FloatingState.NEEDS_PERMISSION -> R.string.float_state_permission
                    }),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = brand.onHeroMuted,
                )
            }
            // Shows the state; the tap belongs to the whole highlight.
            androidx.compose.material3.Switch(
                checked = shown,
                onCheckedChange = null,
                // On the navy: green and white when on, a light outline when off, so both read clearly.
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedTrackColor = brand.heroAccent, checkedThumbColor = Color.White, checkedBorderColor = brand.heroAccent,
                    uncheckedTrackColor = Color.White.copy(alpha = 0.12f), uncheckedThumbColor = brand.onHeroMuted,
                    uncheckedBorderColor = brand.onHeroMuted),
            )
        }
    }
}

private enum class FloatingState { SHOWN, HIDDEN, NEEDS_PERMISSION }

