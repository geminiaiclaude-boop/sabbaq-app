package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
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

/**
 * «تحديد مواقع العناوين»: switch the server's Google geocoding on or off, set the API key
 * (write-only: only "a key is set" comes back) and the monthly and per-driver daily caps, and
 * read this month's calls and the shared cache size.
 */
@Composable
internal fun AdminGeocodeCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<AdminRepository.GeocodeSettings?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var asking by remember { mutableStateOf<AdminAsk?>(null) }
    var enabled by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var monthly by remember { mutableStateOf("") }
    var daily by remember { mutableStateOf("") }
    var forget by remember { mutableStateOf("") }

    fun show(s: AdminRepository.GeocodeSettings) {
        state = s; enabled = s.enabled; monthly = s.monthlyCap.toString(); daily = s.driverDailyCap.toString(); key = ""
    }

    var places by remember { mutableStateOf<AdminRepository.PlacesSettings?>(null) }
    var placesFailed by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        busy = true
        AdminRepository.geocodeSettings().fold({ show(it) }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل إعدادات تحديد المواقع." else "Could not load the geocoding settings.")
        })
        // A failed Places load is said, not a switch left disabled with no reason (review admin #42).
        AdminRepository.placesSettings().fold({ places = it; placesFailed = false }, {
            places = null; placesFailed = true
            message = session.failureOf(it, if (ar) "تعذر تحميل إعداد أسماء Google Places." else "Could not load the Google Places setting.")
        })
        busy = false
    }

    AdminAskDialog(asking) { asking = null }
    SabbaqCard(title = stringResource(R.string.ad_address_geocoding_google),
        modifier = Modifier.testTag("admin-geocode")) {
        Text(
            stringResource(R.string.ad_sabbaq_s_server_places_order),
            style = MaterialTheme.typography.bodySmall,
        )
        state?.let { s ->
            Text(
                stringResource(R.string.ad_geocode_month,
                    s.monthCalls, s.cachedAddresses,
                    stringResource(if (s.hasKey) R.string.ad_geocode_key_set else R.string.ad_geocode_key_not_set)),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ad_use_google), modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = state != null && !busy,
                modifier = Modifier.testTag("admin-geocode-enabled"))
        }
        AdminField(stringResource(R.string.ad_google_geocoding_key_write_only), key, { key = it.trim() },
            hint = stringResource(R.string.ad_leave_empty_to_keep_the), enabled = state != null && !busy)
        AdminField(stringResource(R.string.ad_monthly_request_cap), monthly, { monthly = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = state != null && !busy)
        AdminField(stringResource(R.string.ad_daily_cap_per_driver), daily, { daily = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = state != null && !busy)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.ad_places_names) +
                    (places?.let { stringResource(R.string.ad_places_cells, it.cells) } ?: ""),
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            )
            Switch(checked = places?.enabled == true, enabled = places != null && !busy, modifier = Modifier.testTag("admin-places-enabled"),
                onCheckedChange = { on ->
                    // Paid lookups for the whole fleet: said and confirmed first.
                    asking = AdminAsk(if (on) AdminAsk.Kind.PLACES_ON else AdminAsk.Kind.PLACES_OFF) {
                        scope.launch {
                            busy = true
                            AdminRepository.placesSettings(on).fold({
                                places = it
                                message = success(if (on) (if (ar) "شُغّلت أسماء Google Places." else "Google Places names are on.") else (if (ar) "أُطفئت أسماء Google Places." else "Google Places names are off."))
                            }, {
                                message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.")
                            })
                            busy = false
                        }
                    }
                })
        }
        if (placesFailed) Text(stringResource(R.string.ad_load_failed_retry), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_save_geocoding_settings), enabled = state != null && !busy, busy = busy,
            busyText = stringResource(app.sabbaq.R.string.ma_logout_saving_btn), modifier = Modifier.testTag("admin-geocode-save"), onClick = {
                val m = app.sabbaq.admin.AdminInputs.normalizeDigits(monthly).trim().toIntOrNull()
                val d = app.sabbaq.admin.AdminInputs.normalizeDigits(daily).trim().toIntOrNull()
                if (m == null || d == null || (key.isNotEmpty() && !AdminRepository.GEOCODE_KEY.matches(key))) {
                    message = failure(if (ar) "تحقق من المفتاح والأرقام." else "Check the key and the numbers.")
                    return@SabbaqButton
                }
                val save = {
                    scope.launch {
                        busy = true
                        AdminRepository.saveGeocodeSettings(enabled, key.ifEmpty { null }, m, d).fold({
                            show(it); message = success(if (ar) "حُفظت إعدادات تحديد المواقع." else "The geocoding settings were saved.")
                        }, {
                            message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.")
                        })
                        busy = false
                    }
                    Unit
                }
                // Paid Google geocoding for the fleet turned on or off asks first, like Places (review admin #42).
                if (state?.enabled != enabled) asking = AdminAsk(if (enabled) AdminAsk.Kind.GEOCODE_ON else AdminAsk.Kind.GEOCODE_OFF, run = save)
                else save()
            })
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
        AdminField(stringResource(R.string.ad_an_address_placed_wrongly_forgotten), forget,
            { forget = it }, maxLength = 200, enabled = !busy, modifier = Modifier.testTag("admin-geocode-forget"))
        SabbaqButton(stringResource(R.string.ad_forget_this_address), style = SabbaqButtonStyle.Secondary, enabled = !busy && forget.trim().length >= 2,
            onClick = {
                scope.launch {
                    busy = true
                    AdminRepository.geocodeForget(forget).fold({ found ->
                        message = if (found) success(if (ar) "نُسي العنوان؛ سيُحدَّد من جديد عند ظهوره." else "Forgotten; it will be placed again next time.")
                            else info(if (ar) "هذا العنوان غير محفوظ." else "This address is not stored.")
                        if (found) forget = ""
                    }, { message = session.failureOf(it, if (ar) "تعذر النسيان." else "Could not forget it.") })
                    busy = false
                }
            })
        GeocodeAuditSection(session) { address -> forget = address }
    }
}
