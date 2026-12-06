package app.sabbaq.ui.admin

import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.R
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminConversation
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AdminThread
import app.sabbaq.support.SupportAttachment
import app.sabbaq.support.SupportConversation
import app.sabbaq.support.SupportFiles
import app.sabbaq.support.SupportMessage
import app.sabbaq.ui.ReactionMenu
import app.sabbaq.ui.ReactionPills
import app.sabbaq.ui.SupportMediaComposer
import app.sabbaq.ui.SupportMessageContent
import app.sabbaq.ui.SupportVoicePlayback
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_MILLIS = 20_000L

/**
 * «الدعم»: the drivers' in-app conversations. The list and the open conversation refresh every
 * 20 seconds while visible. A reply keeps one client id until the server confirms it, so a retry
 * after a lost response never sends it twice.
 */
@Composable
internal fun AdminSupportSection(session: AdminSession, consume: () -> AdminRequest?, open: (AdminRequest) -> Unit, onUnread: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf("open") }
    var threads by remember { mutableStateOf<List<AdminThread>?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var conversation by remember { mutableStateOf<AdminConversation?>(null) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var reply by rememberSaveable { mutableStateOf("") }
    var pendingClientId by rememberSaveable { mutableStateOf<String?>(null) }
    // Replies on their way, per conversation (audit 19 §7.3أ), on the activity's model so a send survives the screen (§7.1).
    val model = adminModel<AdminSupportModel>()
    val outbox = model.outbox
    // The staged file and its bucket path once uploaded (a retry does not upload it again), kept on the model (§7.1).
    var staged by model::staged
    var uploadedPath by model::uploadedPath
    var toggling by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var loadingList by remember { mutableStateOf(false) }

    var search by rememberSaveable { mutableStateOf("") }
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    // The driver's unread messages when the conversation was opened: it opens at the first of them (audit 19 H-05).
    var openedUnread by rememberSaveable { mutableIntStateOf(0) }
    // The server's unread count over every page (audit 19 M-02: the chip counted the open page only); null before 0115.
    var unreadAll by remember { mutableStateOf<Int?>(null) }
    // «Waiting for our reply» (audit 19 §7.3): the conversations whose last word is the driver's, the oldest first.
    var waitingOnly by rememberSaveable { mutableStateOf(false) }
    var waitingCount by remember { mutableStateOf<Int?>(null) }
    // The inbox is searched, filtered and paged on the server (review admin #39); a server before 0115 keeps the old
    // 200-row list filtered here.
    var page by rememberSaveable { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(search) { delay(400); if (query != search.trim()) { query = search.trim(); page = 0 } }
    // Older messages of the open conversation, fetched on «older messages» and kept across the 20-second refresh.
    var older by remember { mutableStateOf<List<SupportMessage>>(emptyList()) }
    var olderMore by remember { mutableStateOf(true) }
    var loadingOlder by remember { mutableStateOf(false) }
    var focusReply by remember { mutableStateOf(false) }
    // A photo (false) or voice note (true) the administration asked to delete, awaiting confirmation.
    var deletingFile by remember { mutableStateOf<Pair<SupportMessage, Boolean>?>(null) }
    // The file being deleted: its button waits, so a second tap sends nothing (audit 19 M-04).
    var deletingPath by remember { mutableStateOf<String?>(null) }
    // The administration's saved quick replies (0141, audit 19 §8.5), beside the built-in ones.
    var canned by remember { mutableStateOf<List<AdminRepository.CannedReply>>(emptyList()) }
    LaunchedEffect(Unit) { AdminRepository.cannedReplies().onSuccess { canned = it } }
    LaunchedEffect(AdminRequestTick.n) {
        (consume() as? AdminRequest.MessageDriver)?.let { selected = it.driverId; reply = ""; pendingClientId = null; focusReply = true }
    }

    suspend fun loadList(quiet: Boolean) {
        loadingList = !quiet
        // The server's inbox only (Gemini 279 #160): the old whole-list fallback served servers before 0115, applied in
        // production since 2026-11-22.
        val inbox = AdminRepository.inbox(filter.takeIf { it != "all" }, query, unreadOnly, page * AdminRepository.INBOX_PAGE, waitingOnly)
        inbox.onSuccess { threads = it.threads; total = it.total; unreadAll = it.unreadThreads ?: it.unreadTotal; waitingCount = it.waiting; onUnread(it.unreadTotal) }
            .onFailure { val text = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_1)); if (!quiet) notice = text }
        loadingList = false
    }

    suspend fun loadConversation(driverId: String, quiet: Boolean) {
        AdminRepository.conversation(driverId).fold(
            onSuccess = { if (selected == driverId) conversation = it },
            onFailure = { val text = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_3)); if (!quiet) notice = text },
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, filter, selected, refreshTick, query, unreadOnly, waitingOnly, page, session.locked) {
        // No conversation is fetched under the idle lock (audit A6-03).
        if (session.locked != null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var quiet = false
            while (true) {
                // Back after the idle limit: locked before anything is read (audit 05 M-04).
                if (session.lockIfIdle()) break
                // The list only while it is shown: an open conversation asks for itself (audit 19 M-02), and the list is read
                // again when the conversation is left.
                if (selected == null) loadList(quiet)
                selected?.let { loadConversation(it, quiet) }
                quiet = true
                delay(POLL_MILLIS)
            }
        }
    }

    val current = selected
    if (current != null) {
        fun leave() {
            selected = null; conversation = null; pendingClientId = null; older = emptyList(); olderMore = true
            staged?.file?.delete(); staged = null; uploadedPath = null
            SupportVoicePlayback.stop()
        }
        BackHandler { leave() }
        // Every result that arrives after a suspension lands only while this driver's conversation is still the open one
        // (audit 19 C-03: a reply, an upload or a reaction finished after switching wrote into the other driver's screen).
        fun stillOpen() = selected == current
        // A reply the server took reloads its conversation if it is the open one; a failure is said in the open one only.
        LaunchedEffect(model.sentTick) {
            if (model.sentTick == 0) return@LaunchedEffect
            if (model.sentThread == current) loadConversation(current, quiet = true)
            loadList(quiet = true)
        }
        LaunchedEffect(model.lastFailure) {
            model.lastFailure?.let { (thread, said) -> if (thread == current) { notice = said; model.failureShown() } }
        }
        deletingFile?.let { (message, audio) ->
            val ar = LocaleManager.isArabic()
            androidx.compose.material3.AlertDialog(onDismissRequest = { deletingFile = null },
                title = { Text(if (audio) (stringResource(R.string.ad_delete_the_voice_message)) else (stringResource(R.string.ad_delete_the_photo))) },
                text = { Text(stringResource(R.string.ad_the_file_is_deleted_from)) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        deletingFile = null
                        val id = message.id
                        val path = if (audio) message.audioPath else message.imagePath
                        if (id != null && path != null && deletingPath != path) scope.launch {
                            deletingPath = path
                            // A voice note playing stops before its file goes (audit 19 M-04).
                            if (audio) SupportVoicePlayback.stop()
                            app.sabbaq.admin.AdminFiles.deleteFile(if (audio) "support_audio" else "support_image", id, path).fold(
                                onSuccess = {
                                    SupportFiles.evict(path)
                                    notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_4))
                                    loadConversation(current, quiet = true)
                                },
                                onFailure = { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_5)) },
                            )
                            deletingPath = null
                        }
                    }) { Text(stringResource(app.sabbaq.R.string.sup_discard), color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { deletingFile = null }) { Text(stringResource(app.sabbaq.R.string.ss_cancel)) } })
        }
        val shown = conversation?.takeIf { selected == current }?.let { c ->
            if (older.isEmpty()) c else c.copy(thread = c.thread.copy(messages = (older + c.messages).distinctBy { it.id ?: it.clientId }))
        }
        ConversationView(
            conversation = shown,
            assist = { ConversationAssist(session, current, onSuggest = { text -> reply = (if (reply.isBlank()) text else reply.trimEnd() + "\n" + text).take(1000); pendingClientId = null }) },
            savedReplies = canned.map { it.title to it.body },
            onSaveReply = if (reply.isNotBlank() && AdminRoles.FULL == session.role) ({
                scope.launch {
                    AdminRepository.saveCannedReply(reply.trim().lineSequence().first().take(40), reply).fold(
                        { canned = it; notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_6)) },
                        { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_7)) })
                }
                Unit
            }) else null,
            openedUnread = openedUnread,
            onOpenedAtUnread = { openedUnread = 0 },
            // The newest 200 come with the conversation; anything before them on request.
            // Offered while the server sent a full page (its row count, not the parsed one) or said there are more.
            onOlder = if (olderMore && (conversation?.rowsSent ?: 0) >= 200) ({
                val first = shown?.messages?.firstOrNull()?.createdAtEpochMs
                if (first != null && !loadingOlder) scope.launch {
                    loadingOlder = true
                    AdminRepository.olderMessages(current, first).fold({ (list, more) ->
                        // Another conversation opened meanwhile: these messages are not its own (Gemini 279 #190).
                        if (stillOpen()) { older = (list + older).distinctBy { it.id ?: it.clientId }; olderMore = more }
                    }, { if (stillOpen()) notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_8)) })
                    loadingOlder = false
                }
                Unit
            }) else null,
            notice = notice,
            reply = reply,
            sending = outbox.any { it.thread == current && !it.failed },
            toggling = toggling,
            staged = staged,
            // A recording stopped as the conversation closes (the composer leaving) is this driver's, never the next one's.
            onStage = { if (stillOpen()) { staged = it; uploadedPath = null; pendingClientId = null } else it?.file?.delete() },
            onReplyChange = { reply = it.take(1000); pendingClientId = null },
            onSend = {
                val body = reply.trim()
                val attachment = staged
                if (SupportConversation.bodyFor(body, attachment != null) == null) {
                    notice = failure(app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_9))
                } else {
                    // Shown at once and the field freed for the next reply (audit 19 §7.3أ); the server's copy replaces it.
                    val item = AdminOutgoing(current, pendingClientId ?: AdminRepository.newClientId(), body, attachment, uploadedPath)
                    model.add(item)
                    reply = ""; staged = null; uploadedPath = null; pendingClientId = null
                    model.deliver(item, session)
                }
            },
            outgoing = outbox.filter { o -> o.thread == current && shown?.messages?.none { it.clientId == o.clientId } != false },
            onRetry = { model.deliver(it, session) },
            onDiscard = { model.discard(it) },
            onDeleteFile = { message, audio -> if (deletingPath == null) deletingFile = message to audio },
            onReact = { message, emoji ->
                val id = message.id
                if (id != null && conversation != null) scope.launch {
                    val reaction = SupportConversation.toggled(message.adminReaction, emoji)
                    // Applied to the conversation as it is now, never to a copy taken before the call (audit 19 C-03: a
                    // failure restored an old snapshot over new messages or over another driver's conversation).
                    fun set(value: String?) {
                        val now = conversation ?: return
                        if (!stillOpen()) return
                        conversation = now.copy(thread = now.thread.copy(messages = now.messages.map { if (it.id == id) it.copy(adminReaction = value) else it }))
                    }
                    set(reaction)
                    // Through failureOf (audit 05 M-03): a lost session locks the panel and the server's reason is shown.
                    val result = AdminRepository.react(id, reaction)
                    if (result.getOrNull() != true && stillOpen()) {
                        set(message.adminReaction)
                        notice = session.failureOf(result.exceptionOrNull(),
                            app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_10))
                    }
                }
            },
            onToggle = {
                val closing = conversation?.closed != true
                scope.launch {
                    toggling = true
                    AdminRepository.setThreadClosed(current, closing).fold(
                        onSuccess = {
                            notice = success(if (closing) app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_11) else app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_12))
                            refreshTick++
                        },
                        onFailure = { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_13)); refreshTick++ },
                    )
                    toggling = false
                }
            },
            onDiagnose = { conversation?.correlationId?.let { open(AdminRequest.DiagnoseSupportId(it)) } },
            onOpenDriver = { open(AdminRequest.OpenDriver(current)) },
            onQuickReply = { text -> reply = (if (reply.isBlank()) text else reply.trimEnd() + "\n" + text).take(1000); pendingClientId = null },
            focusReply = focusReply,
            onReplyFocused = { focusReply = false },
        )
        return
    }

    LazyColumn(Modifier.fillMaxSize().testTag("admin-support"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // One card for finding a conversation (owner, 2026-12-05: the head was loose lines, a squeezed search and cut chips):
        // the search with its refresh, then every filter as chips that wrap on a phone.
        item(key = "head") {
            app.sabbaq.ui.SabbaqCard(title = stringResource(R.string.ad_support_inbox_title), subtitle = stringResource(R.string.adm_g_sup_1)) {
                OutlinedTextField(value = search, onValueChange = { search = it.take(40) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("admin-support-search"),
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = {
                        androidx.compose.material3.IconButton(onClick = { refreshTick++ }, enabled = !loadingList,
                            modifier = Modifier.testTag("admin-support-refresh")) {
                            if (loadingList) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Outlined.Refresh,
                                contentDescription = app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_21))
                        }
                    },
                    placeholder = { Text(app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_17)) })
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("open" to R.string.adm_t_sup_14, "closed" to R.string.adm_t_sup_15, "all" to R.string.adm_t_sup_16).forEach { (key, label) ->
                        SabbaqChip(selected = filter == key, onClick = { filter = key; page = 0 }, label = { Text(app.sabbaq.admin.AdminText.get(label)) },
                            modifier = Modifier.testTag("admin-support-filter-$key"))
                    }
                    SabbaqChip(selected = waitingOnly, onClick = { waitingOnly = !waitingOnly; page = 0 },
                        label = { Text(app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_18) + (waitingCount?.let { " · $it" } ?: "")) })
                    SabbaqChip(selected = unreadOnly, onClick = { unreadOnly = !unreadOnly; page = 0 },
                        label = { Text(app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_19) + " · ${unreadAll ?: threads.orEmpty().sumOf { it.unread }}") })
                }
                AdminNoticeLine(notice)
            }
        }
        val list = threads
        when {
            // The refresh button above retries; after a failure the line says so, not «loading» (audit 05 M-03).
            list == null -> item(key = "loading") { Text(if (!loadingList && notice != null) stringResource(R.string.ad_load_failed_retry)
                else app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_22), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            list.isEmpty() -> item(key = "empty") { Text(stringResource(R.string.adm_g_sup_3), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else -> items(list, key = { it.driverId }) { thread ->
                ThreadRow(thread, onClick = { notice = null; reply = ""; pendingClientId = null; conversation = null; older = emptyList(); olderMore = true
                    openedUnread = thread.unread; selected = thread.driverId })
            }
        }
        if (total > AdminRepository.INBOX_PAGE) item(key = "pager") {
            AdminPager(page * AdminRepository.INBOX_PAGE, AdminRepository.INBOX_PAGE, (page + 1) * AdminRepository.INBOX_PAGE < total, loadingList) { page = (page + it).coerceAtLeast(0) }
        }
    }
}

/**
 * One conversation per card, like a phone's inbox: the driver's initial, name (bold while unread), how long they have
 * waited for us (calm, then a warning, then red), the last message, when, and the unread count.
 */
@Composable
private fun ThreadRow(thread: AdminThread, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val unread = thread.unread > 0
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = if (unread) colors.primaryContainer.copy(alpha = 0.35f) else colors.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (unread) colors.primary.copy(alpha = 0.35f) else colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("admin-support-thread")) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            androidx.compose.foundation.layout.Box(Modifier.size(42.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(if (thread.closed) colors.surfaceVariant else colors.primary),
                contentAlignment = Alignment.Center) {
                Text(thread.name.trim().take(1).ifEmpty { "؟" }, style = MaterialTheme.typography.titleMedium,
                    color = if (thread.closed) colors.onSurfaceVariant else colors.onPrimary, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(thread.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f, fill = false))
                    if (thread.closed) Text(stringResource(R.string.adm_g_sup_4), style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                }
                Text(thread.preview?.let { (if (thread.previewFromAdmin) app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_23) else "") + it } ?: app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_24),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (unread) colors.onSurface else colors.onSurfaceVariant)
                // Waiting for a reply: under 15 minutes calm, up to an hour a warning, beyond in red.
                val waited = thread.lastAt?.takeIf { !thread.closed && thread.preview != null && !thread.previewFromAdmin }
                    ?.let { java.time.Duration.between(it, java.time.Instant.now()).toMinutes().coerceAtLeast(0) }
                if (waited != null) {
                    val tone = when { waited < 15 -> colors.primary; waited < 60 -> colors.tertiary; else -> colors.error }
                    Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(50), color = tone.copy(alpha = 0.12f)) {
                        Text(if (LocaleManager.isArabic()) "ينتظر منذ " + (if (waited < 60) "$waited د" else "${waited / 60} س") else "waiting " + (if (waited < 60) "${waited}m" else "${waited / 60}h"),
                            style = MaterialTheme.typography.labelSmall, color = tone, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(app.sabbaq.admin.AdminConsole.ago(thread.lastAt), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                if (unread) Badge { Text(thread.unread.toString()) }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ConversationView(
    conversation: AdminConversation?,
    assist: @Composable () -> Unit = {},
    savedReplies: List<Pair<String, String>> = emptyList(),
    onSaveReply: (() -> Unit)? = null,
    openedUnread: Int = 0,
    onOpenedAtUnread: () -> Unit = {},
    notice: AdminNotice?,
    reply: String,
    sending: Boolean,
    toggling: Boolean,
    staged: SupportAttachment?,
    onStage: (SupportAttachment?) -> Unit,
    onReplyChange: (String) -> Unit,
    onSend: () -> Unit,
    onReact: (SupportMessage, String) -> Unit,
    onDeleteFile: (SupportMessage, Boolean) -> Unit,
    onToggle: () -> Unit,
    onDiagnose: () -> Unit,
    onOpenDriver: () -> Unit,
    onQuickReply: (String) -> Unit,
    focusReply: Boolean,
    onReplyFocused: () -> Unit,
    onOlder: (() -> Unit)? = null,
    outgoing: List<AdminOutgoing> = emptyList(),
    onRetry: (AdminOutgoing) -> Unit = {},
    onDiscard: (AdminOutgoing) -> Unit = {},
) {
    val listState = rememberLazyListState()
    // «Older messages» is the list's first row when there are older ones; message rows come after it.
    val head = if (onOlder != null && conversation != null && conversation.messages.isNotEmpty()) 1 else 0
    val replyFocus = remember { FocusRequester() }
    LaunchedEffect(focusReply) { if (focusReply) { runCatching { replyFocus.requestFocus() }; onReplyFocused() } }
    val count = conversation?.messages?.size ?: 0
    // A new message moves the list only for an administrator already at the bottom, or for their own reply; one reading
    // older messages stays where they are (review admin #38; the driver's chat rule, SupportScroll).
    // Moved by the newest message only (audit 19 H-05: keyed by the count, loading older messages counted as new ones and
    // an administrator whose own reply was last was pulled to the bottom). Older messages come in above with their own
    // keys, so the list keeps the message being read in place.
    var countBefore by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val lastKey = conversation?.messages?.lastOrNull()?.clientId
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(lastKey) {
        val before = countBefore
        countBefore = count
        val messages = conversation?.messages.orEmpty()
        if (count == 0) return@LaunchedEffect
        if (!opened) {
            opened = true
            // First open: at the first message the administration has not read, else the newest.
            val at = app.sabbaq.support.SupportConversation.firstUnreadIndex(messages, openedUnread, app.sabbaq.support.SupportSender.ADMIN)
            listState.scrollToItem((at ?: (count - 1)) + head)
            onOpenedAtUnread()
            return@LaunchedEffect
        }
        if (app.sabbaq.ui.SupportScroll.follow((listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) - head, before,
                messages.lastOrNull()?.sender == app.sabbaq.support.SupportSender.ADMIN)) listState.animateScrollToItem(count - 1 + head)
    }
    // The keyboard opening keeps the newest message in sight, and the extra rows give way to the reply.
    val typing = WindowInsets.isImeVisible
    LaunchedEffect(typing) { if (typing && count > 0) listState.scrollToItem(count - 1 + head) }
    Column(Modifier.fillMaxSize().imePadding().testTag("admin-conversation")) {
        Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(conversation?.name ?: "…", style = MaterialTheme.typography.titleMedium)
                        val meta = listOfNotNull(conversation?.phone?.takeIf { it.isNotEmpty() }, conversation?.appVersion?.let { app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_25, (it).toString()) }).joinToString(" · ")
                        Text(meta.ifEmpty { app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_26) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!typing) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 8.dp).horizontalScroll(rememberScrollState())) {
                    OutlinedButton(onClick = onOpenDriver) { Text(stringResource(R.string.adm_g_sup_5)) }
                    OutlinedButton(onClick = onDiagnose, enabled = conversation?.correlationId != null) { Text(stringResource(R.string.adm_g_sup_6)) }
                    OutlinedButton(onClick = onToggle, enabled = conversation != null && !toggling) {
                        Text(if (conversation?.closed == true) app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_27) else app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_28))
                    }
                }
            }
        }
        AdminNoticeLine(notice)
        if (!typing) assist()
        // A driver on a build before the support layer sees no photo or voice note from here (audit 19 N-04): said where
        // the reply is written, so it is written in words.
        if (app.sabbaq.admin.AdminFleet.lacksSupportMedia(conversation?.appVersion)) app.sabbaq.ui.SabbaqMessage(
            stringResource(R.string.ad_support_old_build, conversation?.appVersion.orEmpty()), tone = app.sabbaq.ui.SabbaqTone.Error,
            modifier = Modifier.padding(horizontal = 8.dp))
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                conversation == null -> item { Text(if (notice != null) stringResource(R.string.ad_load_failed_retry)
                    else app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_29), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                conversation.messages.isEmpty() && outgoing.isEmpty() -> item { Text(stringResource(R.string.adm_g_sup_7), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                else -> {
                    if (onOlder != null) item(key = "older") {
                        androidx.compose.material3.TextButton(onClick = onOlder, modifier = Modifier.testTag("admin-support-older")) { Text(stringResource(R.string.ad_support_older)) }
                    }
                    items(conversation.messages, key = { it.clientId }) { message ->
                    AdminSupportBubble(message, conversation, onReact = { emoji -> onReact(message, emoji) },
                        onDeleteFile = { audio -> onDeleteFile(message, audio) })
                    }
                    // The replies on their way, after the conversation; one sent is the server's message above instead.
                    items(outgoing, key = { "out-" + it.clientId }) { o -> OutgoingBubble(o, onRetry = { onRetry(o) }, onDiscard = { onDiscard(o) }) }
                }
            }
        }
        HorizontalDivider()
        if (!typing) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (savedReplies + quickReplies()).forEach { (label, text) ->
                AssistChip(onClick = { onQuickReply(text) }, label = { Text(label, maxLines = 1) })
            }
            onSaveReply?.let { save -> AssistChip(onClick = save, label = { Text(stringResource(R.string.ad_support_save_reply), maxLines = 1) }) }
        }
        SupportMediaComposer(
            value = reply,
            onValueChange = onReplyChange,
            placeholder = stringResource(R.string.adm_g_sup_8),
            staged = staged,
            onStage = onStage,
            sendEnabled = conversation != null && SupportConversation.bodyFor(reply, staged != null) != null,
            onSend = onSend,
            inputTag = "admin-reply",
            sendTag = "admin-reply-send",
            inputModifier = Modifier.focusRequester(replyFocus),
            footer = {
                Text(if (sending) app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_30) else "${reply.length} / 1000",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
            },
        )
    }
}

/**
 * A reply the administration sent that the server has not taken yet (audit 19 §7.3أ). It says so in words, never
 * looking like a delivered message: «sending…», or «not sent» with retry (the same id and uploaded file) and remove.
 */
internal data class AdminOutgoing(
    val thread: String,
    val clientId: String,
    val body: String,
    val attachment: SupportAttachment?,
    val uploadedPath: String? = null,
    val failed: Boolean = false,
)

@Composable
private fun OutgoingBubble(item: AdminOutgoing, onRetry: () -> Unit, onDiscard: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.End) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.testTag(if (item.failed) "admin-outgoing-failed" else "admin-outgoing-sending")) {
            Column(Modifier.padding(10.dp)) {
                item.attachment?.let { Text(stringResource(if (it.audio) R.string.ad_outgoing_voice else R.string.ad_outgoing_photo), style = MaterialTheme.typography.bodySmall) }
                if (item.body.isNotBlank()) Text(item.body, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(if (item.failed) R.string.ad_outgoing_failed else R.string.ad_outgoing_sending), style = MaterialTheme.typography.labelSmall,
                    color = if (item.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (item.failed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.TextButton(onClick = onRetry, modifier = Modifier.testTag("admin-outgoing-retry")) { Text(stringResource(R.string.ad_outgoing_retry)) }
                    androidx.compose.material3.TextButton(onClick = onDiscard, modifier = Modifier.testTag("admin-outgoing-discard")) {
                        Text(stringResource(R.string.ad_outgoing_discard), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

/** One message as the administration sees it: files, reactions, and «read» once the driver opened the conversation. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AdminSupportBubble(message: SupportMessage, conversation: AdminConversation, onReact: (String) -> Unit, onDeleteFile: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ar = LocaleManager.isArabic()
    val fromAdmin = message.sender == app.sabbaq.support.SupportSender.ADMIN
    var menu by remember { mutableStateOf(false) }
    var fileActions by remember { mutableStateOf(false) }
    val what = listOfNotNull(message.body.takeIf { it.isNotBlank() }, if (message.hasImage) (stringResource(R.string.ad_photo)) else null,
        if (message.hasAudio) (stringResource(R.string.ad_voice_message)) else null).joinToString(" · ")
    // The administration's messages sit on the reading side's end, like the driver's own view.
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (fromAdmin) Alignment.End else Alignment.Start) {
        androidx.compose.foundation.layout.Box {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (fromAdmin) colors.primary else colors.surfaceVariant,
                contentColor = if (fromAdmin) colors.onPrimary else colors.onSurface,
                modifier = Modifier.widthIn(max = 320.dp)
                    .semantics { contentDescription = (if (fromAdmin) app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_31) else app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_32)) + what }
                    .let { if (message.id != null) it.combinedClickable(onClick = { fileActions = false }, onLongClick = { menu = true; fileActions = true }) else it },
            ) { SupportMessageContent(message.body, message.imagePath, null, message.audioPath, null, message.audioMs) }
            ReactionMenu(expanded = menu, current = message.adminReaction, onDismiss = { menu = false }, onPick = onReact)
        }
        ReactionPills(message.adminReaction, message.driverReaction, onClick = if (message.id != null) ({ menu = true }) else null,
            modifier = Modifier.padding(horizontal = 10.dp))
        // The administration removes an unsuitable photo or voice note (0035); the message stays. Offered after a long press
        // only (audit 19 M-04: red buttons under every file were read through and tapped while scrolling).
        if (message.id != null && fileActions) Row {
            if (message.imagePath != null) androidx.compose.material3.TextButton(onClick = { fileActions = false; onDeleteFile(false) }) {
                Text(stringResource(R.string.ad_delete_the_photo_2), style = MaterialTheme.typography.labelMedium, color = colors.error)
            }
            if (message.audioPath != null) androidx.compose.material3.TextButton(onClick = { fileActions = false; onDeleteFile(true) }) {
                Text(stringResource(R.string.ad_delete_the_voice_message_2), style = MaterialTheme.typography.labelMedium, color = colors.error)
            }
        }
        val who = when {
            message.auto -> stringResource(R.string.ad_automatic_reply)
            fromAdmin -> stringResource(R.string.ad_shell_section)
            else -> stringResource(R.string.ad_driver)
        }
        val read = fromAdmin && app.sabbaq.admin.AdminSupportRead.readByDriver(message, conversation.driverReadAtEpochMs)
        val tick = if (!fromAdmin) "" else if (read) (stringResource(R.string.ad_read_by_the_driver)) else " · ✓"
        Text("$who · ${formatDateTime(java.time.Instant.ofEpochMilli(message.createdAtEpochMs))}$tick",
            style = MaterialTheme.typography.labelSmall, color = if (read) colors.primary else colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp))
    }
}

/** Ready answers for the questions drivers ask most; the text is put in the field to edit before sending. */
private fun quickReplies(): List<Pair<String, String>> = if (LocaleManager.isArabic()) listOf(
    "ترحيب" to "مرحبًا بك، معك دعم سبّاق. كيف نقدر نساعدك؟",
    "إذن المتابعة" to "فعّل إذن متابعة الطلبات: الإعدادات ← إمكانية الوصول ← التطبيقات المثبتة ← سبّاق ← تفعيل، ثم ارجع إلى سبّاق واضغط «ابدأ».",
    "تحديث" to "صدرت نسخة جديدة من سبّاق. حدّث من الإشعار أو من الرابط: https://yahooyahoo99.github.io/download/",
    "البطارية" to "اجعل استهلاك البطارية لسبّاق «غير مقيد» من صفحة «حالة العمل» حتى لا يوقفه أندرويد عند قفل الشاشة.",
    "تم الحل" to "تم حل المشكلة، شكرًا لك. إن احتجت أي شيء آخر اكتب لنا هنا.",
) else listOf(
    "Welcome" to "Hello, this is Sabbaq support. How can we help?",
    "Permission" to "Turn on order monitoring: Settings → Accessibility → Installed apps → Sabbaq → On, then go back to Sabbaq and tap «Start».",
    "Update" to "A new Sabbaq version is out. Update from the notification or from https://yahooyahoo99.github.io/download/",
    "Battery" to "Set Sabbaq's battery use to «Unrestricted» from the work status page so Android does not stop it when the screen locks.",
    "Solved" to "The problem is solved, thank you. Write to us here if you need anything else.",
)

/**
 * Above the conversation (audit 19 §8.3–8.5): who holds it and who else reads it now, «take it» or «release it», and a
 * folded summary of the driver (plan, the app now, what the data shows) with a reply drafted from the diagnosis.
 */
@Composable
private fun ConversationAssist(session: AdminSession, driverId: String, onSuggest: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val ar = LocaleManager.isArabic()
    var presence by remember(driverId) { mutableStateOf<AdminRepository.SupportPresence?>(null) }
    var tick by remember(driverId) { mutableIntStateOf(0) }
    LaunchedEffect(driverId, tick, session.locked) {
        if (session.locked != null) return@LaunchedEffect
        while (true) {
            AdminRepository.supportPresence(driverId).onSuccess { presence = it }
            delay(30_000)
        }
    }
    var open by rememberSaveable(driverId) { mutableStateOf(false) }
    var detail by remember(driverId) { mutableStateOf<app.sabbaq.admin.AdminDriverDetail?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val p = presence
            Text(listOfNotNull(p?.assignedName?.let { stringResource(R.string.ad_support_taken_by, it) },
                    p?.viewingName?.let { stringResource(R.string.ad_support_viewing, it) }).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = if (p?.viewingName != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f))
            if (p != null) androidx.compose.material3.TextButton(onClick = {
                scope.launch {
                    AdminRepository.supportClaim(driverId, !p.mine).fold({ tick++ },
                        { AdminToast.show(session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_sup_33))) })
                }
            }) { Text(stringResource(if (p.mine) R.string.ad_support_release else R.string.ad_support_take), style = MaterialTheme.typography.labelMedium) }
            androidx.compose.material3.TextButton(onClick = {
                open = !open
                if (open && detail == null) scope.launch { AdminRepository.driverDetail(driverId).onSuccess { detail = it } }
            }) { Text(stringResource(R.string.ad_support_driver_summary), style = MaterialTheme.typography.labelMedium) }
        }
        val d = detail
        if (open && d != null) {
            val r = d.row
            Text(listOfNotNull(app.sabbaq.admin.AdminConsole.planLabel(r.plan), r.planUntil?.let(::formatDate), app.sabbaq.admin.AdminConsole.liveLabel(r.live)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            val top = remember(d) { app.sabbaq.admin.ComplaintAssistant.scan(d).firstOrNull() }
            top?.let { f ->
                Text("• " + f.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                f.tell?.let { tell ->
                    androidx.compose.material3.TextButton(onClick = {
                        onSuggest((if (ar) "مرحبًا ${r.name.ifBlank { "" }}، " else "Hello ${r.name}, ").replace("  ", " ") + tell)
                    }) { Text(stringResource(R.string.ad_support_suggest), style = MaterialTheme.typography.labelMedium) }
                }
            }
        } else if (open) Text(stringResource(app.sabbaq.R.string.ref_loading), style = MaterialTheme.typography.bodySmall)
    }
}
