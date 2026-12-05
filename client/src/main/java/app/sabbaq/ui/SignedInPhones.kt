package app.sabbaq.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.network.SupabaseClient
import java.time.Instant
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/** One sign-in of the account on a phone (my_sessions, 0137; audit 14 §8.1). */
data class SignedInPhone(val id: String, val usedAt: Instant?, val device: String?, val current: Boolean)

object SignedInPhones {
    /** The server's list, newest first; null when the answer is not the list (a failure, not «none»). */
    fun parse(body: String): List<SignedInPhone>? {
        val arr = runCatching { Json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return null
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val id = s("id") ?: return@mapNotNull null
            SignedInPhone(id, s("used_at")?.let(::instant), s("device")?.takeIf { it.isNotBlank() },
                (o["current"] as? JsonPrimitive)?.booleanOrNull == true)
        }
    }

    private fun instant(raw: String): Instant? {
        val x = raw.trim().replace(" ", "T").let { t -> ZONE_HOURS.replace(t) { m -> m.value + ":00" } }
        return runCatching { Instant.parse(x) }.getOrNull() ?: runCatching { java.time.OffsetDateTime.parse(x).toInstant() }.getOrNull()
    }

    /** A user agent cut to the phone's model where it names one («…; SM-A525F Build/…» -> «SM-A525F»). */
    fun deviceName(agent: String?): String? {
        val a = agent ?: return null
        Regex(";\\s*([^;()]+?)\\s+Build/").find(a)?.let { return it.groupValues[1].trim() }
        return a.take(40)
    }
}

/**
 * The phones signed in to this account, and ending the others: a Google account had no way to end a session a lost or
 * taken phone kept (no password to change). The current phone stays signed in.
 */
@Composable
internal fun SignedInPhonesCard() {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<SignedInPhone>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val endedText = stringResource(R.string.acc_sessions_ended)
    val failedText = stringResource(R.string.acc_sessions_end_failed)
    LaunchedEffect(reload) {
        failed = false
        SupabaseClient.driverRpc("my_sessions").fold(
            { body -> SignedInPhones.parse(body)?.let { rows = it } ?: run { failed = true } },
            { failed = true })
    }
    SabbaqCard(title = stringResource(R.string.acc_sessions_title), subtitle = stringResource(R.string.acc_sessions_sub),
        modifier = Modifier.testTag("account-sessions")) {
        val list = rows
        when {
            list == null && failed -> {
                Text(stringResource(R.string.acc_sessions_failed), color = MaterialTheme.colorScheme.error)
                SabbaqButton(stringResource(R.string.ss_retry), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, fillWidth = false)
            }
            list == null -> Text(stringResource(R.string.ref_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                list.forEachIndexed { i, p ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(SignedInPhones.deviceName(p.device) ?: stringResource(R.string.acc_sessions_phone), style = MaterialTheme.typography.titleSmall)
                        Text((if (p.current) stringResource(R.string.acc_sessions_this_phone) + " · " else "") +
                            (p.usedAt?.let { formatSaudiDate(it) } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (list.count { !it.current } > 0) SabbaqButton(stringResource(R.string.acc_sessions_end_others), busy = busy,
                    style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("account-sessions-end"), onClick = {
                        scope.launch {
                            busy = true
                            SupabaseClient.driverRpc("revoke_my_session", buildJsonObject { }).fold(
                                { message = endedText; reload++ }, { message = failedText })
                            busy = false
                        }
                    })
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** Compiled once, not on every call (Gemini 279 #68). */
private val ZONE_HOURS = Regex("([+-]\\d{2})$")
