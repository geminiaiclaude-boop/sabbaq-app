package app.sabbaq.ui.admin

import kotlinx.coroutines.launch
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import android.os.SystemClock
import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.ui.SabbaqLocale
import app.sabbaq.ui.SabbaqTone
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A feedback line under a section: the text, how it reads (info, success, error), and an optional action on the bar
 * («حاول مرة أخرى»; Gemini 279 #184). */
data class AdminNotice(val text: String, val tone: SabbaqTone, val action: AdminNoticeAction? = null)

/** A button on the floating bar: its words and what it does. */
class AdminNoticeAction(val label: String, val run: () -> Unit)

/**
 * What a part of a screen shows while it reads (Gemini 279 #184): reading, the answer, or why reading failed. One value
 * instead of a list and a separate «failed» flag that could disagree.
 */
sealed interface AdminUiState<out T> {
    /** The answer when there is one. */
    val value: T? get() = null

    data object Loading : AdminUiState<Nothing>
    data class Ready<out T>(override val value: T) : AdminUiState<T>
    data class Failed(val notice: AdminNotice) : AdminUiState<Nothing>
}

internal fun info(text: String) = AdminNotice(text, SabbaqTone.Info)
internal fun success(text: String) = AdminNotice(text, SabbaqTone.Success)
internal fun failure(text: String) = AdminNotice(text, SabbaqTone.Error)

/**
 * The admin session as the screen sees it: when the server refuses the session the whole panel
 * locks, and inactivity locks it after 15 minutes.
 */
@Stable
/**
 * Says a list stopped at its server limit (audit 05 M-08): the newest [cap] are shown and the rest are not, which looked
 * like the whole list before.
 */
@androidx.compose.runtime.Composable
internal fun AdminCapNote(shown: Int, cap: Int) {
    if (shown >= cap) androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.ad_list_capped, cap),
        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The panel's lock and role. One per signed-in session, held by the process (audit 18 C1: the panel made a new one on
 * every rotation or language change, unlocked, and the idle lock fell away). A process started again finds the panel
 * locked: the phone's own confirmation opens it.
 */
class AdminSession(startLocked: Boolean = false) {
    var locked by mutableStateOf<String?>(if (startLocked) startReason() else null)
        private set
    @Volatile private var lastActivity = clock()

    fun touch() { lastActivity = clock() }

    fun idleMillis(): Long = clock() - lastActivity

    fun lock(reason: String) { if (locked == null) locked = reason }

    /**
     * Locks now if the panel sat idle past the limit, and says whether it is locked. Every loader that wakes when the
     * screen returns asks it first (audit 05 M-04): they woke in the same frame as the idle check and read a support
     * conversation before the lock fell.
     */
    fun lockIfIdle(): Boolean {
        if (idleMillis() >= idleLimitMillis) lock(if (LocaleManager.isArabic()) "انتهت الجلسة بسبب عدم النشاط." else "The session ended due to inactivity.")
        return locked != null
    }

    fun unlock() { locked = null; touch() }

    /** The administrator's role (0124); a limited one is refused calls outside it, which does not end the session. */
    // Nothing but the home page until the server names the role (Gemini 279 #179).
    var role by mutableStateOf(AdminRoles.UNKNOWN)

    @Volatile private var rechecking = false

    /** Asks the server for this account's role once at a time; not an administrator any more, or another role, locks. */
    private fun recheckRole() {
        if (rechecking) return
        rechecking = true
        val held = role
        roleScope.launch {
            val answer = app.sabbaq.admin.AdminRepository.myRole()
            rechecking = false
            val gone = answer.isFailure && SupabaseClient.featureFailureOf(answer.exceptionOrNull()) == FeatureFailure.SESSION
            val changed = answer.isSuccess && AdminRoles.of(answer.getOrNull()) != held
            if (gone || changed) lock(if (LocaleManager.isArabic()) "تغيّرت صلاحيات هذا الحساب أو أُزيلت؛ أكّد من جديد." else "This account's role changed or was removed; confirm again.")
        }
    }

    /**
     * The message for a failed operation. A refused session locks the panel at once, so nothing
     * else is attempted on a session the server no longer accepts.
     */
    fun failureOf(error: Throwable?, fallback: String): AdminNotice {
        val kind = SupabaseClient.featureFailureOf(error)
        // A limited role's 403 may be a call outside the role or a role taken away: the session is asked again, and a
        // panel whose account is no longer an administrator, or whose role changed, locks (audit 19 H-01: it never did).
        // A 401 is the session itself and locks every role.
        val status = (error as? SupabaseClient.FeatureException)?.status
        if (kind == FeatureFailure.SESSION && role != AdminRoles.FULL && status != 401) {
            recheckRole()
            return failure(if (LocaleManager.isArabic())
            "هذه العملية خارج صلاحيات دورك (${AdminRoles.label(role)})، أو انتهت الجلسة." else "This operation is outside your role (${AdminRoles.label(role)}), or the session ended.")
        }
        if (kind == FeatureFailure.SESSION) lock(if (LocaleManager.isArabic()) "انتهت الجلسة أو لم يعد الحساب مخوّلًا لتنفيذ هذه العملية." else "The session ended or the account is no longer authorized to perform this operation.")
        return failure(when (kind) {
            FeatureFailure.OFFLINE -> (if (LocaleManager.isArabic()) "لا يوجد اتصال بالشبكة؛ لم تُرسل أي عملية." else "No network connection; no operation was sent.")
            FeatureFailure.SESSION -> (if (LocaleManager.isArabic()) "انتهت الجلسة أو لم يعد الحساب مخوّلًا لتنفيذ هذه العملية." else "The session ended or the account is no longer authorized to perform this operation.")
            // The server's own refusal in words when it named one (review admin #6), else the caller's sentence.
            else -> app.sabbaq.admin.AdminErrors.text(app.sabbaq.admin.AdminErrors.codeOf(error))?.let { "$fallback $it".trim() } ?: fallback
        })
    }

    /**
     * One way for every administration call (Gemini 279 #21): its failure goes through [failureOf] (a refused session
     * locks, a limited role is asked again, the server's refusal is said in words) and, when [toast], floats; the
     * result is returned as it came, so a card still draws its own failure and retry.
     */
    suspend fun <T> call(fallback: String, toast: Boolean = false, block: suspend () -> Result<T>): Result<T> {
        val result = try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
        result.exceptionOrNull()?.let { val notice = failureOf(it, fallback); if (toast) AdminToast.show(notice) }
        return result
    }

    companion object {
        const val IDLE_LIMIT_MILLIS = 15 * 60 * 1000L

        /** Where a role check outlives the screen that asked it. */
        private val roleScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

        /** The elapsed clock (it counts deep sleep, so a phone left asleep is idle); a JVM test sets its own. */
        @Volatile internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

        /** The idle limit the administrator chose (1, 5 or 15 minutes; audit 18 §8.3), set from the app's settings. */
        @Volatile var idleLimitMillis: Long = IDLE_LIMIT_MILLIS

        @Volatile private var held: AdminSession? = null

        /** The session the panel shows; a new process starts locked. */
        fun current(): AdminSession = held ?: synchronized(this) { held ?: AdminSession(startLocked = true).also { held = it } }

        /** A fresh sign-in: open, nothing to confirm again. */
        fun fresh() { synchronized(this) { held = AdminSession() } }

        /** Signed out: the next one starts again. */
        fun clear() { synchronized(this) { held = null } }

        private fun startReason() = if (LocaleManager.isArabic()) "أكّد أنك صاحب الجوال لفتح اللوحة." else "Confirm it is you to open the panel."
    }
}

// Built for each use, so a language changed inside the session is followed (audit 21 MED-05.4).
private val dateTimeFormat: DateTimeFormatter get() = DateTimeFormatter.ofPattern("MM/dd HH:mm", SabbaqLocale)
private val dateFormat: DateTimeFormatter get() = DateTimeFormatter.ofPattern("yyyy/MM/dd", SabbaqLocale)
private val fullFormat: DateTimeFormatter get() = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", SabbaqLocale)

/** A version, an id or a code kept left-to-right inside an Arabic sentence (MED-05.3): its dots and dashes stay in place. */
internal fun ltr(text: String?): String = if (text.isNullOrEmpty()) text.orEmpty() else "\u2066$text\u2069"

/** A server timestamp in local time; text that is no timestamp is shown as it came (audit A6-20: raw UTC was 3 h off). */
internal fun formatServerTime(raw: String?): String = raw?.let { r -> runCatching { java.time.OffsetDateTime.parse(r.trim().replace(' ', 'T')).toInstant() }.getOrNull()?.let(::formatDateTime) ?: r.take(16).replace('T', ' ') } ?: formatDateTime(null)
internal fun formatDateTime(value: Instant?): String = value?.atZone(ZoneId.systemDefault())?.format(dateTimeFormat) ?: (if (LocaleManager.isArabic()) "غير محدد" else "Not set")
internal fun formatDate(value: Instant?): String = value?.atZone(ZoneId.systemDefault())?.format(dateFormat) ?: (if (LocaleManager.isArabic()) "غير محدد" else "Not set")
internal fun formatFull(value: Instant?): String = value?.atZone(ZoneId.systemDefault())?.format(fullFormat) ?: (if (LocaleManager.isArabic()) "غير محدد" else "Not set")

internal val monoStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)

/** Asks before an action that reaches every driver or cannot be undone. */
@Composable
internal fun AdminConfirm(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit,
                           destructive: Boolean = false) {
    // A dangerous action asks the phone's own unlock first (audit 18 §8.2): a phone left open is not enough to delete,
    // block, publish to the fleet or change an administrator. A phone with no lock has nothing to ask.
    var unavailable by remember { mutableStateOf(false) }
    val stepUp = rememberDeviceConfirm(onUnavailable = { unavailable = true }) { onDismiss(); onConfirm() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(if (unavailable) text + "\n\n" + stringResource(R.string.adm_lock_unavailable) else text) },
        confirmButton = { TextButton(onClick = { if (destructive) stepUp() else { onDismiss(); onConfirm() } }) {
            Text(confirm, color = if (destructive) androidx.compose.material3.MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } },
    )
}

/**
 * A fleet-wide administration action waiting for a yes: what it changes for every driver is said before it is sent.
 * [subject] names what is changed (a button id, a word, a version, a country); [detail] the decision of a proposal.
 */
internal class AdminAsk(
    val kind: Kind,
    val subject: String = "",
    val detail: String = "",
    val impact: app.sabbaq.admin.AdminFleet.ReleaseImpact? = null,
    val minimum: Long? = null,
    val run: () -> Unit,
) {
    enum class Kind { LEXICON, ACCEPT_ID_ON, ACCEPT_ID_OFF, PROPOSAL, PROFILE_PUBLISH, ZONES_SAVE, PLACES_ON, PLACES_OFF, GEOCODE_ON, GEOCODE_OFF, SHARE_ON, SHARE_OFF, KEY_REMOVE, DISCARD, RELEASE }
}

/** The confirmation for [ask]; nothing while it is null. */
@Composable
internal fun AdminAskDialog(ask: AdminAsk?, onDone: () -> Unit) {
    ask ?: return
    val s = ask.subject
    val (title, text, confirm) = when (ask.kind) {
        // The words added and removed against the loaded lexicon, or that nothing changes (review admin #22).
        AdminAsk.Kind.LEXICON -> Triple(stringResource(R.string.ad_ask_lexicon_t),
            stringResource(R.string.ad_ask_lexicon) + "\n\n" + s.ifEmpty { stringResource(R.string.ad_ask_lexicon_same) },
            stringResource(R.string.ad_ask_publish))
        AdminAsk.Kind.ACCEPT_ID_ON -> Triple(stringResource(R.string.ad_ask_accept_on_t), stringResource(R.string.ad_ask_accept_on, s), stringResource(R.string.ad_approve))
        AdminAsk.Kind.ACCEPT_ID_OFF -> Triple(stringResource(R.string.ad_ask_accept_off_t), stringResource(R.string.ad_ask_accept_off, s), stringResource(R.string.ad_withdraw_2))
        AdminAsk.Kind.PROPOSAL -> {
            val decision = stringResource(when (ask.detail) { "approve" -> R.string.ad_approve; "reject" -> R.string.ad_reject; else -> R.string.ad_revert })
            Triple(stringResource(R.string.ad_ask_proposal_t), stringResource(R.string.ad_ask_proposal, s, decision), decision)
        }
        AdminAsk.Kind.PROFILE_PUBLISH -> Triple(stringResource(R.string.ad_ask_profile_t), stringResource(R.string.ad_ask_profile, s), stringResource(R.string.ad_ask_publish))
        AdminAsk.Kind.ZONES_SAVE -> Triple(stringResource(R.string.ad_ask_zones_t),
            stringResource(R.string.ad_ask_zones, s) + ask.detail.takeIf { it.isNotBlank() }?.let { "\n\n$it" }.orEmpty(), stringResource(R.string.ad_ask_save))
        AdminAsk.Kind.PLACES_ON -> Triple(stringResource(R.string.ad_ask_places_on_t), stringResource(R.string.ad_ask_places_on), stringResource(R.string.ad_ask_turn_on))
        AdminAsk.Kind.PLACES_OFF -> Triple(stringResource(R.string.ad_ask_places_off_t), stringResource(R.string.ad_ask_places_off), stringResource(R.string.ad_ask_turn_off))
        AdminAsk.Kind.GEOCODE_ON -> Triple(stringResource(R.string.ad_ask_geocode_on_t), stringResource(R.string.ad_ask_geocode_on), stringResource(R.string.ad_ask_turn_on))
        AdminAsk.Kind.GEOCODE_OFF -> Triple(stringResource(R.string.ad_ask_geocode_off_t), stringResource(R.string.ad_ask_geocode_off), stringResource(R.string.ad_ask_turn_off))
        AdminAsk.Kind.SHARE_ON -> Triple(stringResource(R.string.ad_ask_share_on_t), stringResource(R.string.ad_ask_share_on), stringResource(R.string.ad_ask_turn_on))
        AdminAsk.Kind.SHARE_OFF -> Triple(stringResource(R.string.ad_ask_share_off_t), stringResource(R.string.ad_ask_share_off), stringResource(R.string.ad_ask_turn_off))
        AdminAsk.Kind.KEY_REMOVE -> Triple(stringResource(R.string.ad_ask_key_remove_t), stringResource(R.string.ad_ask_key_remove), stringResource(R.string.ad_geocode_key_remove))
        AdminAsk.Kind.DISCARD -> Triple(stringResource(R.string.ad_ask_discard_t), stringResource(R.string.ad_ask_discard), stringResource(R.string.ad_reload))
        AdminAsk.Kind.RELEASE -> {
            val impact = ask.impact
            val lines = buildList {
                add(stringResource(R.string.ad_ask_release, s))
                if (impact != null && impact.blocked > 0) add(stringResource(R.string.ad_ask_release_blocked, app.sabbaq.ui.ArabicCount.drivers(impact.blocked.toInt())))
                if (impact != null && impact.unknown > 0) add(stringResource(R.string.ad_ask_release_unknown, app.sabbaq.ui.ArabicCount.drivers(impact.unknown.toInt())))
                if (impact != null && impact.blocked == 0L && impact.unknown == 0L && (ask.minimum ?: 0L) > 0L) add(stringResource(R.string.ad_ask_release_none_blocked))
            }
            Triple(stringResource(R.string.ad_ask_release_t), lines.joinToString("\n\n"), stringResource(R.string.ad_ask_publish))
        }
    }
    // Every fleet-wide action is one the phone's owner confirms (§8.2).
    AdminConfirm(title, text, confirm, onConfirm = ask.run, onDismiss = onDone, destructive = true)
}

/** One choice among a few, as chips: easier on a phone than a drop-down. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> AdminChoice(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, enabled: Boolean = true) {
    androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, text) ->
                SabbaqChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(text) }, enabled = enabled)
            }
        }
    }
}

/** A field with its hint and its own error line. */
@Composable
internal fun AdminField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    error: String? = null,
    enabled: Boolean = true,
    maxLength: Int = 200,
    keyboard: KeyboardType = KeyboardType.Text,
    ltr: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    textStyle: TextStyle? = null,
    // The keyboard's key moves to the next field on a one-line field (Gemini 279 #184), and a one-line field has a clear
    // button while it holds text.
    imeAction: ImeAction = if (singleLine) ImeAction.Next else ImeAction.Default,
    clearable: Boolean = singleLine,
) {
    val support = error ?: hint
    val field: @Composable () -> Unit = {
        OutlinedTextField(
            value = value,
            onValueChange = { onValueChange(it.take(maxLength)) },
            label = { Text(label) },
            supportingText = if (support == null) null else {
                { Text(support, color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
            },
            isError = error != null,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            textStyle = textStyle ?: MaterialTheme.typography.bodyLarge,
            trailingIcon = if (clearable && enabled && value.isNotEmpty()) {
                { IconButton(onClick = { onValueChange("") }) { Icon(Icons.Filled.Clear, stringResource(R.string.ad_clear_field)) } }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = imeAction),
            modifier = modifier.fillMaxWidth(),
        )
    }
    if (ltr) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { field() } else field()
}

/** Previous / page n / next, disabled while a page loads. */
@Composable
internal fun AdminPager(offset: Int, pageSize: Int, hasMore: Boolean, loading: Boolean, onMove: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onMove(-1) }, enabled = !loading && offset > 0) { Text(stringResource(R.string.adm_prev)) }
        Text(stringResource(R.string.adm_page, offset / pageSize + 1), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { onMove(1) }, enabled = !loading && hasMore) { Text(stringResource(R.string.adm_next)) }
    }
}

/**
 * A label and its value: on one line when both fit, else the value moves under the label at full width. A Row
 * squeezed a short value beside a long label into a one-letter column (2026-11-14: «النسخة … (أوقفها التحديث
 * الإجباري)» beside its numbers, read letter by letter down the card).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminFact(label: String, value: String, ltr: Boolean = false) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$label:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (ltr) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(value, style = MaterialTheme.typography.bodySmall)
        } else Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
