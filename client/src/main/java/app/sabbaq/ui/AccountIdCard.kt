package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.telemetry.TelemetryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** The ID the driver gives the administration: the account id's first eight characters (0070 finds it). */
object AccountId {
    fun of(accountId: String?): String? = accountId?.replace("-", "")?.take(8)?.takeIf { it.length == 8 }?.uppercase(Locale.ROOT)
}

/**
 * «معرّفك» in «حسابي» (owner, 2026-11-09): the ID and the region (city and country) with a copy button, so a driver
 * who writes to the administration is known at once. Nothing new leaves the phone: the region is the one the
 * phone already reports, and the ID is part of the account.
 */
@Composable
internal fun AccountIdCard(modifier: Modifier = Modifier) {
    val id = AccountId.of(SupabaseClient.accountId()) ?: return
    val context = LocalContext.current
    var region by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        region = withContext(Dispatchers.IO) {
            val city = runCatching { MapPackStore.currentCity(context)?.let { MapPackStore.cityName(context, it.id) } }.getOrNull()
            val country = TelemetryRepository.networkCountry(context)?.let { cc ->
                Locale("", cc.uppercase(Locale.ROOT)).getDisplayCountry(if (LocaleManager.isArabic()) Locale("ar") else Locale.ENGLISH).ifBlank { null }
            }
            // The separator of the app's language: «Riyadh، Saudi Arabia» in English before (audit A5-29).
            listOfNotNull(city, country).joinToString(if (LocaleManager.isArabic()) "، " else ", ").ifBlank { null }
        }
    }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by rememberSaveable { mutableStateOf(false) }
    val unknown = stringResource(R.string.acc_id_region_unknown)
    // The support code the diagnosis is keyed by travels with the ID: one copy, one thing to send (UX review).
    val support = remember { TelemetryRepository.currentCorrelationId() }
    val copyText = stringResource(R.string.acc_id_copy_text, id, region ?: unknown) +
        (support?.let { " · " + stringResource(R.string.acc_id_support_code, it) } ?: "")
    SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.acc_id_title), subtitle = stringResource(R.string.acc_id_sub),
        modifier = modifier.testTag("account-id")) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.acc_id_label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(id, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Ltr), fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.acc_id_region), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(region ?: unknown, style = MaterialTheme.typography.titleSmall)
            }
        }
        support?.let {
            Text(stringResource(R.string.acc_id_support_code, it), style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SabbaqButton(
            text = stringResource(if (copied) R.string.acc_id_copied else R.string.acc_id_copy),
            onClick = { clipboard.setText(AnnotatedString(copyText)); copied = true },
            style = SabbaqButtonStyle.Secondary, icon = Icons.Outlined.ContentCopy,
            modifier = Modifier.testTag("account-id-copy"),
        )
    }
}
