package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** When a notification or an announcement goes out (0123): now, or a day up to 89 days ahead at a time of day. */
internal object SendTime {
    /** The days offered as chips; any later day up to [MAX_DAY] is typed (audit 18 M3: the server takes 90 days). */
    const val DAYS = 7
    const val MAX_DAY = 89
    private val TIME = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$")

    /** [dayOffset] days from [today] at [time] «HH:MM» (24 hours) in [zone]; null for a malformed time. */
    fun at(dayOffset: Int, time: String, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): Instant? {
        val m = TIME.matchEntire(app.sabbaq.admin.AdminInputs.normalizeDigits(time).trim()) ?: return null
        return today.plusDays(dayOffset.toLong()).atTime(m.groupValues[1].toInt(), m.groupValues[2].toInt()).atZone(zone).toInstant()
    }

    /** Days from [today] to [picked] when the server takes them (0 to [MAX_DAY]), else null. */
    fun dayOffset(today: LocalDate, picked: LocalDate): Int? =
        java.time.temporal.ChronoUnit.DAYS.between(today, picked).toInt().takeIf { it in 0..MAX_DAY }

    /** «HH:MM» as hours and minutes, or null. */
    fun parts(time: String): Pair<Int, Int>? = TIME.matchEntire(app.sabbaq.admin.AdminInputs.normalizeDigits(time).trim())?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    /** Null when [at] is a time the server takes (a minute to 90 days ahead), else why not. */
    fun problem(at: Instant?, now: Instant = Instant.now(), ar: Boolean = LocaleManager.isArabic()): String? = when {
        at == null -> if (ar) "اكتب الوقت بالساعة والدقيقة، مثل 21:30." else "Write the time as hours and minutes, such as 21:30."
        at < now.plusSeconds(60) -> if (ar) "اختر وقتًا بعد دقيقة على الأقل من الآن." else "Choose a time at least a minute from now."
        at > now.plus(Duration.ofDays(90)) -> if (ar) "الجدولة حتى 90 يومًا فقط." else "Scheduling reaches 90 days at most."
        else -> null
    }
}

/** «الآن» or «لاحقًا» with the day and the time; the caller keeps the three values. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SendTimePicker(later: Boolean, onLater: (Boolean) -> Unit, day: Int, onDay: (Int) -> Unit, time: String, onTime: (String) -> Unit,
                            enabled: Boolean = true) {
    val ar = LocaleManager.isArabic()
    Text(stringResource(R.string.ad_send_time), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(false, true).forEach { l ->
            SabbaqChip(selected = later == l, onClick = { onLater(l) }, enabled = enabled, modifier = Modifier.testTag("admin-send-${if (l) "later" else "now"}"),
                label = { Text(stringResource(if (l) R.string.ad_send_later else R.string.ad_send_now)) })
        }
    }
    if (!later) return
    val format = DateTimeFormatter.ofPattern("EEE d/M", if (ar) Locale.forLanguageTag("ar") else Locale.ENGLISH)
    var typed by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(if (day >= SendTime.DAYS) day.toString() else "") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        (0 until SendTime.DAYS).forEach { d ->
            SabbaqChip(selected = day == d, onClick = { onDay(d) }, enabled = enabled, modifier = Modifier.testTag("admin-send-day-$d"), label = {
                Text(when (d) { 0 -> stringResource(R.string.ad_send_today); 1 -> stringResource(R.string.ad_send_tomorrow); else -> LocalDate.now().plusDays(d.toLong()).format(format) })
            })
        }
    }
    // A later day, typed as days from today (8 to 89): the chips cover the coming week.
    AdminField(stringResource(R.string.ad_send_days_ahead), typed, { v ->
        typed = app.sabbaq.admin.AdminInputs.normalizeDigits(v).filter { it in '0'..'9' }.take(2)
        typed.toIntOrNull()?.takeIf { it in 0..SendTime.MAX_DAY }?.let(onDay)
    }, ltr = true, hint = "30", enabled = enabled, modifier = Modifier.testTag("admin-send-days-ahead"))
    AdminField(stringResource(R.string.ad_send_clock), time, { v -> onTime(app.sabbaq.admin.AdminInputs.normalizeDigits(v).filter { it in '0'..'9' || it == ':' }.take(5)) }, ltr = true,
        hint = "21:30", enabled = enabled, modifier = Modifier.testTag("admin-send-clock"))
    // The calendar and the clock too (Gemini 279 #183, #195): picked, they fill the same day and time as typing.
    var pickDate by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var pickTime by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.material3.TextButton(onClick = { pickDate = true }, enabled = enabled, modifier = Modifier.testTag("admin-send-pick-date")) {
            Text(stringResource(R.string.ad_send_pick_date))
        }
        androidx.compose.material3.TextButton(onClick = { pickTime = true }, enabled = enabled, modifier = Modifier.testTag("admin-send-pick-time")) {
            Text(stringResource(R.string.ad_send_pick_time))
        }
    }
    if (pickDate) {
        val zone = java.time.ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val state = androidx.compose.material3.rememberDatePickerState(
            initialSelectedDateMillis = today.plusDays(day.toLong()).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
        androidx.compose.material3.DatePickerDialog(onDismissRequest = { pickDate = false }, confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                state.selectedDateMillis?.let { ms ->
                    val picked = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    SendTime.dayOffset(today, picked)?.let { d -> onDay(d); typed = if (d >= SendTime.DAYS) d.toString() else "" }
                }
                pickDate = false
            }) { Text(stringResource(app.sabbaq.R.string.ma_ok)) }
        }, dismissButton = { androidx.compose.material3.TextButton(onClick = { pickDate = false }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } }) {
            androidx.compose.material3.DatePicker(state)
        }
    }
    if (pickTime) {
        val now = SendTime.parts(time) ?: (21 to 30)
        val state = androidx.compose.material3.rememberTimePickerState(initialHour = now.first, initialMinute = now.second, is24Hour = true)
        androidx.compose.material3.AlertDialog(onDismissRequest = { pickTime = false }, confirmButton = {
            androidx.compose.material3.TextButton(onClick = { onTime("%02d:%02d".format(Locale.ROOT, state.hour, state.minute)); pickTime = false }) {
                Text(stringResource(app.sabbaq.R.string.ma_ok))
            }
        }, dismissButton = { androidx.compose.material3.TextButton(onClick = { pickTime = false }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
            text = { androidx.compose.material3.TimePicker(state) })
    }
    val at = SendTime.at(day, time)
    val problem = SendTime.problem(at)
    // The phone's own time zone named, so a time read from elsewhere is not taken as Riyadh's (audit 18 M3).
    val zone = java.time.ZonedDateTime.now().format(DateTimeFormatter.ofPattern("'GMT'xxx"))
    Text(problem ?: (stringResource(R.string.ad_send_at_line, formatDateTime(at)) + " ($zone)"), style = MaterialTheme.typography.bodySmall,
        color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}
