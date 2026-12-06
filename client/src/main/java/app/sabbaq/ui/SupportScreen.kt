package app.sabbaq.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.support.SupportAttachment
import app.sabbaq.support.SupportConversation
import app.sabbaq.support.SupportDelivery
import app.sabbaq.support.SupportMessage
import app.sabbaq.support.SupportRepository
import app.sabbaq.support.SupportSender
import app.sabbaq.support.SupportThread
import app.sabbaq.ui.theme.LocalSabbaqBrand
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SUPPORT_POLL_MILLIS = 15_000L

private fun supportTopics(ar: Boolean) = if (ar) listOf(
    "سبّاق لا يقبل الطلبات" to "سبّاق لا يقبل الطلبات رغم أن المتابعة تعمل. ",
    "الاشتراك والدفع" to "لدي سؤال عن الاشتراك أو الدفع: ",
    "نقل الحساب لجوال آخر" to "أريد نقل حسابي إلى جوال جديد. ",
    "اقتراح أو ملاحظة" to "لدي اقتراح: ",
) else listOf(
    "Sabbaq is not accepting orders" to "Sabbaq is not accepting orders even though monitoring is running. ",
    "Subscription and payment" to "I have a question about the subscription or payment: ",
    "Move the account to another phone" to "I want to move my account to a new phone. ",
    "Suggestion or feedback" to "I have a suggestion: ",
)

/** One row of the conversation list: the greeting, a day separator or a message. */
/** Whether the conversation follows a new message to the bottom. */
object SupportScroll {
    /**
     * [lastVisible] the last row on screen, [rowsBefore] how many rows there were before the new ones; the driver's
     * own message is always followed.
     */
    fun follow(lastVisible: Int, rowsBefore: Int, newestIsMine: Boolean): Boolean =
        newestIsMine || rowsBefore <= 0 || lastVisible >= rowsBefore - 2
}

private sealed class SupportRow(val key: String) {
    object Welcome : SupportRow("welcome")
    class Day(val label: String, day: LocalDate) : SupportRow("d:$day")
    class Message(val message: SupportMessage) : SupportRow(message.clientId)
}

/**
 * «مراسلة الدعم»: one conversation with the administration, as the reference app has it: words,
 * a photo or a voice note, a reaction on any message, «read» once the administration opened the
 * conversation, tappable links, and the conversation opening at the first unread reply. The thread
 * refreshes every few seconds while the page is visible (not in the background); messages typed
 * offline wait in the outbox and go out by themselves, with a visible state and retry on each.
 */
/**
 * The photo or voice note staged for the next send. It lives with the process, not with the page: leaving the page
 * stops a recording and stages it from onDispose, and a rotation or language switch recreates the page; in a plain
 * remember both lost it (handbook §4 support item 1: the recording stops and is kept). After a process death the
 * file is an orphan the next start deletes (SupportFiles), as before.
 */
internal object StagedSupportAttachment {
    val value = kotlinx.coroutines.flow.MutableStateFlow<SupportAttachment?>(null)

    /** The account signed out: its staged file goes with it. */
    fun clear() {
        value.value?.file?.let { runCatching { it.delete() } }
        value.value = null
    }

    /** Read in composition, written straight to the holder (so a write from onDispose is kept). */
    class Var(private val state: androidx.compose.runtime.State<SupportAttachment?>) {
        operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): SupportAttachment? = state.value
        operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, next: SupportAttachment?) { value.value = next }
    }

    @Composable
    fun remember(): Var = Var(value.collectAsState())
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SupportPage() {
    val ui by SupportRepository.state.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var draft by rememberSaveable { mutableStateOf("") }
    var staged by StagedSupportAttachment.remember()
    var sendRefused by rememberSaveable { mutableStateOf(false) }
    var whatsapp by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    // The badge count before this visit marks where the unread replies start.
    val unreadAtOpen = remember { SupportRepository.state.value.unread }
    var openedAtUnread by remember { mutableStateOf(false) }
    // The first sync of this visit brings the unread replies; placing the list before it would count stale messages.
    var synced by remember { mutableStateOf(false) }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                SupportRepository.refresh()
                synced = true
                delay(SUPPORT_POLL_MILLIS)
            }
        }
    }
    LaunchedEffect(Unit) {
        whatsapp = SupportContact.whatsapp()
    }
    DisposableEffect(Unit) { onDispose { SupportVoicePlayback.stop() } }

    // «Today» and «Yesterday» move at midnight: the labels are made again when the date changes, not only the messages.
    val today = LocalDate.now()
    var rowsBefore by remember { mutableStateOf(0) }
    val rows = remember(ui.messages, today) {
        buildList {
            add(SupportRow.Welcome)
            var previousDay: LocalDate? = null
            ui.messages.forEach { message ->
                val day = Instant.ofEpochMilli(message.createdAtEpochMs).atZone(ZoneId.systemDefault()).toLocalDate()
                if (day != previousDay) { add(SupportRow.Day(supportDayLabel(day), day)); previousDay = day }
                add(SupportRow.Message(message))
            }
        }
    }
    LaunchedEffect(rows.size, synced) {
        if (ui.messages.isEmpty() || !synced) return@LaunchedEffect
        val first = if (openedAtUnread) null else SupportConversation.firstUnreadIndex(ui.messages, unreadAtOpen)
            ?.let { index -> rows.indexOfFirst { it is SupportRow.Message && it.message.clientId == ui.messages[index].clientId } }
            ?.takeIf { it >= 0 }
        val opening = !openedAtUnread
        openedAtUnread = true
        val before = rowsBefore
        rowsBefore = rows.size
        when {
            first != null -> listState.scrollToItem(first)
            opening -> listState.scrollToItem(rows.size - 1)
            // A new reply moves the list only for a driver already at the bottom; one reading older messages stays there.
            SupportScroll.follow(listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1, before,
                ui.messages.lastOrNull()?.sender == app.sabbaq.support.SupportSender.DRIVER) -> listState.animateScrollToItem(rows.size - 1)
        }
    }

    // While typing only the conversation and the message box stay (owner, 2026-12-05: the box went under the keyboard on
    // an ordinary phone); the list follows to the last message, as the administration's conversation does.
    val typing = androidx.compose.foundation.layout.WindowInsets.isImeVisible
    LaunchedEffect(typing) { if (typing && rows.isNotEmpty()) listState.scrollToItem(rows.size - 1 + if (ui.olderAvailable) 1 else 0) }
    Column(Modifier.fillMaxSize().imePadding()) {
        if (!typing) {
            SupportHeader(closed = ui.closed)
            SupportGroupShortcut(Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            whatsapp?.let { number -> SupportWhatsappShortcut(number, Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) }
        }
        if (ui.loadFailed) {
            SabbaqMessage(featureFailureText(ui.failure, stringResource(R.string.sup_conversation_noun)), isError = true,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (ui.messages.isEmpty()) {
                SupportEmptyState(loading = ui.loading && !ui.loaded, onTopic = { draft = it })
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("support-messages"),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (ui.olderAvailable) item(key = "older") {
                        val olderScope = androidx.compose.runtime.rememberCoroutineScope()
                        var loadingOlder by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                        SabbaqButton(stringResource(R.string.sup_older), busy = loadingOlder, style = SabbaqButtonStyle.Secondary,
                            modifier = Modifier.testTag("support-older"), onClick = {
                                olderScope.launch { loadingOlder = true; SupportRepository.loadOlder(); loadingOlder = false }
                            })
                    }
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            SupportRow.Welcome -> SupportWelcomeBubble()
                            is SupportRow.Day -> DaySeparator(row.label)
                            is SupportRow.Message -> SupportBubble(
                                message = row.message,
                                thread = ui.thread,
                                onRetry = { scope.launch { SupportRepository.retry(row.message.clientId) } },
                                onDiscard = { scope.launch { SupportRepository.discard(row.message.clientId) } },
                                onReact = { emoji -> scope.launch { SupportRepository.react(row.message, emoji) } },
                            )
                        }
                    }
                }
            }
        }
        if (ui.closed) {
            Text(
                stringResource(R.string.sup_closed_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val canSend = SupportConversation.bodyFor(draft, staged != null) != null
        // «أرفق تشخيص جهازي» (audit 31-14): the ID, the diagnosis code, the build and the phone, added to the message for
        // the driver to see before sending; nothing the driver would not show (no number, address or fare).
        val diagLine = stringResource(R.string.sup_diag_line, AccountId.of(app.sabbaq.network.SupabaseClient.accountId()) ?: "-",
            app.sabbaq.telemetry.TelemetryRepository.currentCorrelationId() ?: "-", app.sabbaq.BuildConfig.VERSION_NAME,
            android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT)
        if (!typing && !draft.contains(diagLine)) androidx.compose.material3.AssistChip(
            onClick = { draft = (if (draft.isBlank()) diagLine else draft.trimEnd() + "\n" + diagLine).take(SupportConversation.MAX_LENGTH) },
            label = { Text(stringResource(R.string.sup_attach_diag)) },
            modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp).testTag("support-attach-diag"),
        )
        SupportMediaComposer(
            value = draft,
            onValueChange = { draft = it.take(SupportConversation.MAX_LENGTH); sendRefused = false },
            placeholder = stringResource(R.string.sup_placeholder),
            staged = staged,
            onStage = { staged = it; sendRefused = false },
            sendEnabled = canSend,
            onSend = {
                val text = draft
                val attachment = staged
                // The attachment leaves the composer at once; the outbox owns its file from here.
                staged = null
                draft = ""
                // Run at once up to the outbox (audit 04 3.11): a dispatched start was cancelled with the page left right
                // after «send», and the message was gone. Refused, it comes back only into an empty composer, never over
                // what the driver typed meanwhile.
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    if (!SupportRepository.send(text, attachment)) {
                        if (draft.isEmpty()) draft = text
                        if (staged == null) staged = attachment
                        sendRefused = true
                    }
                }
            },
            footer = {
                val remaining = SupportConversation.MAX_LENGTH - draft.length
                Text(
                    when {
                        sendRefused -> stringResource(R.string.sup_refused)
                        remaining < 200 -> stringResource(R.string.sup_remaining, remaining)
                        else -> stringResource(R.string.sup_attach_note)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sendRefused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                )
            },
        )
    }
}

@Composable
private fun SupportHeader(closed: Boolean) {
    val brand = LocalSabbaqBrand.current
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(brand.signature), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.SupportAgent, contentDescription = null, tint = brand.onSignature)
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.sup_header_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    if (closed) stringResource(R.string.sup_header_closed) else stringResource(R.string.sup_header_hours),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A direct WhatsApp chat with the administration, from the number set in the admin panel. */
@Composable
private fun SupportWhatsappShortcut(number: String, modifier: Modifier = Modifier) {
    val url = PurchaseLink.supportQuestionUrl(number) ?: return
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button) {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }.testTag("support-whatsapp-admin"),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null)
            Text(stringResource(R.string.sup_whatsapp_admin), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SupportEmptyState(loading: Boolean, onTopic: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        if (loading) {
            Text(stringResource(R.string.sup_loading), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        Text(stringResource(R.string.sup_empty_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.sup_empty_body), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SupportWelcomeBubble()
        Text(stringResource(R.string.sup_choose_topic), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            supportTopics(LocaleManager.isArabic()).forEach { (label, starter) ->
                AssistChip(onClick = { onTopic(starter) }, label = { Text(label) })
            }
        }
    }
}

/** The greeting every conversation opens with; local, so it shows even before the first sync. */
@Composable
private fun SupportWelcomeBubble() {
    val welcomeBody = stringResource(R.string.sup_welcome)
    SupportBubble(
        message = SupportMessage(
            clientId = "welcome",
            sender = SupportSender.ADMIN,
            body = welcomeBody,
            createdAtEpochMs = 0,
        ),
        thread = SupportThread(),
        onRetry = {},
        onDiscard = {},
        onReact = null,
        showTime = false,
    )
}

@Composable
private fun DaySeparator(label: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp))
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SupportBubble(
    message: SupportMessage,
    thread: SupportThread,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    onReact: ((String) -> Unit)?,
    showTime: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val mine = message.sender == SupportSender.DRIVER
    val what = listOfNotNull(
        message.body.takeIf { it.isNotBlank() },
        if (message.hasImage) stringResource(R.string.sup_photo_cd) else null,
        if (message.hasAudio) stringResource(R.string.sup_voice_cd) else null,
    ).joinToString(" · ")
    val bubbleCd = (if (mine) stringResource(R.string.sup_cd_you) else stringResource(R.string.sup_cd_admin)) + what
    val time = Instant.ofEpochMilli(message.createdAtEpochMs).atZone(ZoneId.systemDefault()).format(supportTimeFormat)
    val canReact = onReact != null && message.id != null
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        if (!mine) {
            Text(stringResource(R.string.sup_admin), style = MaterialTheme.typography.labelSmall, color = colors.primary, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Box {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp, topEnd = 18.dp,
                    bottomStart = if (mine) 18.dp else 4.dp,
                    bottomEnd = if (mine) 4.dp else 18.dp,
                ),
                color = if (mine) colors.primary else colors.surfaceVariant,
                contentColor = if (mine) colors.onPrimary else colors.onSurface,
                modifier = Modifier.widthIn(max = 300.dp)
                    .semantics { contentDescription = bubbleCd }
                    .let { if (canReact) it.combinedClickable(onClick = {}, onLongClick = { menu = true }, onLongClickLabel = null) else it },
            ) {
                SupportMessageContent(message.body, message.imagePath, message.localImage, message.audioPath, message.localAudio, message.audioMs,
                    fromSupport = !mine)
            }
            if (onReact != null) ReactionMenu(expanded = menu, current = message.driverReaction, onDismiss = { menu = false }, onPick = onReact)
        }
        ReactionPills(message.driverReaction, message.adminReaction, onClick = if (canReact) ({ menu = true }) else null,
            modifier = Modifier.offset(y = (-4).dp).padding(horizontal = 10.dp))
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (message.delivery) {
                SupportDelivery.SENT -> if (showTime) {
                    Text(time, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    if (mine) {
                        val read = SupportConversation.readByAdmin(message, thread)
                        val readCd = stringResource(if (read) R.string.sup_read else R.string.sup_delivered)
                        Text(if (read) "✓✓" else "✓", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                            color = if (read) colors.primary else colors.onSurfaceVariant,
                            modifier = Modifier.semantics { contentDescription = readCd })
                    }
                }
                SupportDelivery.SENDING -> {
                    Icon(Icons.Outlined.Schedule, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(14.dp))
                    Text(stringResource(R.string.sup_sending), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                SupportDelivery.FAILED, SupportDelivery.RATE_LIMITED -> {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = colors.error, modifier = Modifier.size(14.dp))
                    Text(
                        if (message.delivery == SupportDelivery.RATE_LIMITED) stringResource(R.string.sup_rate_limited) else stringResource(R.string.sup_not_sent),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                    )
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.ss_retry)) }
                    TextButton(onClick = onDiscard) { Text(stringResource(R.string.sup_discard)) }
                }
            }
        }
    }
}

private val supportTimeFormat = DateTimeFormatter.ofPattern("HH:mm", SabbaqLocale)
private fun supportDayFormat() = DateTimeFormatter.ofPattern("d MMMM", sabbaqDateLocale())

private fun supportDayLabel(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> if (LocaleManager.isArabic()) "اليوم" else "Today"
        today.minusDays(1) -> if (LocaleManager.isArabic()) "أمس" else "Yesterday"
        else -> day.format(supportDayFormat())
    }
}
