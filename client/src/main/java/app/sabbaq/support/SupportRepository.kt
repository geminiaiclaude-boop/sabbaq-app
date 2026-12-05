package app.sabbaq.support

import android.content.Context
import android.content.SharedPreferences
import app.sabbaq.BuildConfig
import app.sabbaq.network.SupabaseClient
import app.sabbaq.telemetry.TelemetryRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class SupportUiState(
    val messages: List<SupportMessage> = emptyList(),
    val closed: Boolean = false,
    val unread: Int = 0,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    val failure: SupabaseClient.FeatureFailure? = null,
    /** The conversation as the server sent it, for the read times. */
    val thread: SupportThread = SupportThread(),
    /** More messages before the oldest shown, read on asking (support_my_older, 0138). */
    val olderAvailable: Boolean = false,
)

/** A photo or voice note staged in [SupportRepository.outbox] files, waiting to be sent. */
data class SupportAttachment(val file: File, val audio: Boolean, val audioMs: Int? = null)

/**
 * The driver's conversation with the administration. Outgoing messages go to a persisted outbox
 * first, so nothing typed is lost to a dead network or a killed process; each carries a client id
 * the server deduplicates on, so retries are always safe. A photo or voice note waits as a file in
 * the app's own storage and is uploaded once (its bucket path is kept for retries). Like the
 * notification inbox, the outbox belongs to one account and is dropped when another account signs in.
 */
object SupportRepository {
    private const val PREFS = "sabbaq_support"
    private const val KEY = "outbox_v1"
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val syncMutex = Mutex()
    private val retryScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    @Volatile private var retryJob: kotlinx.coroutines.Job? = null

    /** A rate-limited message is sent again by itself when its hour is over (while the app runs; else at the next flush). */
    private fun retryWhenDue(key: String, atMs: Long) {
        retryJob?.cancel()
        retryJob = retryScope.launch {
            kotlinx.coroutines.delay((atMs - System.currentTimeMillis()).coerceAtLeast(0L) + 1_000L)
            if (SupabaseClient.accountKey() == key) syncMutex.withLock { flushLocked(key) }
        }
    }
    private var prefs: SharedPreferences? = null
    private var outDir: File? = null
    private var outbox = SupportOutbox()
    private var thread = SupportThread()
    private val _state = MutableStateFlow(SupportUiState())
    val state: StateFlow<SupportUiState> = _state.asStateFlow()

    fun init(context: Context) = synchronized(lock) {
        if (prefs != null) return@synchronized
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        outDir = File(context.applicationContext.filesDir, "support_out")
        SupportFiles.init(context)
        outbox = prefs?.getString(KEY, null)?.let { runCatching { json.decodeFromString<SupportOutbox>(it) }.getOrNull() } ?: SupportOutbox()
        sweepOrphans()
    }

    /**
     * Deletes staged files no waiting message names: a photo or recording left in a composer that
     * was closed without sending. Runs once at start, before any composer exists.
     */
    private fun sweepOrphans() {
        val kept = outbox.pending.flatMap { listOfNotNull(it.imageFile, it.audioFile) }.toSet()
        runCatching { outDir?.listFiles()?.filter { it.isFile && it.absolutePath !in kept }?.forEach { it.delete() } }
    }

    /** A new file for a photo or a recording; inside the app's storage, so it survives until sent. */
    fun newOutboxFile(audio: Boolean): File? {
        val dir = outDir ?: return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return File(dir, "${UUID.randomUUID()}.${if (audio) "m4a" else "jpg"}")
    }

    /** Writes a compressed photo into the outbox folder. */
    suspend fun stageImage(jpeg: ByteArray): SupportAttachment? = withContext(Dispatchers.IO) {
        if (jpeg.isEmpty() || jpeg.size > SupabaseClient.MAX_SUPPORT_BYTES) return@withContext null
        val file = newOutboxFile(audio = false) ?: return@withContext null
        runCatching { file.writeBytes(jpeg) }.getOrNull() ?: return@withContext null
        SupportAttachment(file, audio = false)
    }

    /** Loads the conversation (which marks replies read) and sends anything still waiting. */
    suspend fun refresh(): Boolean = syncMutex.withLock {
        val key = SupabaseClient.accountKey() ?: return@withLock false
        synchronized(lock) {
            bindOwner(key)
            _state.value = _state.value.copy(loading = true, loadFailed = false)
        }
        val response = SupabaseClient.fetchSupportThread()
        val parsed = response.getOrNull()?.let { SupportConversation.parseThread(json, it) }
        val failure = if (parsed != null) null
            else if (response.isFailure) SupabaseClient.featureFailureOf(response.exceptionOrNull())
            else SupabaseClient.FeatureFailure.UNAVAILABLE
        synchronized(lock) {
            if (parsed != null && SupabaseClient.accountKey() == key) {
                // The older pages read on asking stay above the newest 100 the refresh brings.
                thread = if (older.isEmpty()) parsed
                    else parsed.copy(messages = (older + parsed.messages).distinctBy { it.id ?: it.clientId })
                if (older.isEmpty()) olderMore = parsed.messages.size >= SupportConversation.PAGE
                val before = outbox.pending
                outbox = SupportConversation.reconcile(outbox, parsed)
                before.filter { it !in outbox.pending }.forEach(::deleteLocalFiles)
                persist()
            }
            publish(loading = false, loadFailed = parsed == null, unread = if (parsed != null) 0 else _state.value.unread, failure = failure)
        }
        flushLocked(key)
        parsed != null
    }

    /** The messages before the oldest shown (0138, audit 15 §8.8: a driver saw only the newest 100). */
    suspend fun loadOlder(): Boolean {
        val key = SupabaseClient.accountKey() ?: return false
        val oldest = synchronized(lock) { thread.messages.firstOrNull { it.id != null } } ?: return false
        val body = SupabaseClient.fetchSupportOlder(java.time.Instant.ofEpochMilli(oldest.createdAtEpochMs).toString(), oldest.id!!).getOrNull() ?: return false
        val page = SupportConversation.parseThread(json, body) ?: return false
        val more = runCatching { (json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject)["more"]
            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" } }.getOrNull() == true
        synchronized(lock) {
            if (SupabaseClient.accountKey() != key) return false
            older = (page.messages + older).distinctBy { it.id ?: it.clientId }
            olderMore = more
            thread = thread.copy(messages = (page.messages + thread.messages).distinctBy { it.id ?: it.clientId })
            publish()
        }
        return true
    }

    /** Badge count only; leaves the replies unread until the conversation is opened. */
    suspend fun refreshUnread() {
        val key = SupabaseClient.accountKey() ?: return
        val unread = SupabaseClient.fetchSupportUnread().getOrNull() ?: return
        synchronized(lock) {
            // Another account signed in while the count was asked: it is not this one's, and its outbox stays (A4-07).
            if (SupabaseClient.accountKey() != key) return
            if (outbox.owner != key) bindOwner(key)
            _state.value = _state.value.copy(unread = unread)
        }
    }

    /**
     * Queues [raw] with an optional [attachment] and tries to send it now; false when there is
     * nothing to send, the text is too long, the voice note's length is out of bounds or the queue
     * is full; a refused attachment stays with the caller.
     */
    suspend fun send(raw: String, attachment: SupportAttachment? = null): Boolean {
        val text = SupportConversation.bodyFor(raw, attachment != null)
        val key = SupabaseClient.accountKey()
        val voiceOk = attachment?.audio != true || SupportConversation.audioLengthOk(attachment.audioMs)
        if (text == null || key == null || !voiceOk) return false
        synchronized(lock) {
            bindOwner(key)
            if (outbox.pending.size >= SupportConversation.MAX_PENDING) return false
            outbox = outbox.copy(pending = outbox.pending + PendingSupportMessage(
                clientId = UUID.randomUUID().toString(),
                body = text,
                createdAtEpochMs = System.currentTimeMillis(),
                imageFile = attachment?.takeIf { !it.audio }?.file?.absolutePath,
                audioFile = attachment?.takeIf { it.audio }?.file?.absolutePath,
                audioMs = attachment?.takeIf { it.audio }?.audioMs,
            ))
            persist()
            publish()
        }
        val sent = syncMutex.withLock { flushLocked(key) }
        // Picks up the automatic acknowledgement the server adds to a new conversation; offline, nothing went, so there is
        // nothing to pick up (audit 03 I-02: a fetch of 100 messages after every message, failing with the send).
        if (sent) refresh()
        return true
    }

    suspend fun retry(clientId: String) {
        val key = SupabaseClient.accountKey() ?: return
        synchronized(lock) {
            outbox = outbox.copy(pending = outbox.pending.map {
                if (it.clientId == clientId) it.copy(failed = false, rateLimited = false, rejected = false, retryAfterAt = 0L) else it
            })
            persist()
            publish()
        }
        syncMutex.withLock { flushLocked(key) }
    }

    /** Drops a message that was not sent; a file it had already uploaded is deleted from the bucket too. */
    suspend fun discard(clientId: String) {
        val uploaded = synchronized(lock) {
            val dropped = outbox.pending.filter { it.clientId == clientId }
            dropped.forEach(::deleteLocalFiles)
            outbox = outbox.copy(pending = outbox.pending.filterNot { it.clientId == clientId })
            persist()
            publish()
            dropped.flatMap { listOfNotNull(it.imagePath, it.audioPath) }
        }
        if (uploaded.isNotEmpty()) SupabaseClient.deleteSupportFiles(uploaded)
    }

    /**
     * The driver's reaction on a confirmed message ([SupportConversation.toggled] decides add or
     * take back); shown at once and put back if the server does not confirm it.
     */
    suspend fun react(message: SupportMessage, chosen: String): Boolean {
        val id = message.id ?: return false
        val reaction = SupportConversation.toggled(message.driverReaction, chosen)
        val (previous, turn) = synchronized(lock) {
            val old = thread
            thread = thread.copy(messages = thread.messages.map { if (it.id == id) it.copy(driverReaction = reaction) else it })
            publish()
            val t = (reactionTurns[id] ?: 0) + 1
            reactionTurns[id] = t
            old.messages.firstOrNull { it.id == id }?.driverReaction to t
        }
        val ok = SupabaseClient.supportReact(id, reaction).getOrNull() == true
        // Only the newest reaction on the message is put back when refused (audit 03 M-04): an older one failing after a
        // newer one went through undid the driver's newer choice on the screen.
        if (!ok) synchronized(lock) {
            if (reactionTurns[id] == turn) {
                thread = thread.copy(messages = thread.messages.map { if (it.id == id) it.copy(driverReaction = previous) else it })
                publish()
            }
        }
        return ok
    }

    /** Wiped with the account or on sign-out. */
    fun clear() = synchronized(lock) {
        // The account's waiting retry and the files it meant to remove go with it (audit 03 M-04); the server's daily
        // sweep takes those files, which the next account could not delete anyway.
        retryJob?.cancel()
        retryJob = null
        orphaned.clear()
        reactionTurns.clear()
        outbox = SupportOutbox()
        thread = SupportThread()
        _state.value = SupportUiState()
        runCatching { prefs?.edit()?.remove(KEY)?.apply() }
        runCatching { outDir?.listFiles()?.forEach { it.delete() } }
        SupportFiles.clear()
    }

    /** Sends waiting messages in order; must run under [syncMutex]. Stops at the first fault; true when one was sent. */
    private suspend fun flushLocked(key: String): Boolean {
        var sentAny = false
        deleteOrphans()
        while (true) {
            val next = synchronized(lock) {
                if (outbox.owner != key) null else SupportConversation.nextToSend(outbox.pending, System.currentTimeMillis())
            } ?: break
            val ready = uploadFiles(next) ?: break
            val result = SupabaseClient.sendSupportMessage(
                clientId = ready.clientId,
                body = ready.body,
                appVersion = BuildConfig.VERSION_NAME.takeIf { it.length in 1..32 && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c in "._-" } },
                correlationId = TelemetryRepository.currentCorrelationId(),
                imagePath = ready.imagePath,
                audioPath = ready.audioPath,
                audioMs = ready.audioMs,
            )
            synchronized(lock) {
                if (outbox.pending.any { it.clientId == ready.clientId }) {
                    outbox = when (result) {
                        SupabaseClient.SupportSendResult.SENT -> {
                            // The sent files become the cached copies, so they are never downloaded back.
                            ready.imageFile?.let { file -> ready.imagePath?.let { SupportFiles.adopt(File(file), it) } }
                            ready.audioFile?.let { file -> ready.audioPath?.let { SupportFiles.adopt(File(file), it) } }
                            thread = thread.copy(closed = false, messages = thread.messages +
                                SupportMessage(ready.clientId, SupportSender.DRIVER, ready.body, ready.createdAtEpochMs,
                                    imagePath = ready.imagePath, audioPath = ready.audioPath, audioMs = ready.audioMs))
                            outbox.copy(pending = outbox.pending.filterNot { it.clientId == ready.clientId })
                        }
                        SupabaseClient.SupportSendResult.RATE_LIMITED -> outbox.markPending(ready.clientId) {
                            it.copy(rateLimited = true, retryAfterAt = System.currentTimeMillis() + SupportConversation.RATE_LIMIT_WAIT_MS)
                        }
                        SupabaseClient.SupportSendResult.REJECTED -> outbox.markPending(ready.clientId) { it.copy(failed = true, rejected = true) }
                        SupabaseClient.SupportSendResult.RETRY -> outbox.markPending(ready.clientId) { it.copy(failed = true) }
                    }
                    persist()
                    publish()
                }
            }
            if (result == SupabaseClient.SupportSendResult.RATE_LIMITED) retryWhenDue(key, System.currentTimeMillis() + SupportConversation.RATE_LIMIT_WAIT_MS)
            if (result != SupabaseClient.SupportSendResult.SENT) break
            sentAny = true
        }
        return sentAny
    }

    /**
     * Uploads [message]'s photo or voice note once and records the bucket path; null stops the
     * flush (the message is marked failed, or rejected when the file is gone or refused).
     */
    private suspend fun uploadFiles(message: PendingSupportMessage): PendingSupportMessage? {
        var current = message
        for (audio in listOf(false, true)) {
            val file = (if (audio) current.audioFile else current.imageFile) ?: continue
            if ((if (audio) current.audioPath else current.imagePath) != null) continue
            val folder = SupabaseClient.accountId()
            // The size first (audit 03 M-04): a file past the bound is refused without reading it whole into memory.
            val bytes = withContext(Dispatchers.IO) {
                runCatching { File(file).takeIf { it.length() in 1..SupabaseClient.MAX_SUPPORT_BYTES.toLong() }?.readBytes() }.getOrNull()
            }
            val uploaded = when {
                folder == null -> Result.failure(SupabaseClient.FeatureException(SupabaseClient.FeatureFailure.SESSION))
                bytes == null -> Result.failure(SupabaseClient.FeatureException(SupabaseClient.FeatureFailure.REJECTED))
                else -> SupabaseClient.uploadSupportFile(bytes, audio)
            }
            val path = uploaded.getOrNull()
            val gone = synchronized(lock) { outbox.pending.none { it.clientId == message.clientId } }
            if (gone) {
                // Discarded (or the account changed) while it uploaded: the file no message carries is removed now,
                // not left in the bucket (audit A4-13).
                // A failed delete keeps the path for the next flush, as below (audit 03 M-04).
                if (path != null && runCatching { SupabaseClient.deleteSupportFiles(listOf(path)) }.getOrNull()?.isSuccess != true) orphaned += path
                return null
            }
            synchronized(lock) {
                if (outbox.pending.none { it.clientId == message.clientId }) {
                    if (path != null) orphaned += path
                    return null
                }
                outbox = outbox.markPending(message.clientId) {
                    when {
                        path != null -> if (audio) it.copy(audioPath = path) else it.copy(imagePath = path)
                        SupabaseClient.featureFailureOf(uploaded.exceptionOrNull()) == SupabaseClient.FeatureFailure.REJECTED ->
                            it.copy(failed = true, rejected = true)
                        else -> it.copy(failed = true)
                    }
                }
                persist()
                publish()
                current = outbox.pending.first { it.clientId == message.clientId }
            }
            if (path == null) return null
        }
        return current
    }

    /** Paths uploaded for a message discarded in the instant after the check: deleted on the next flush. */
    private val orphaned = java.util.Collections.synchronizedList(ArrayList<String>())
    /** The newest reaction sent per message id (under [lock]). */
    private val reactionTurns = HashMap<String, Int>()

    private suspend fun deleteOrphans() {
        val paths = synchronized(orphaned) { orphaned.toList().also { orphaned.clear() } }
        if (paths.isNotEmpty() && SupabaseClient.deleteSupportFiles(paths).isFailure) orphaned.addAll(paths)
    }

    private fun deleteLocalFiles(message: PendingSupportMessage) {
        listOfNotNull(message.imageFile, message.audioFile).forEach { path ->
            // Only files this repository created; a stored path is never trusted further.
            val dir = outDir ?: return@forEach
            val file = File(path)
            if (file.parentFile?.canonicalPath == dir.canonicalPath) runCatching { file.delete() }
        }
    }

    private fun SupportOutbox.markPending(clientId: String, change: (PendingSupportMessage) -> PendingSupportMessage) =
        copy(pending = pending.map { if (it.clientId == clientId) change(it) else it })

    // The pages before the newest the server sends, read on asking; cleared with the account.
    private var older: List<SupportMessage> = emptyList()
    private var olderMore = false

    private fun bindOwner(key: String) {
        if (outbox.owner == key) return
        outbox.pending.forEach(::deleteLocalFiles)
        SupportFiles.clear()
        outbox = SupportOutbox(owner = key)
        thread = SupportThread()
        older = emptyList(); olderMore = false
        _state.value = SupportUiState()
        persist()
    }

    private fun publish(
        loading: Boolean = _state.value.loading,
        loadFailed: Boolean = _state.value.loadFailed,
        unread: Int = _state.value.unread,
        failure: SupabaseClient.FeatureFailure? = _state.value.failure,
    ) {
        _state.value = SupportUiState(
            messages = SupportConversation.timeline(thread, outbox.pending),
            closed = thread.closed,
            unread = unread,
            loaded = _state.value.loaded || (!loading && !loadFailed),
            loading = loading,
            loadFailed = loadFailed,
            failure = if (loadFailed) failure else null,
            thread = thread,
            olderAvailable = olderMore,
        )
    }

    private fun persist() {
        val serialized = runCatching { json.encodeToString(outbox) }.getOrNull() ?: return
        runCatching { prefs?.edit()?.putString(KEY, serialized)?.apply() }
    }
}
