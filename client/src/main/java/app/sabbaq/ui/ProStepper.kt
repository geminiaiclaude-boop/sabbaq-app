package app.sabbaq.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sabbaq.core.Text as CoreText
import java.math.BigDecimal

/**
 * What a condition's values do while it is off (Gemini 279 #259): locked until its switch is on, so a value never
 * changes behind a condition the driver sees as off; or edited as the way to turn it on, where the value itself switches
 * it on (fare and pickup time: FilterDraft.withPriceLimits / withTimeLimits).
 */
internal enum class OptionEditPolicy { LOCKED_WHILE_OFF, EDIT_TURNS_ON }

internal val LocalOptionEditPolicy = androidx.compose.runtime.staticCompositionLocalOf { OptionEditPolicy.LOCKED_WHILE_OFF }

/**
 * One condition in its compact form: a title line, then one row with the inputs and the
 * switch. Inputs stay visible (dimmed while the condition is off) so the stored value is seen
 * before switching it on. [framed] draws it as its own card; unframed rows sit inside a
 * shared card, as on «حالة العمل».
 */
@Composable
internal fun ProConditionCard(
    title: String,
    subtitle: String?,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    testKey: String,
    modifier: Modifier = Modifier,
    switchEnabled: Boolean = true,
    framed: Boolean = true,
    headerAction: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    /** A setting with effects the driver may not expect: a red switch that explains before it changes. */
    risk: Risk? = null,
    /** What its values do while it is off ([OptionEditPolicy]). */
    editPolicy: OptionEditPolicy = OptionEditPolicy.LOCKED_WHILE_OFF,
    inputs: @Composable RowScope.(dimmed: Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val body = @Composable {
        Column(
            modifier = if (framed) Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp) else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                headerAction?.invoke()
            }
            if (subtitle != null) {
                // Unframed rows («شروط القيادة») keep their hint to two lines at most.
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = if (framed) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            }
            val activateCd = stringResource(R.string.ps_activate, title)
            val switchState = if (enabled) stringResource(R.string.ps_on) else stringResource(R.string.ps_off)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The inputs take the width before the switch, so the switch ends the row on every card (audit 04 5.7: a
                // card with no inputs put its switch at the start).
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalOptionEditPolicy provides editPolicy) { inputs(!enabled) }
                }
                val switchModifier = Modifier
                    .testTag("filter-switch-$testKey")
                    .semantics {
                        contentDescription = activateCd
                        stateDescription = switchState
                    }
                if (risk != null) RiskySwitch(enabled, onEnabledChange, risk, title, switchModifier, enabled = switchEnabled)
                else Switch(
                    checked = enabled,
                    enabled = switchEnabled,
                    onCheckedChange = onEnabledChange,
                    modifier = switchModifier,
                )
            }
            footer?.invoke()
        }
    }
    if (!framed) {
        Box(modifier) { body() }
        return
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(
            1.dp,
            if (enabled && switchEnabled) colors.primary.copy(alpha = 0.38f) else colors.outlineVariant,
        ),
    ) { body() }
}

@Composable
private fun StepperEditorDialog(
    label: String,
    editorValue: String,
    keyboardType: KeyboardType,
    testKey: String,
    onEditorChange: (String) -> Unit,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
    max: BigDecimal = MAX_FIELD,
) {
    // A value the conditions refuse is refused here, where the driver types it (audit A5-14).
    val valid = isValidNumber(editorValue, keyboardType, max)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ps_edit, label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = editorValue,
                    onValueChange = { onEditorChange(it.take(if (keyboardType == KeyboardType.Number) 10 else 32)) },
                    label = { Text(label) },
                    supportingText = {
                        Text(
                            if (editorValue.isBlank()) stringResource(R.string.ps_leave_blank)
                            else if (!valid) stringResource(R.string.ps_invalid)
                            else stringResource(R.string.ps_edit_hint),
                        )
                    },
                    isError = !valid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    modifier = Modifier.fillMaxWidth().testTag("filter-stepper-$testKey-editor"),
                )
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onApply(editorValue.trim()) }) { Text(stringResource(R.string.ps_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ss_cancel)) } },
    )
}

/**
 * Compact stepper: label inside the field, 36 dp tall, small −/+ buttons. Same value
 * rules, step and editor dialog everywhere; [dimmed] shows the condition is off while
 * keeping its stored value visible, editable only where the card's [OptionEditPolicy] says editing turns it on.
 */
@Composable
internal fun CompactStepperValue(
    label: String,
    value: String,
    unit: String,
    step: String,
    keyboardType: KeyboardType,
    onValueChange: (String) -> Unit,
    testKey: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    dimmed: Boolean = false,
    /** The largest value the field takes (a rating's 5): «+» stops there and the editor refuses more (audit A5-14). */
    max: BigDecimal = MAX_FIELD,
    /** The smallest value the field takes (a search radius' 5 km): «−» stops there (audit 04 5.5: it went to 0, refused). */
    min: BigDecimal = BigDecimal.ZERO,
) {
    var showEditor by rememberSaveable(testKey) { mutableStateOf(false) }
    var editorValue by rememberSaveable(testKey) { mutableStateOf(value) }
    val colors = MaterialTheme.colorScheme
    val editCd = stringResource(R.string.ps_edit, label)
    val stepperState = if (value.isBlank()) stringResource(R.string.ps_undefined) else stringResource(R.string.ps_value_unit, value, unit)
    // While its condition is off a value is not changed behind it (Gemini 279 #259), unless editing is the way to turn it on.
    val locked = dimmed && LocalOptionEditPolicy.current == OptionEditPolicy.LOCKED_WHILE_OFF
    // The reason under the field: a red frame alone did not say which value was wrong nor why (audit A5-14).
    Column(modifier.alpha(if (dimmed) 0.5f else 1f)) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, if (error != null) colors.error else colors.outlineVariant),
    ) {
        Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            CompactStepButton(stringResource(R.string.ps_decrease, label), Icons.Outlined.Remove, "filter-stepper-$testKey-decrement", enabled = !locked) {
                onValueChange(stepValue(value, step, keyboardType, direction = -1, max = max, min = min))
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = !locked, role = Role.Button) { editorValue = value; showEditor = true }
                    .testTag("filter-stepper-$testKey-value")
                    .semantics {
                        contentDescription = editCd
                        stateDescription = stepperState
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 2,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis)
                Text(
                    (value.ifBlank { "—" }) + if (unit.isNotBlank() && value.isNotBlank()) " $unit" else "",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            CompactStepButton(stringResource(R.string.ps_increase, label), Icons.Outlined.Add, "filter-stepper-$testKey-increment", enabled = !locked) {
                onValueChange(stepValue(value, step, keyboardType, direction = 1, max = max))
            }
        }
    }
    if (error != null) Text(error, style = MaterialTheme.typography.labelSmall, color = colors.error,
        modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp))
    }
    if (showEditor) {
        StepperEditorDialog(label, editorValue, keyboardType, testKey, max = max,
            onEditorChange = { editorValue = it },
            onApply = { onValueChange(it); showEditor = false },
            onDismiss = { showEditor = false })
    }
}

@Composable
private fun CompactStepButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, testTag: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).testTag(testTag).semantics { contentDescription = label }) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

/** The bound the conditions take (FilterDraft refuses more than 100 000). */
internal val MAX_FIELD: BigDecimal = BigDecimal(100_000)

private fun isValidNumber(value: String, keyboardType: KeyboardType, max: BigDecimal = MAX_FIELD): Boolean {
    if (value.isBlank()) return true
    val normalized = CoreText.normalize(value)
    return if (keyboardType == KeyboardType.Number) {
        Regex("\\d+").matches(normalized) && normalized.toIntOrNull()?.let { BigDecimal(it) <= max } == true
    } else {
        normalized.length <= 32 && Regex("(?:${CoreText.NUMBER})").matchEntire(normalized) != null &&
            CoreText.parseNumber(normalized)?.let { it.signum() >= 0 && it <= max } == true
    }
}

internal fun stepValue(value: String, step: String, keyboardType: KeyboardType, direction: Int, max: BigDecimal = MAX_FIELD,
                       min: BigDecimal = BigDecimal.ZERO): String {
    return if (keyboardType == KeyboardType.Number) {
        val current = CoreText.normalize(value).toIntOrNull() ?: 0
        val increment = step.toIntOrNull() ?: 1
        val result = current.toLong() + increment.toLong() * direction
        result.coerceIn(min.setScale(0, java.math.RoundingMode.CEILING).toLong(), max.toLong()).toString()
    } else {
        val current = CoreText.parseNumber(CoreText.normalize(value)) ?: BigDecimal.ZERO
        val increment = CoreText.parseNumber(step) ?: BigDecimal.ONE
        current.add(increment.multiply(BigDecimal(direction))).max(min).min(max)
            .stripTrailingZeros().toPlainString()
    }
}
