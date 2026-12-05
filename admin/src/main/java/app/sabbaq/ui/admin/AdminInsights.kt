package app.sabbaq.ui.admin

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch

/** What admin_geocode_audit and admin_region_report answer (0139, audit 16 §8.5 and §8.7). */
object AdminInsights {
    data class SharedAddress(val address: String, val count: Int)
    data class GeocodeAudit(val bySource: Map<String, Int>, val top: List<SharedAddress>, val disputed: List<SharedAddress>)
    data class Region(val country: String, val city: String, val drivers: Int, val activeZones: Double?)

    private val json = Json { ignoreUnknownKeys = true }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String) = s(k)?.toDoubleOrNull()?.toInt() ?: 0

    fun geocode(body: String): GeocodeAudit {
        val o = json.parseToJsonElement(body) as JsonObject
        fun list(k: String, n: String) = (o[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .mapNotNull { r -> r.s("address")?.let { SharedAddress(it, r.i(n)) } }
        return GeocodeAudit((o["by_source"] as? JsonObject).orEmpty().mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0 },
            list("phones_top", "hits"), list("disputed", "voters"))
    }

    fun regions(body: String): List<Region> = (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
        Region(it.s("country") ?: "?", it.s("city") ?: "?", it.i("drivers"), it.s("active_zones")?.toDoubleOrNull())
    }
}

/** The addresses the phones placed together (0120), the most used and the ones whose votes disagree; each can be forgotten. */
@Composable
internal fun GeocodeAuditSection(session: AdminSession, onForget: (String) -> Unit) {
    var data by remember { mutableStateOf<Result<AdminInsights.GeocodeAudit>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        data = app.sabbaq.admin.AdminNetwork.adminRpc("admin_geocode_audit", buildJsonObject { put("p_limit", 20) }).mapCatching { AdminInsights.geocode(it) }
    }
    HorizontalDivider()
    Text(stringResource(R.string.ad_geo_audit_title), style = MaterialTheme.typography.titleSmall)
    val r = data ?: return
    r.fold(onSuccess = { a ->
        if (a.bySource.isNotEmpty()) AdminFact(stringResource(R.string.ad_geo_audit_sources),
            a.bySource.entries.joinToString(" · ") { (k, v) -> "$k $v" }, ltr = true)
        if (a.disputed.isNotEmpty()) Text(stringResource(R.string.ad_geo_audit_disputed), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.error)
        a.disputed.forEach { d ->
            TextButton(onClick = { onForget(d.address) }) { Text(stringResource(R.string.ad_geo_audit_forget, d.address, d.count)) }
        }
        if (a.top.isNotEmpty()) Text(stringResource(R.string.ad_geo_audit_top), style = MaterialTheme.typography.labelLarge)
        a.top.forEach { t -> AdminFact(t.address, t.count.toString()) }
    }, onFailure = {
        Text(session.failureOf(it, stringResource0()).text, color = MaterialTheme.colorScheme.error)
        SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
    })
}

private fun stringResource0() = if (app.sabbaq.LocaleManager.isArabic()) "تعذر تحميل العناوين المشتركة." else "Could not load the shared addresses."

/** Where the fleet works: drivers and their working zones per country and city, from each phone's newest region report. */
@Composable
internal fun AdminRegionCard(session: AdminSession) {
    var data by remember { mutableStateOf<Result<List<AdminInsights.Region>>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        data = app.sabbaq.admin.AdminNetwork.adminRpc("admin_region_report", buildJsonObject { put("p_days", 7) }).mapCatching { AdminInsights.regions(it) }
    }
    SabbaqCard(title = stringResource(R.string.ad_region_title), subtitle = stringResource(R.string.ad_region_sub), modifier = Modifier.testTag("admin-stats-regions")) {
        val r = data ?: run { Text(stringResource(app.sabbaq.R.string.ref_loading)); return@SabbaqCard }
        r.fold(onSuccess = { list ->
            if (list.isEmpty()) Text(stringResource(R.string.ad_region_none), style = MaterialTheme.typography.bodySmall)
            list.forEach { g ->
                AdminFact("${g.country.uppercase()} · ${g.city}", stringResource(R.string.ad_region_line, g.drivers, g.activeZones ?: 0.0))
            }
        }, onFailure = {
            Text(session.failureOf(it, if (app.sabbaq.LocaleManager.isArabic()) "تعذر التحميل." else "Could not load.").text,
                color = MaterialTheme.colorScheme.error)
            SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
        })
    }
}

/** The block list searched by a number, an e-mail, a device id or a digest (0140, audit 17 §3.4), with lifting one. */
@Composable
internal fun BlocklistInspectCard(session: AdminSession) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<JsonObject>?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun search() = scope.launch {
        busy = true
        app.sabbaq.admin.AdminNetwork.adminRpc("admin_blocklist_inspect", buildJsonObject { put("p_query", query.trim()) }).fold(
            { body -> rows = (Json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject } },
            { AdminToast.show(session.failureOf(it, if (app.sabbaq.LocaleManager.isArabic()) "تعذر البحث." else "Could not search.")) })
        busy = false
    }
    SabbaqCard(title = stringResource(R.string.ad_block_inspect_title), subtitle = stringResource(R.string.ad_block_inspect_sub),
        modifier = Modifier.testTag("admin-blocklist-inspect")) {
        AdminField(stringResource(R.string.ad_block_inspect_query), query, { query = it.take(200) }, ltr = true)
        SabbaqButton(stringResource(R.string.ad_block_inspect_search), busy = busy, enabled = query.trim().length >= 3, onClick = { search() })
        rows?.let { list ->
            if (list.isEmpty()) Text(stringResource(R.string.ad_block_inspect_none), style = MaterialTheme.typography.bodySmall)
            else AdminField(stringResource(R.string.ad_sec_reason), reason, { reason = it.take(200) })
            list.forEach { r ->
                fun s(k: String) = (r[k] as? JsonPrimitive)?.contentOrNull
                val digest = s("digest").orEmpty()
                HorizontalDivider()
                AdminFact(app.sabbaq.admin.AdminSecurity.kindLabel(s("kind").orEmpty(), app.sabbaq.LocaleManager.isArabic()), digest.take(12) + "…", ltr = true)
                s("reason")?.let { AdminFact(stringResource(R.string.ad_sec_block_reason), it) }
                val names = (r["accounts"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { a -> (a["name"] as? JsonPrimitive)?.contentOrNull } }
                if (names.isNotEmpty()) AdminFact(stringResource(R.string.ad_sec_block_others), names.joinToString("، "))
                TextButton(enabled = reason.isNotBlank() && !busy, onClick = {
                    scope.launch {
                        busy = true
                        app.sabbaq.admin.AdminRepository.unblockDigest(digest, reason).fold(
                            { AdminToast.show(success(if (app.sabbaq.LocaleManager.isArabic()) "رُفع الحظر عن البصمة." else "The digest's block was lifted.")); search() },
                            { AdminToast.show(session.failureOf(it, if (app.sabbaq.LocaleManager.isArabic()) "تعذر رفع الحظر." else "Could not lift the block.")) })
                        busy = false
                    }
                }) { Text(stringResource(R.string.ad_sec_unblock_digest), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}
