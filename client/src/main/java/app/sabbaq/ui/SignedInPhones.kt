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

/** One phone in the list: its sign-ins, newest first. */
data class PhoneGroup(val name: String?, val sessions: List<SignedInPhone>) {
    val current: Boolean get() = sessions.any { it.current }
    val lastUsed: Instant? get() = sessions.mapNotNull { it.usedAt }.maxOrNull()
    /** What «إنهاء الدخول» ends on this row: every sign-in but this phone's own. */
    val endable: List<String> get() = sessions.filterNot { it.current }.map { it.id }
}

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

    /** Phones shown before «عرض كل الجوالات»: this one and the three used last. */
    const val SHOWN = 4

    /** This phone first, then the others by their last use, newest first. */
    fun ordered(list: List<SignedInPhone>): List<SignedInPhone> =
        list.sortedWith(compareByDescending<SignedInPhone> { it.current }.thenByDescending { it.usedAt ?: Instant.EPOCH })

    fun idle(p: SignedInPhone, now: Instant): Boolean =
        !p.current && (p.usedAt == null || p.usedAt.isBefore(now.minusSeconds(IDLE_DAYS * 86_400)))

    /**
     * One row per phone: every sign-in of the same phone name together (each sign-in leaves its own session, so a phone
     * signed in five times was five rows). This phone's own session is a row of its own, never grouped: another phone of
     * the same model is not this one. Sign-ins that name no phone (before the app sent its name) are one row.
     */
    fun grouped(list: List<SignedInPhone>): List<PhoneGroup> {
        val current = list.filter { it.current }.map { PhoneGroup(deviceName(it.device), listOf(it)) }
        val others = list.filterNot { it.current }.groupBy { deviceName(it.device) }
            .map { (name, sessions) -> PhoneGroup(name, ordered(sessions)) }
            .sortedByDescending { it.lastUsed ?: Instant.EPOCH }
        return current + others
    }

    fun idle(g: PhoneGroup, now: Instant): Boolean = !g.current && g.sessions.all { idle(it, now) }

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
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showAll by remember { mutableStateOf(false) }
    // Folded by default: the count and any unused phone, then the list on request (owner: not a long list on «حسابي»).
    var open by remember { mutableStateOf(false) }
    // The ending about to happen, asked first: one phone's sign-ins, the idle ones, or every other phone.
    var asking by remember { mutableStateOf<Ending?>(null) }
    val unnamed = stringResource(R.string.acc_sessions_unnamed)
    val endedOthers = stringResource(R.string.acc_sessions_ended)
    val endFailed = stringResource(R.string.acc_sessions_end_failed)
    val endedOneFormat = stringResource(R.string.acc_sessions_ended_one)
    val endedIdleFormat = stringResource(R.string.acc_sessions_ended_idle)
    LaunchedEffect(reload) {
        failed = false
        SupabaseClient.driverRpc("my_sessions").fold(
            { body -> SignedInPhones.parse(body)?.let { rows = it } ?: run { failed = true } },
            { failed = true })
    }
    fun nameOf(g: PhoneGroup) = g.name ?: unnamed
    fun end(ending: Ending) {
        scope.launch {
            busy = true
            // Every other phone is one call; a phone or the idle ones end session by session (the server ends one id
            // at a time). An id already gone («not_found») is not a failure: it has ended either way.
            val ok = if (ending.ids == null) SupabaseClient.driverRpc("revoke_my_session", buildJsonObject { }).isSuccess
            else ending.ids.map { id ->
                SupabaseClient.driverRpc("revoke_my_session", buildJsonObject { put("p_session", id) }).fold({ body ->
                    val error = (runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()?.get("error") as? JsonPrimitive)?.contentOrNull
                    error == null || error == "not_found"
                }, { false })
            }.all { it }
            message = when {
                !ok -> endFailed
                ending.ids == null -> endedOthers
                ending.phone != null -> endedOneFormat.format(ending.phone)
                else -> endedIdleFormat.format(ArabicCount.phones(ending.phones))
            }
            reload++
            busy = false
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
                val groups = SignedInPhones.grouped(list)
                Text(stringResource(R.string.acc_sessions_count, ArabicCount.phones(groups.size)), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("account-sessions-count"))
                if (!open) {
                    val idleCount = groups.count { SignedInPhones.idle(it, now) }
                    if (idleCount > 0) Text(stringResource(R.string.acc_sessions_idle_note, ArabicCount.phones(idleCount)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    if (groups.size > 1) SabbaqButton(stringResource(R.string.acc_sessions_open), onClick = { open = true },
                        style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("account-sessions-open"))
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    return@SabbaqCard
                }
                val shown = if (showAll) groups else groups.take(SignedInPhones.SHOWN)
                shown.forEachIndexed { i, g ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(nameOf(g) + if (g.sessions.size > 1) " · " + stringResource(R.string.acc_sessions_times, ArabicCount.times(g.sessions.size)) else "",
                                style = MaterialTheme.typography.titleSmall)
                            Text(when {
                                    g.current -> stringResource(R.string.acc_sessions_this_phone)
                                    g.lastUsed != null -> stringResource(R.string.acc_sessions_last_used, relativeTime(g.lastUsed!!.toEpochMilli()))
                                    else -> ""
                                }, style = MaterialTheme.typography.bodySmall,
                                color = if (g.current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            if (SignedInPhones.idle(g, now)) Text(stringResource(R.string.acc_sessions_idle, SignedInPhones.IDLE_DAYS.toInt()),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (g.endable.isNotEmpty()) SabbaqButton(stringResource(R.string.acc_sessions_end_one),
                            onClick = { message = null; asking = Ending(g.endable, nameOf(g)) },
                            style = SabbaqButtonStyle.Secondary, fillWidth = false, enabled = !busy,
                            modifier = Modifier.testTag("account-session-end-$i"))
                    }
                }
                if (groups.size > SignedInPhones.SHOWN) TextButton(onClick = { showAll = !showAll }, modifier = Modifier.testTag("account-sessions-all")) {
                    Text(if (showAll) stringResource(R.string.acc_sessions_fewer)
                        else stringResource(R.string.acc_sessions_all, groups.size))
                }
                val others = groups.count { !it.current }
                if (others == 0) Text(stringResource(R.string.acc_sessions_only_this), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val idle = groups.filter { SignedInPhones.idle(it, now) }
                if (idle.size > 1) SabbaqButton(stringResource(R.string.acc_sessions_end_idle, idle.size), busy = busy, enabled = !busy,
                    style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("account-sessions-end-idle"),
                    onClick = { message = null; asking = Ending(idle.flatMap { it.endable }, null, idle.size) })
                if (others > 1) SabbaqButton(stringResource(R.string.acc_sessions_end_others, others), busy = busy, enabled = !busy,
                    style = SabbaqButtonStyle.Secondary, modifier = Modifier.testTag("account-sessions-end"),
                    onClick = { message = null; asking = Ending(null, null, others) })
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                // Closed again in one tap, so nothing below the card is twenty rows away.
                TextButton(onClick = { open = false; showAll = false }, modifier = Modifier.testTag("account-sessions-close")) {
                    Text(stringResource(R.string.acc_sessions_close))
                }
            }
        }
    }
    asking?.let { ending ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(when {
                ending.phone != null -> stringResource(R.string.acc_sessions_end_one_title, ending.phone)
                ending.ids != null -> stringResource(R.string.acc_sessions_end_idle_title, ArabicCount.phones(ending.phones))
                else -> stringResource(R.string.acc_sessions_end_others_title)
            }) },
            text = { Text(if (ending.phone != null) stringResource(R.string.acc_sessions_end_one_text)
                else stringResource(R.string.acc_sessions_end_others_text, ArabicCount.phones(ending.phones))) },
            confirmButton = {
                TextButton(onClick = { asking = null; end(ending) }, modifier = Modifier.testTag("account-sessions-confirm")) {
                    Text(stringResource(R.string.acc_sessions_end_one), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.ss_cancel)) } },
        )
    }
}

/** An ending: [ids] the sign-ins it ends (null = every phone but this one), [phone] the one phone named, [phones] how many. */
private data class Ending(val ids: List<String>?, val phone: String?, val phones: Int = 1)

/** Compiled once, not on every call (Gemini 279 #68). */
private val ZONE_HOURS = Regex("([+-]\\d{2})$")
