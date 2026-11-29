package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import app.sabbaq.fleet.SocialLink
import app.sabbaq.fleet.SocialLinks
import app.sabbaq.admin.AdminRepository
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqTone
import app.sabbaq.ui.SocialStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The administration's rows (kind, link, shown), or null when the answer is not a list: shown as empty rows, one
 * saved by mistake wrote a blank over the real link.
 */
internal fun adminSocialRows(body: String): List<Triple<String, String, Boolean>>? = adminSocialRowsAt(body)?.map { Triple(it.kind, it.url, it.enabled) }

/** One row with the time it was last saved (audit 19 M-09: the server's «updated_at» was dropped). */
internal data class AdminSocialRow(val kind: String, val url: String, val enabled: Boolean, val updatedAt: java.time.Instant?)

internal fun adminSocialRowsAt(body: String): List<AdminSocialRow>? {
    val rows = runCatching { Json.parseToJsonElement(body) as JsonArray }.getOrNull() ?: return null
    return rows.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val kind = (o["kind"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        AdminSocialRow(kind, (o["url"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["enabled"] as? JsonPrimitive)?.booleanOrNull == true,
            (o["updated_at"] as? JsonPrimitive)?.contentOrNull?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() })
    }
}

/**
 * «حسابات سبّاق» (0032): the link of each social account and whether drivers see it. Each row is
 * checked like the server checks it (https on the platform's own domain) and saved on its own;
 * drivers see the switched-on ones in «الإعدادات» ← «مجتمع سبّاق», and the WhatsApp group also on
 * the support page.
 */
@Composable
internal fun AdminSocialLinksSection(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val urls = remember { mutableStateMapOf<String, String>() }
    val enabled = remember { mutableStateMapOf<String, Boolean>() }
    val errors = remember { mutableStateMapOf<String, String?>() }
    // What the server holds, so a change not yet saved is marked and «save» is offered only for a change (audit 19 M-09).
    val savedUrls = remember { mutableStateMapOf<String, String>() }
    val savedOn = remember { mutableStateMapOf<String, Boolean>() }
    val savedAt = remember { mutableStateMapOf<String, java.time.Instant?>() }
    var hiding by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        notice = null
        AdminRepository.socialLinksBody().fold({ body ->
            val rows = adminSocialRowsAt(body)
            if (rows == null) notice = failure(if (ar) "تعذر تحميل الروابط." else "Could not load the links.")
            else {
                rows.forEach { r -> urls[r.kind] = r.url; enabled[r.kind] = r.enabled; savedUrls[r.kind] = r.url; savedOn[r.kind] = r.enabled; savedAt[r.kind] = r.updatedAt }
                loaded = true
            }
        }, { notice = session.failureOf(it, if (ar) "تعذر تحميل الروابط." else "Could not load the links.") })
    }

    fun changed(kind: String) = app.sabbaq.admin.AdminSocialLinks.normalize(kind, urls[kind].orEmpty()) != savedUrls[kind].orEmpty() || (enabled[kind] == true) != (savedOn[kind] == true)
    // Hiding or clearing a link drivers see now is asked first (audit 19 M-09).
    fun takesAway(kind: String) = savedOn[kind] == true && savedUrls[kind].orEmpty().isNotEmpty() &&
        (enabled[kind] != true || app.sabbaq.admin.AdminSocialLinks.normalize(kind, urls[kind].orEmpty()).isEmpty())

    fun save(kind: String) {
        val url = app.sabbaq.admin.AdminSocialLinks.normalize(kind, urls[kind].orEmpty())
        urls[kind] = url
        val on = enabled[kind] == true
        errors[kind] = when {
            url.isNotEmpty() && !SocialLinks.valid(kind, url) -> if (ar) "الرابط يجب أن يكون https على موقع المنصة نفسها، مثل: ${app.sabbaq.admin.AdminSocialLinks.example(kind)}"
                else "The link must be https on the platform's own site, like: ${app.sabbaq.admin.AdminSocialLinks.example(kind)}"
            on && url.isEmpty() -> if (ar) "أضف الرابط قبل إظهاره للسائقين." else "Add the link before showing it to drivers."
            else -> null
        }
        if (errors[kind] != null) return
        scope.launch {
            saving = kind
            AdminRepository.setSocialLink(kind, url.ifEmpty { null }, on).fold({ body ->
                val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
                if ((o?.get("ok") as? JsonPrimitive)?.booleanOrNull == true) {
                    notice = success(if (ar) "حُفظ رابط ${SocialLinks.label(kind)}." else "${SocialLinks.label(kind)} link saved.")
                    // The administration app keeps no drivers' cache of the links (audit 19 D-04): the saved state is the server's.
                    savedUrls[kind] = url; savedOn[kind] = on; savedAt[kind] = java.time.Instant.now()
                } else notice = failure(if (ar) "رفض الخادم الرابط؛ تحقق منه." else "The server refused the link; check it.")
            }, { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
            saving = null
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-social"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "intro") {
            SabbaqCard(title = stringResource(R.string.ad_sabbaq_accounts),
                subtitle = stringResource(R.string.ad_drivers_see_them_in_settings)) {
                AdminNoticeLine(notice)
                // A failed load offers a retry; it stayed on «loading» for good.
                if (!loaded && notice?.tone == SabbaqTone.Error) SabbaqButton(stringResource(app.sabbaq.R.string.ss_retry), onClick = { reload++ })
                else if (!loaded) Text(stringResource(app.sabbaq.R.string.ref_loading))
            }
        }
        if (loaded) items(SocialLinks.KINDS, key = { it }) { kind ->
            SabbaqCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(SocialStyle.color(kind)), contentAlignment = Alignment.Center) {
                        Icon(SocialStyle.icon(kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(SocialLinks.label(kind), style = MaterialTheme.typography.titleSmall)
                        Text(if (changed(kind)) stringResource(R.string.ad_social_unsaved) else savedAt[kind]?.let { stringResource(R.string.ad_social_saved_at, formatDateTime(it)) }.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (changed(kind)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(if (enabled[kind] == true) (stringResource(R.string.ad_shown)) else (stringResource(R.string.ad_hidden)),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Switch(checked = enabled[kind] == true, enabled = saving == null, onCheckedChange = { enabled[kind] = it; errors[kind] = null },
                        modifier = Modifier.testTag("admin-social-on-$kind"))
                }
                AdminField(stringResource(R.string.ad_link), urls[kind].orEmpty(), { urls[kind] = it.trim(); errors[kind] = null },
                    maxLength = 300, ltr = true, keyboard = KeyboardType.Uri, hint = app.sabbaq.admin.AdminSocialLinks.example(kind), error = errors[kind],
                    enabled = saving == null, modifier = Modifier.testTag("admin-social-url-$kind"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SabbaqButton(stringResource(R.string.ad_save), fillWidth = false, busy = saving == kind, busyText = stringResource(app.sabbaq.R.string.ma_logout_saving_btn),
                        enabled = saving == null && changed(kind), onClick = { if (takesAway(kind)) hiding = kind else save(kind) })
                    // Tried as it will be saved: a pasted «?s=…» or a 05… number is normalized first (audit 19 M-09).
                    val url = app.sabbaq.admin.AdminSocialLinks.normalize(kind, urls[kind].orEmpty())
                    if (SocialLinks.valid(kind, url)) TextButton(onClick = { SocialLinks.open(context, SocialLink(kind, url)) }) {
                        Text(stringResource(R.string.ad_try_the_link))
                    }
                }
            }
        }
    }

    hiding?.let { kind ->
        AdminConfirm(stringResource(R.string.ad_social_hide_t, SocialLinks.label(kind)), stringResource(R.string.ad_social_hide_q),
            stringResource(R.string.ad_save), onConfirm = { save(kind) }, onDismiss = { hiding = null }, destructive = true)
    }
}
