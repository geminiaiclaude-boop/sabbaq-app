package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.Settings
import app.sabbaq.core.engine.AvoidBand
import app.sabbaq.core.engine.AvoidanceBands
import kotlinx.coroutines.launch

/** The avoid ranges (audit 32-06): saved straight into the engine settings, outside the conditions draft. */
internal object AvoidBandsStore {
    fun active(): List<AvoidBand> = AvoidanceBands.active(Settings.engineConfig.avoidBands, System.currentTimeMillis())

    /** Tonight's local midnight: a band «for today only» unless the driver keeps it. */
    fun tonight(nowMs: Long = System.currentTimeMillis()): Long =
        java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli().coerceAtLeast(nowMs + 60_000L)

    /** Saves [bands] as the whole list; the previous JSON is returned for «تراجع». */
    suspend fun save(bands: List<AvoidBand>): String? {
        val before = Settings.engineConfig.avoidBandsJson
        return if (Settings.saveEngineConfig(Settings.engineConfig.copy(avoidBandsJson = AvoidanceBands.encode(bands)))) before else null
    }

    suspend fun restore(json: String) { Settings.saveEngineConfig(Settings.engineConfig.copy(avoidBandsJson = json)) }

    fun describe(b: AvoidBand, ar: Boolean): String {
        val n = { v: Double -> if (v % 1.0 == 0.0) v.toLong().toString() else app.sabbaq.core.Platform.fixed(v, 1) }
        val range = if (b.kind == AvoidanceBands.PRICE) (if (ar) "الأجرة ${n(b.from)}–${n(b.to)}" else "fare ${n(b.from)}–${n(b.to)}")
            else (if (ar) "الوصول ${n(b.from)}–${n(b.to)} د" else "pickup ${n(b.from)}–${n(b.to)} min")
        val until = if (b.untilMs == 0L) (if (ar) "دائم" else "always") else (if (ar) "اليوم فقط" else "today only")
        return "$range · $until"
    }
}

/** «نطاقات التجنّب» on the conditions page: each band with «حذف», and «حذف الكل»; nothing when there is none. */
@Composable
internal fun AvoidBandsCard() {
    val scope = rememberCoroutineScope()
    var bands by remember { mutableStateOf(AvoidBandsStore.active()) }
    if (bands.isEmpty()) return
    val ar = app.sabbaq.LocaleManager.isArabic()
    SabbaqCard(title = stringResource(R.string.avb_title), subtitle = stringResource(R.string.avb_sub)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            bands.forEach { b ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(AvoidBandsStore.describe(b, ar), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { scope.launch { if (AvoidBandsStore.save(bands - b) != null) bands = AvoidBandsStore.active() } },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("avb-remove")) { Text(stringResource(R.string.avb_remove)) }
                    if (b.untilMs != 0L) TextButton(onClick = {
                        scope.launch { if (AvoidBandsStore.save(bands.map { if (it == b) it.copy(untilMs = 0L) else it }) != null) bands = AvoidBandsStore.active() }
                    }, modifier = Modifier.heightIn(min = 48.dp).testTag("avb-keep")) { Text(stringResource(R.string.avb_keep)) }
                }
            }
            TextButton(onClick = { scope.launch { if (AvoidBandsStore.save(emptyList()) != null) bands = emptyList() } },
                modifier = Modifier.heightIn(min = 48.dp).testTag("avb-clear")) { Text(stringResource(R.string.avb_clear)) }
        }
    }
}

/** The dashboard's line while a band is on, so a band added in a hurry is never mistaken for an engine that stopped. */
@Composable
internal fun AvoidBandsBadge(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    // Read again each minute (Gemini 279 #257): a band that ran out («today only») left the line saying it was on.
    val count by androidx.compose.runtime.produceState(AvoidBandsStore.active().size) {
        while (true) { value = AvoidBandsStore.active().size; kotlinx.coroutines.delay(60_000L) }
    }
    if (count == 0) return
    TextButton(onClick = onOpen, modifier = modifier.heightIn(min = 48.dp).testTag("avb-badge")) {
        Text(stringResource(R.string.avb_badge, count), color = MaterialTheme.colorScheme.error)
    }
}
