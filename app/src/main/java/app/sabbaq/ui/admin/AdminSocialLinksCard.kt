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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import app.sabbaq.LocaleManager
import app.sabbaq.fleet.SocialLink
import app.sabbaq.fleet.SocialLinks
import app.sabbaq.network.SupabaseClient
import app.sabbaq.ui.SabbaqAnimatedMessage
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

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
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload) {
        SupabaseClient.adminRpc("admin_social_links").fold({ body ->
            runCatching { Json.parseToJsonElement(body) as JsonArray }.getOrNull().orEmpty().forEach { e ->
                val o = e as? JsonObject ?: return@forEach
                val kind = (o["kind"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                urls[kind] = (o["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                enabled[kind] = (o["enabled"] as? JsonPrimitive)?.booleanOrNull == true
            }
            loaded = true
        }, { notice = session.failureOf(it, if (ar) "تعذر تحميل الروابط." else "Could not load the links.") })
    }

    fun save(kind: String) {
        val url = SocialLinks.normalize(kind, urls[kind].orEmpty())
        urls[kind] = url
        val on = enabled[kind] == true
        errors[kind] = when {
            url.isNotEmpty() && !SocialLinks.valid(kind, url) -> if (ar) "الرابط يجب أن يكون https على موقع المنصة نفسها، مثل: ${SocialLinks.example(kind)}"
                else "The link must be https on the platform's own site, like: ${SocialLinks.example(kind)}"
            on && url.isEmpty() -> if (ar) "أضف الرابط قبل إظهاره للسائقين." else "Add the link before showing it to drivers."
            else -> null
        }
        if (errors[kind] != null) return
        scope.launch {
            saving = kind
            SupabaseClient.adminRpc("admin_set_social_link", buildJsonObject {
                put("p_kind", kind); put("p_url", url.ifEmpty { null }); put("p_enabled", on)
            }).fold({ body ->
                val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
                if ((o?.get("ok") as? JsonPrimitive)?.booleanOrNull == true) {
                    notice = success(if (ar) "حُفظ رابط ${SocialLinks.label(kind)}." else "${SocialLinks.label(kind)} link saved.")
                    runCatching { SocialLinks.refresh() }
                } else notice = failure(if (ar) "رفض الخادم الرابط؛ تحقق منه." else "The server refused the link; check it.")
            }, { notice = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") })
            saving = null
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-social"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "intro") {
            SabbaqCard(title = if (ar) "حسابات سبّاق" else "Sabbaq accounts", icon = Icons.Outlined.Groups,
                subtitle = if (ar) "يراها السائقون في «الإعدادات» ← «مجتمع سبّاق» متى كان الرابط مضبوطًا والمفتاح شغّالًا، ومجموعة واتساب أيضًا في صفحة الدعم. الرابط الفارغ يخفي المنصة."
                    else "Drivers see them in «Settings» → «Sabbaq community» when the link is set and switched on; the WhatsApp group also on the support page. An empty link hides the platform.") {
                SabbaqAnimatedMessage(notice?.text, notice?.tone ?: SabbaqTone.Info)
                if (!loaded) Text(if (ar) "جارٍ التحميل…" else "Loading…")
            }
        }
        if (loaded) items(SocialLinks.KINDS, key = { it }) { kind ->
            SabbaqCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(SocialStyle.color(kind)), contentAlignment = Alignment.Center) {
                        Icon(SocialStyle.icon(kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Text(SocialLinks.label(kind), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text(if (enabled[kind] == true) (if (ar) "ظاهر" else "Shown") else (if (ar) "مخفي" else "Hidden"),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Switch(checked = enabled[kind] == true, enabled = saving == null, onCheckedChange = { enabled[kind] = it; errors[kind] = null },
                        modifier = Modifier.testTag("admin-social-on-$kind"))
                }
                AdminField(if (ar) "الرابط" else "Link", urls[kind].orEmpty(), { urls[kind] = it.trim(); errors[kind] = null },
                    maxLength = 300, ltr = true, keyboard = KeyboardType.Uri, hint = SocialLinks.example(kind), error = errors[kind],
                    enabled = saving == null, modifier = Modifier.testTag("admin-social-url-$kind"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SabbaqButton(if (ar) "حفظ" else "Save", fillWidth = false, busy = saving == kind, busyText = if (ar) "جارٍ الحفظ…" else "Saving…",
                        enabled = saving == null, onClick = { save(kind) })
                    val url = urls[kind].orEmpty()
                    if (SocialLinks.valid(kind, url)) TextButton(onClick = { SocialLinks.open(context, SocialLink(kind, url)) }) {
                        Text(if (ar) "جرّب الرابط" else "Try the link")
                    }
                }
            }
        }
    }
}
