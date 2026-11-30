package app.sabbaq.ui.admin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.TextButton
import app.sabbaq.ui.SabbaqChip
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
import kotlinx.coroutines.async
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
    var share by remember { mutableStateOf<AdminRepository.GeocodeShare?>(null) }
    var placesFailed by remember { mutableStateOf(false) }

    // How often a destination's place is found on the phones (0119): the measure of whether paid Google lookups are needed.
    var lookups by remember { mutableStateOf<app.sabbaq.admin.PlaceLookupRow?>(null) }

    LaunchedEffect(reload) {
        busy = true
        // Both at once (audit 20 M-07: one after the other, and the second failure hid the first).
        val (geo, pl, look) = kotlinx.coroutines.coroutineScope {
            val g = async { AdminRepository.geocodeSettings() }
            val p = async { AdminRepository.placesSettings() }
            val l = async { AdminRepository.placeLookups(7) }
            val s = async { AdminRepository.geocodeShare() }
            share = s.await().getOrNull()
            Triple(g.await(), p.await(), l.await())
        }
        val failures = ArrayList<String>()
        geo.fold({ show(it) }, { failures += session.failureOf(it, if (ar) "تعذر تحميل إعدادات تحديد المواقع." else "Could not load the geocoding settings.").text })
        // A failed Places load is said, not a switch left disabled with no reason (review admin #42).
        pl.fold({ places = it; placesFailed = false }, {
            places = null; placesFailed = true
            failures += session.failureOf(it, if (ar) "تعذر تحميل إعداد أسماء Google Places." else "Could not load the Google Places setting.").text
        })
        lookups = look.getOrNull()?.total
        if (failures.isNotEmpty()) message = failure(failures.joinToString("\n"))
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
            // The month's paid requests against the cap (audit 20 §8.13): red and said from 80%.
            if (s.monthlyCap > 0) {
                val used = s.monthCalls.toFloat() / s.monthlyCap
                androidx.compose.material3.LinearProgressIndicator(progress = { used.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(),
                    color = if (used >= 0.8f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                if (used >= 0.8f) Text(stringResource(R.string.ad_geocode_budget_high, (used * 100).toInt()), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ad_use_google), modifier = Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = state != null && !busy,
                modifier = Modifier.testTag("admin-geocode-enabled"))
        }
        AdminField(stringResource(R.string.ad_google_geocoding_key_write_only), key, { key = it.trim() },
            hint = stringResource(R.string.ad_leave_empty_to_keep_the), enabled = state != null && !busy)
        AdminField(stringResource(R.string.ad_monthly_request_cap), monthly, { monthly = app.sabbaq.admin.AdminInputs.digits(it).take(7) }, maxLength = 7, enabled = state != null && !busy)
        AdminField(stringResource(R.string.ad_daily_cap_per_driver), daily, { daily = app.sabbaq.admin.AdminInputs.digits(it).take(7) }, maxLength = 7, enabled = state != null && !busy)
        lookups?.let { r ->
            Text(stringResource(R.string.ad_geocode_lookup_week, r.firmPct, r.nonePct), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
        // The phones' shared addresses: what is kept and the switch that stops them (audit 29 M-04).
        share?.let { sh ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ad_geocode_share), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(checked = sh.enabled, enabled = !busy, modifier = Modifier.testTag("admin-geocode-share"), onCheckedChange = { on ->
                    asking = AdminAsk(if (on) AdminAsk.Kind.SHARE_ON else AdminAsk.Kind.SHARE_OFF) {
                        scope.launch {
                            busy = true
                            AdminRepository.geocodeShare(on).fold({ share = it; message = success(if (ar) "حُفظت مشاركة العناوين." else "Address sharing was saved.") },
                                { message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.") })
                            busy = false
                        }
                    }
                })
            }
            Text(stringResource(R.string.ad_geocode_share_counts, sh.google, sh.phones, sh.manual, sh.votes, sh.disputed),
                style = MaterialTheme.typography.bodySmall, color = if (sh.disputed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state?.hasKey == true) SabbaqButton(stringResource(R.string.ad_geocode_key_remove), style = SabbaqButtonStyle.Secondary, enabled = !busy,
            modifier = Modifier.testTag("admin-geocode-key-remove"), onClick = {
                asking = AdminAsk(AdminAsk.Kind.KEY_REMOVE) {
                    scope.launch {
                        busy = true
                        AdminRepository.removeGeocodeKey().fold({ show(it); message = success(if (ar) "أُزيل مفتاح Google." else "The Google key was removed.") },
                            { message = session.failureOf(it, if (ar) "لم نتأكد من الحفظ؛ أعد التحميل." else "We could not confirm the save; reload.") })
                        busy = false
                    }
                }
            })
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_save_geocoding_settings), enabled = state != null && !busy, busy = busy,
            busyText = stringResource(app.sabbaq.R.string.ma_logout_saving_btn), modifier = Modifier.testTag("admin-geocode-save"), onClick = {
                val m = app.sabbaq.admin.AdminInputs.normalizeDigits(monthly).trim().toIntOrNull()
                val d = app.sabbaq.admin.AdminInputs.normalizeDigits(daily).trim().toIntOrNull()
                if (m == null || d == null || (key.isNotEmpty() && !AdminRepository.GEOCODE_KEY.matches(key))) {
                    message = failure(if (ar) "تحقق من المفتاح والأرقام." else "Check the key and the numbers.")
                    return@SabbaqButton
                }
                // Google on with no key never answers, and a driver's day above the month is no limit (audit 20 M-07).
                if (enabled && state?.hasKey != true && key.isEmpty()) {
                    message = failure(if (ar) "أدخل مفتاح Google قبل تشغيله." else "Enter the Google key before turning it on.")
                    return@SabbaqButton
                }
                if (d > m) {
                    message = failure(if (ar) "سقف السائق اليومي أكبر من السقف الشهري." else "The driver's daily cap is above the monthly cap.")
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
        GeocodeBrowseSection(session)
    }
}

/**
 * «تصفح وتدقيق العناوين المحفوظة» (0145, audit 20 U-02.3, §8.13): folded until opened; by source and a part of the
 * address, each with its uses, point (on the map), date and phones' votes, deleted on its own; and the two ways to contain
 * a poisoned cache at once: one driver's votes, or the phones' newest points.
 */
@Composable
private fun GeocodeBrowseSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var source by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var search by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<AdminRepository.GeocodeEntry>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var driver by remember { mutableStateOf("") }
    var hours by remember { mutableStateOf("24") }
    var asking by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    androidx.compose.material3.HorizontalDivider()
    TextButton(onClick = { open = !open }, modifier = Modifier.testTag("admin-geocode-browse")) {
        Text(stringResource(if (open) R.string.ad_geocode_browse_hide else R.string.ad_geocode_browse))
    }
    if (!open) return
    LaunchedEffect(source, search, reload) {
        if (search.isNotBlank()) kotlinx.coroutines.delay(400)
        failed = false
        AdminRepository.geocodeBrowse(source, search).fold({ rows = it }, { failed = true })
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (listOf<String?>(null) + AdminRepository.GEOCODE_SOURCES).forEach { s ->
            SabbaqChip(selected = source == s, onClick = { source = s }, label = { Text(when (s) {
                null -> stringResource(app.sabbaq.R.string.afe_target_all)
                "phones" -> stringResource(R.string.ad_geocode_src_phones)
                "google" -> "Google"
                else -> stringResource(R.string.ad_geocode_src_manual)
            }) })
        }
    }
    AdminField(stringResource(R.string.ad_geocode_browse_search), search, { search = it.take(80) }, maxLength = 80)
    if (failed) Text(stringResource(R.string.ad_load_failed_retry), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    rows?.let { list ->
        if (list.isEmpty()) Text(stringResource(R.string.ad_geocode_browse_none), style = MaterialTheme.typography.bodySmall)
        list.forEach { e ->
            Column(Modifier.fillMaxWidth()) {
                Text(e.address, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.ad_geocode_browse_line, e.source, e.hits, formatServerTime(e.createdAt), e.voters),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    if (e.lat != null && e.lng != null) TextButton(onClick = {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("geo:${e.lat},${e.lng}?q=${e.lat},${e.lng}"))) }
                            .onFailure { AdminToast.show(failure(if (ar) "لا تطبيق خرائط على الجوال." else "No maps app on the phone.")) }
                    }) { Text(stringResource(R.string.ad_geocode_on_map)) }
                    TextButton(onClick = {
                        asking = (if (ar) "حذف «${e.address}» من الذاكرة المشتركة وأصوات الهواتف عليه؟" else "Delete «${e.address}» from the shared memory, with the phones' votes on it?") to {
                            scope.launch {
                                AdminRepository.geocodeForgetKey(e.key).fold({ AdminToast.show(success(if (ar) "حُذف العنوان." else "The address was deleted.")); reload++ },
                                    { AdminToast.show(session.failureOf(it, if (ar) "تعذر الحذف." else "Could not delete it.")) })
                            }
                            Unit
                        }
                    }) { Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    AdminField(stringResource(R.string.ad_geocode_forget_driver), driver, { driver = it.trim().take(36) }, maxLength = 36, ltr = true)
    SabbaqButton(stringResource(R.string.ad_geocode_forget_driver_btn), style = SabbaqButtonStyle.Secondary,
        enabled = app.sabbaq.admin.AdminInputs.UUID.matches(driver), onClick = {
            asking = (if (ar) "حذف كل أصوات جوال هذا السائق والعناوين المشتركة التي ساهم فيها؟" else "Delete every vote of this driver's phone and the shared addresses it helped make?") to {
                scope.launch {
                    AdminRepository.geocodeForgetDriver(driver).fold({ (points, votes) ->
                        AdminToast.show(success(if (ar) "حُذف $points عنوان مشترك و$votes صوت." else "$points shared addresses and $votes votes deleted.")); driver = ""; reload++
                    }, { AdminToast.show(session.failureOf(it, if (ar) "تعذر الحذف." else "Could not delete them.")) })
                }
                Unit
            }
        })
    AdminField(stringResource(R.string.ad_geocode_purge_hours), hours, { hours = app.sabbaq.admin.AdminInputs.digits(it).take(3) }, maxLength = 3,
        keyboard = androidx.compose.ui.text.input.KeyboardType.Number)
    SabbaqButton(stringResource(R.string.ad_geocode_purge_btn), style = SabbaqButtonStyle.Secondary,
        enabled = hours.toIntOrNull()?.let { it in 1..720 } == true, onClick = {
            val h = hours.toIntOrNull() ?: return@SabbaqButton
            asking = (if (ar) "حذف كل العناوين المشتركة من الهواتف في آخر $h ساعة؟ تعود حين يتفق عليها جوالان من جديد." else "Delete every phone-shared address of the last $h hours? They come back when two phones agree again.") to {
                scope.launch {
                    AdminRepository.geocodePurgePhones(h).fold({ n -> AdminToast.show(success(if (ar) "حُذف $n عنوان." else "$n addresses deleted.")); reload++ },
                        { AdminToast.show(session.failureOf(it, if (ar) "تعذر التنظيف." else "Could not clear them.")) })
                }
                Unit
            }
        })
    asking?.let { (text, run) ->
        AdminConfirm(stringResource(app.sabbaq.R.string.sup_discard), text, stringResource(app.sabbaq.R.string.sup_discard),
            onConfirm = { asking = null; run() }, onDismiss = { asking = null }, destructive = true)
    }
}
