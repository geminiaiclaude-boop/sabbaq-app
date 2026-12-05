package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.core.engine.FunnelVerdict
import app.sabbaq.service.DiagnosisRepository
import kotlinx.coroutines.delay

/** Where the verdict's button leads. */
internal enum class DiagnosisAction { ACCESSIBILITY, ACCOUNT, CONDITIONS, ZONES_GO, ZONES_AVOID, ZONES_READY, SUPPORT, UPDATE, NONE }

/**
 * "Why are no orders accepted?": the step where offers stopped in the last hour, in the
 * driver's words, with the one action that fixes it.
 */
@Composable
internal fun DiagnosisCard(onAction: (DiagnosisAction) -> Unit, modifier: Modifier = Modifier) {
    val state by DiagnosisRepository.state.collectAsState()
    WhileOnScreen {
        while (true) { DiagnosisRepository.refresh(force = true); delay(5_000L) }
    }
    val verdict = state.verdict
    val (title, body) = diagnosisText(verdict)
    val action = diagnosisAction(verdict)
    SabbaqCard(style = SabbaqCardStyle.Muted, title = stringResource(R.string.diag_card_title), subtitle = title, modifier = modifier.testTag("diagnosis-card")) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("diagnosis-${verdict.code}"))
            CoexistenceNotice(onOpenA11y = { onAction(DiagnosisAction.ACCESSIBILITY) })
            ZoneListWarning(onAction)
            NextOfferInspectorRow(onSupport = { onAction(DiagnosisAction.SUPPORT) })
            if (action != DiagnosisAction.NONE) {
                TextButton(onClick = { onAction(action) }, modifier = Modifier.testTag("diagnosis-action")) {
                    Text(stringResource(when (action) {
                        DiagnosisAction.ACCESSIBILITY -> R.string.diag_action_a11y
                        DiagnosisAction.ACCOUNT -> R.string.diag_action_account
                        DiagnosisAction.CONDITIONS, DiagnosisAction.ZONES_GO, DiagnosisAction.ZONES_AVOID, DiagnosisAction.ZONES_READY -> R.string.diag_action_conditions
                        DiagnosisAction.SUPPORT -> R.string.odl_report_support
                        DiagnosisAction.UPDATE -> R.string.upd_now
                        DiagnosisAction.NONE -> R.string.diag_action_conditions
                    }))
                }
            }
        }
    }
}

/**
 * A zone list that cannot be read works as if it were off (rule 1.5: never a rejection); said here too, not only on the
 * zones page, so a driver asking «why» sees it (Gemini 279 #258).
 */
@Composable
private fun ZoneListWarning(onAction: (DiagnosisAction) -> Unit) {
    val cfg = app.sabbaq.Settings.engineConfig
    val lists = listOfNotNull(
        if (cfg.destZonesEnabled) zoneProblem(cfg.destZonesJson)?.let { it to DiagnosisAction.ZONES_GO } else null,
        if (cfg.destExcludeZonesEnabled) zoneProblem(cfg.destExcludeZonesJson)?.let { it to DiagnosisAction.ZONES_AVOID } else null,
    )
    lists.forEach { (text, action) ->
        Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("diagnosis-zone-list"))
        TextButton(onClick = { onAction(action) }) { Text(stringResource(R.string.diag_action_conditions)) }
    }
}

internal fun zoneProblem(json: String): Int? = when (app.sabbaq.core.engine.zones.ZoneIntegrity.of(json)) {
    app.sabbaq.core.engine.zones.ZoneIntegrity.CORRUPT -> R.string.zp_list_broken
    app.sabbaq.core.engine.zones.ZoneIntegrity.PARTIAL -> R.string.zp_list_partly_broken
    else -> null
}

internal fun diagnosisAction(v: FunnelVerdict): DiagnosisAction = when {
    v.code == "service_off" -> DiagnosisAction.ACCESSIBILITY
    v.code == "gate_disclosure_required" -> DiagnosisAction.ACCESSIBILITY
    v.code.startsWith("gate_subscription") || v.code == "gate_clock_tampered" -> DiagnosisAction.ACCOUNT
    v.code == "all_rejected" -> DiagnosisAction.CONDITIONS
    // The card named the forced update without its button; the dashboard banner was the only way to it.
    v.code == "gate_update_required" -> DiagnosisAction.UPDATE
    v.code == "tap_not_sent" && v.reason == "gate" -> DiagnosisAction.ACCOUNT
    else -> DiagnosisAction.NONE
}

@Composable
private fun diagnosisText(v: FunnelVerdict): Pair<String, String> {
    val reason = v.reason
    return when (v.code) {
        "service_off" -> stringResource(R.string.diag_service_off_t) to stringResource(R.string.diag_service_off_b)
        "gate_service_paused" -> stringResource(R.string.diag_paused_t) to stringResource(R.string.diag_paused_b)
        "gate_disclosure_required" -> stringResource(R.string.diag_disclosure_t) to stringResource(R.string.diag_disclosure_b)
        "gate_subscription_unknown" -> stringResource(R.string.diag_sub_unknown_t) to stringResource(R.string.diag_sub_unknown_b)
        "gate_subscription_expired" -> stringResource(R.string.diag_sub_expired_t) to stringResource(R.string.diag_sub_expired_b)
        "gate_clock_tampered" -> stringResource(R.string.diag_clock_t) to stringResource(R.string.diag_clock_b)
        "gate_app_tampered" -> stringResource(R.string.diag_tamper_t) to stringResource(R.string.diag_tamper_b)
        "gate_update_required" -> stringResource(R.string.upd_required_t) to
            // Observed, not read once: the newest version's name follows the fleet's release as it changes.
            stringResource(R.string.upd_required_b, app.sabbaq.fleet.FleetRepository.release.collectAsState().value.latestName)
        "no_ride_app_events" -> stringResource(R.string.diag_no_events_t) to stringResource(R.string.diag_no_events_b)
        "offer_not_read" -> stringResource(R.string.diag_not_read_t) to stringResource(R.string.diag_not_read_b, readReason(reason))
        "all_rejected" -> stringResource(R.string.diag_rejected_t) to stringResource(R.string.diag_rejected_b, reason?.let { reasonLabel(it) } ?: "—")
        "held_back" -> stringResource(R.string.diag_held_t) to stringResource(R.string.diag_held_b)
        "tap_not_sent" -> stringResource(R.string.diag_not_sent_t) to stringResource(R.string.diag_not_sent_b, tapReason(reason))
        "tap_not_confirmed" -> stringResource(R.string.diag_not_confirmed_t) to stringResource(R.string.diag_not_confirmed_b)
        "tap_pending" -> stringResource(R.string.diag_pending_t) to stringResource(R.string.diag_pending_b)
        "working" -> stringResource(R.string.diag_working_t) to stringResource(R.string.diag_working_b)
        "on_trip" -> stringResource(R.string.diag_on_trip_t) to stringResource(R.string.diag_on_trip_b)
        else -> if (v.code.startsWith("gate_")) stringResource(R.string.diag_paused_t) to stringResource(R.string.diag_paused_b)
        else stringResource(R.string.diag_waiting_t) to stringResource(R.string.diag_waiting_b)
    }
}

@Composable
private fun readReason(reason: String?): String = stringResource(when (reason) {
    "no_accept" -> R.string.diag_read_no_accept
    "no_minutes" -> R.string.diag_read_no_minutes
    "no_price" -> R.string.diag_read_no_price
    "online_screen" -> R.string.diag_read_online
    "root_unavailable" -> R.string.diag_read_root
    "other_app" -> R.string.diag_read_other_app
    else -> R.string.diag_read_other
})

@Composable
private fun tapReason(reason: String?): String = stringResource(when (reason) {
    "gate" -> R.string.diag_tap_gate
    "foreign_node" -> R.string.diag_tap_foreign
    "empty_bounds" -> R.string.diag_tap_bounds
    "gesture_refused" -> R.string.diag_tap_gesture
    else -> R.string.diag_read_other
})
