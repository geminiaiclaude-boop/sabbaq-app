package app.sabbaq.ui

import androidx.compose.ui.platform.testTag
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.text.input.ImeAction
import app.sabbaq.ui.theme.SabbaqMotion
import app.sabbaq.ui.theme.sabbaqFlipIn
import app.sabbaq.ui.theme.tilt3D
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import androidx.compose.ui.res.stringResource
import java.math.BigDecimal

@Composable
internal fun FiltersPage(
    draft: FilterDraft,
    validationErrors: Map<String, String>,
    dirty: Boolean,
    isSaving: Boolean,
    message: DriverStatus?,
    onDraftChange: (FilterDraft) -> Unit,
    onSave: () -> Unit,
    onRevert: () -> Unit,
    onReset: () -> Unit,
) = DriverPage {
    SabbaqPageHeader(
        title = stringResource(R.string.ss_filters_title),
        intro = if (isSaving) stringResource(R.string.ss_filters_saving) else stringResource(R.string.ss_filters_subtitle),
    )
    SabbaqAnimatedMessage(message?.message, message?.tone ?: SabbaqTone.Info)
    SabbaqAnimatedMessage(
        if (validationErrors.isNotEmpty()) stringResource(R.string.ss_filters_fix_marked) else null,
        SabbaqTone.Error,
    )
    AdvancedFiltersEditor(
        draft = draft,
        errors = validationErrors,
        onDraftChange = onDraftChange,
    )
    // The zones' fine settings, moved here from the old zones page (owner, 2026-11-09).
    ZoneAdvancedCard(draft, validationErrors, onDraftChange)
    SabbaqCard(title = stringResource(R.string.ss_instant_save_title), subtitle = stringResource(R.string.ss_instant_save_sub)) {
        if (isSaving) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.ss_saving_last), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (dirty && !isSaving && message?.isError == true) {
            SabbaqButton(
                text = stringResource(R.string.ss_retry_save),
                onClick = onSave,
                enabled = validationErrors.isEmpty(),
                icon = Icons.Outlined.Refresh,
            )
        }
        AnimatedVisibility(dirty && !isSaving && validationErrors.isEmpty()) {
            SabbaqButton(text = stringResource(R.string.ss_restore_saved_conditions), onClick = onRevert, style = SabbaqButtonStyle.Secondary)
        }
        SabbaqButton(
            text = stringResource(R.string.ss_restore_defaults),
            onClick = onReset,
            enabled = !isSaving,
            style = SabbaqButtonStyle.Text,
            icon = Icons.Outlined.Refresh,
        )
    }
}

/** Tries a made-up offer against the saved conditions with the same decision the service uses. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SimulatorPage(savedFilters: EngineConfig) {
    var fare by rememberSaveable { mutableStateOf("") }
    var hasDestination by rememberSaveable { mutableStateOf(true) }
    var pickupMinutes by rememberSaveable { mutableStateOf("") }
    var destination by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<PreviewResult?>(null) }
    val hasInput = listOf(fare, pickupMinutes, destination).any { it.isNotBlank() } || !hasDestination
    val invalidNumberMsg = stringResource(R.string.ss_sim_invalid_number)

    fun evaluate() {
        val fareValue = parsePreviewDecimal(fare)
        val minutesValue = parsePreviewMinutes(pickupMinutes)
        if ((fare.isNotBlank() && fareValue == null) || (pickupMinutes.isNotBlank() && minutesValue == null)) {
            result = PreviewResult(null, invalidNumberMsg)
            return
        }
        val dest = destination.trim().takeIf { hasDestination && it.isNotEmpty() }
        val ride = ParsedRide(
            price = fareValue?.toDouble(), minutes = minutesValue, destination = dest,
            addressAmbiguous = dest == null, addresses = listOfNotNull(dest),
        )
        // The same conditions the service decides with: the ready places switched on, the shared lexicon and the
        // remote decision policy are added to the saved ones (FleetRepository.effectiveConfig), as in the zone diagnosis.
        result = PreviewResult(DecisionEngine.decide(ride, app.sabbaq.fleet.FleetRepository.effectiveConfig(savedFilters),
            zones = app.sabbaq.core.engine.zones.ZoneEngine(app.sabbaq.service.zones.ZoneStore)))
    }

    fun clearAll() {
        fare = ""; hasDestination = true; pickupMinutes = ""; destination = ""
        result = null
    }

    DriverPage {
        SabbaqSectionTitle(stringResource(R.string.ss_sim_title), stringResource(R.string.ss_sim_subtitle))
        SabbaqMessage(stringResource(R.string.ss_sim_note))
        SabbaqCard(title = stringResource(R.string.ss_sim_card_title), subtitle = stringResource(R.string.ss_sim_card_sub)) {
            // Three ready examples from the driver's own limits (audit 31-14): one inside them, one under the fare, one with
            // no destination; filled in, then checked with the same decision.
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SimulatorExamples.of(savedFilters).forEach { ex ->
                    SabbaqChip(selected = false, onClick = {
                        fare = ex.fare; pickupMinutes = ex.minutes; hasDestination = ex.destination != null; destination = ex.destination.orEmpty()
                        evaluate()
                    }, label = { Text(stringResource(ex.label)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("sim-example-" + ex.key))
                }
            }
            PreviewField(fare, stringResource(R.string.ss_sim_fare), KeyboardType.Decimal) { fare = it; result = null }
            PreviewField(pickupMinutes, stringResource(R.string.ss_sim_pickup_min), KeyboardType.Number, unit = stringResource(R.string.ss_unit_min)) { pickupMinutes = it; result = null }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.ss_sim_has_destination), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.ss_sim_has_destination_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = hasDestination, onCheckedChange = { hasDestination = it; result = null })
            }
            AnimatedVisibility(hasDestination) {
                PreviewField(destination, stringResource(R.string.ss_sim_destination), KeyboardType.Text) { destination = it; result = null }
            }
            SabbaqButton(text = stringResource(R.string.ss_sim_check), onClick = ::evaluate, enabled = hasInput, icon = Icons.Outlined.Visibility)
            AnimatedVisibility(hasInput) {
                SabbaqButton(text = stringResource(R.string.ss_sim_clear), onClick = ::clearAll, style = SabbaqButtonStyle.Text, icon = Icons.Outlined.Refresh)
            }
        }
        AnimatedContent(
            targetState = result,
            transitionSpec = { fadeIn(tween(SabbaqMotion.MEDIUM)) togetherWith fadeOut(tween(SabbaqMotion.SHORT)) },
            label = "preview-verdict",
        ) { preview ->
            // Each new result turns over into view like a card, then leans with the finger.
            if (preview != null) key(preview) { Box(Modifier.sabbaqFlipIn().tilt3D(maxDegrees = 6f, idle = false)) { PreviewVerdictCard(preview) } }
        }
    }
}

@Composable
private fun PreviewField(
    value: String,
    label: String,
    keyboardType: KeyboardType,
    modifier: Modifier = Modifier.fillMaxWidth(),
    unit: String? = null,
    singleLine: Boolean = true,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.take(2048)) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        suffix = unit?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
        singleLine = singleLine,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = if (singleLine) ImeAction.Next else ImeAction.Default),
        modifier = modifier,
    )
}

@Composable
private fun PreviewVerdictCard(result: PreviewResult) {
    val decision = result.decision
    if (result.error != null || decision == null) {
        SabbaqMessage(result.error.orEmpty(), tone = SabbaqTone.Error)
        return
    }
    SabbaqCard(
        title = if (decision.accept) stringResource(R.string.ss_verdict_match) else stringResource(R.string.ss_verdict_nomatch),
        subtitle = if (decision.accept) stringResource(R.string.ss_verdict_match_sub) else stringResource(R.string.ss_verdict_nomatch_sub),
    ) {
        SabbaqMessage(
            if (decision.accept) stringResource(R.string.ss_verdict_match_msg) else reasonLabel(decision.reason.orEmpty()),
            tone = if (decision.accept) SabbaqTone.Success else SabbaqTone.Error,
        )
    }
}

@Composable
internal fun AccountPage(
    licenseInMemory: Boolean,
    message: DriverStatus?,
    onLicenseChanged: (Boolean) -> Unit,
    onMessage: (DriverStatus?) -> Unit,
    onAccountDeleted: () -> Unit,
    onOpenSupport: () -> Unit,
    onOpenReferrals: () -> Unit,
    onSignOut: () -> Unit,
) {
    SubscriptionScreen(
        licenseInMemory = licenseInMemory,
        externalMessage = message?.message,
        externalMessageIsError = message?.isError == true,
        onLicenseChanged = onLicenseChanged,
        onMessage = { nextMessage, isError ->
            onMessage(nextMessage?.let { DriverStatus(it, isError) })
        },
        onAccountDeleted = onAccountDeleted,
        onOpenSupport = onOpenSupport,
        onOpenReferrals = onOpenReferrals,
        onSignOut = onSignOut,
    )
}

internal fun parsePreviewDecimal(raw: String): BigDecimal? {
    if (raw.isBlank() || raw.length > 32) return null
    val normalized = app.sabbaq.core.Text.normalize(raw)
    if (!WHOLE_NUMBER.matches(normalized)) return null
    val parsed = app.sabbaq.core.Text.parseNumber(normalized) ?: return null
    return parsed.takeIf { it.signum() >= 0 }
}

internal fun parsePreviewMinutes(raw: String): Int? {
    if (raw.isBlank() || raw.length > 10) return null
    val normalized = app.sabbaq.core.Text.normalize(raw)
    if (!DIGITS_ONLY.matches(normalized)) return null
    return normalized.toIntOrNull()?.takeIf { it >= 0 }
}

/** Compiled once, not on every call (Gemini 279 #68). */
private val WHOLE_NUMBER = Regex("(?:${app.sabbaq.core.Text.NUMBER})")
private val DIGITS_ONLY = Regex("\\d+")
