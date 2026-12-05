package app.sabbaq.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.network.DeviceAgent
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
import kotlinx.serialization.json.put

/** One sign-in of the account on a phone (my_sessions, 0137; audit 14 §8.1). */
data class SignedInPhone(val id: String, val usedAt: Instant?, val device: String?, val current: Boolean)

object SignedInPhones {
    /** A sign-in not used for this long is said to be idle: a phone sold, lost or reset keeps its session for ever. */
    const val IDLE_DAYS = 30L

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

    /** This phone first, then the others by their last use, newest first. */
    fun ordered(list: List<SignedInPhone>): List<SignedInPhone> =
        list.sortedWith(compareByDescending<SignedInPhone> { it.current }.thenByDescending { it.usedAt ?: Instant.EPOCH })

    fun idle(p: SignedInPhone, now: Instant): Boolean =
        !p.current && (p.usedAt == null || p.usedAt.isBefore(now.minusSeconds(IDLE_DAYS * 86_400)))

    private fun instant(raw: String): Instant? {
        val x = raw.trim().replace(" ", "T").let { t -> ZONE_HOURS.replace(t) { m -> m.value + ":00" } }
        return runCatching { Instant.parse(x) }.getOrNull() ?: runCatching { java.time.OffsetDateTime.parse(x).toInstant() }.getOrNull()
    }

    /** The phone a session's stored agent names, or null when it names none (sign-ins before the app sent its name). */
    fun deviceName(agent: String?): String? = DeviceAgent.deviceName(agent)
}

/**
 * The phones signed in to this account, and ending one or all the others: a Google account had no way to end a session a
 * lost or taken phone kept (no password to change). The current phone stays signed in. Each phone by its name and last
 * use, every ending asked first (owner, 2026-12-05: every phone read «okhttp/4.12.0» and one tap ended them all).
 */
@Composable
internal fun SignedInPhonesCard() {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<SignedInPhone>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    // The phone whose sign-in is about to end, or ALL for every other one; the question waits for the driver.
    var asking by remember { mutableStateOf<String?>(null) }
    val unnamed = stringResource(R.string.acc_sessions_unnamed)
    val endedOthers = stringResource(R.string.acc_sessions_ended)
    val endFailed = stringResource(R.string.acc_sessions_end_failed)
    val gone = stringResource(R.string.acc_sessions_gone)
    val endedOneFormat = stringResource(R.string.acc_sessions_ended_one)
    LaunchedEffect(reload) {
        failed = false
        SupabaseClient.driverRpc("my_sessions").fold(
            { body -> SignedInPhones.parse(body)?.let { rows = SignedInPhones.ordered(it) } ?: run { failed = true } },
            { failed = true })
    }
    fun nameOf(p: SignedInPhone) = SignedInPhones.deviceName(p.device) ?: unnamed
    fun end(target: String) {
        val one = rows?.firstOrNull { it.id == target }
        scope.launch {
            busy = target
            val args = if (target == ALL) buildJsonObject { } else buildJsonObject { put("p_session", target) }
            SupabaseClient.driverRpc("revoke_my_session", args).fold({ body ->
                val reply = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                val error = (reply?.get("error") as? JsonPrimitive)?.contentOrNull
                message = when {
                    error == "not_found" -> gone
                    error != null -> endFailed
                    one != null -> endedOneFormat.format(nameOf(one))
                    else -> endedOthers
                }
                reload++
            }, { message = endFailed })
            busy = null
        }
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
                val now = Instant.now()
                list.forEachIndexed { i, p ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(nameOf(p), style = MaterialTheme.typography.titleSmall)
                            Text(when {
                                    p.current -> stringResource(R.string.acc_sessions_this_phone)
                                    p.usedAt != null -> stringResource(R.string.acc_sessions_last_used, relativeTime(p.usedAt.toEpochMilli()))
                                    else -> ""
                                }, style = MaterialTheme.typography.bodySmall,
                                color = if (p.current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            if (SignedInPhones.idle(p, now)) Text(stringResource(R.string.acc_sessions_idle, SignedInPhones.IDLE_DAYS.toInt()),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (!p.current) SabbaqButton(stringResource(R.string.acc_sessions_end_one), onClick = { message = null; asking = p.id },
                            style = SabbaqButtonStyle.Secondary, fillWidth = false, busy = busy == p.id, enabled = busy == null,
                            modifier = Modifier.testTag("account-session-end-${p.id}"))
                    }
                }
                val others = list.count { !it.current }
                if (others == 0) Text(stringResource(R.string.acc_sessions_only_this), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (others > 1) SabbaqButton(stringResource(R.string.acc_sessions_end_others, others), busy = busy == ALL, enabled = busy == null,
                    style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("account-sessions-end"),
                    onClick = { message = null; asking = ALL })
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    asking?.let { target ->
        val list = rows.orEmpty()
        val one = list.firstOrNull { it.id == target }
        val others = list.count { !it.current }
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(if (one != null) stringResource(R.string.acc_sessions_end_one_title, nameOf(one))
                else stringResource(R.string.acc_sessions_end_others_title)) },
            text = { Text(if (one != null) stringResource(R.string.acc_sessions_end_one_text)
                else stringResource(R.string.acc_sessions_end_others_text, others)) },
            confirmButton = {
                TextButton(onClick = { asking = null; end(target) }, modifier = Modifier.testTag("account-sessions-confirm")) {
                    Text(stringResource(R.string.acc_sessions_end_one), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
}

/** The «every other phone» target of an ending, beside one session's id. */
private const val ALL = "*"

/** Compiled once, not on every call (Gemini 279 #68). */
private val ZONE_HOURS = Regex("([+-]\\d{2})$")
