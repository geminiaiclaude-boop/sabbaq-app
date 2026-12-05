package app.sabbaq.admin

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The payment requests list outside the screen (audit 20 U-04): what is shown, filtered and paged, and every action that
 * moves money, behind one lock. Two taps, a reload during a review, or a page arriving for filters no longer shown can no
 * longer race: a review waits for the load before it and the reviewed row leaves the list in the same step; an answer
 * for old filters is dropped. The screen only draws [state] and keeps its dialogs.
 */
class AdminPaymentsState(
    private val page: suspend (status: String?, search: String, offset: Int, country: String?) -> Result<AdminPayments.RequestsPage>,
    private val reviewCall: suspend (id: Long, approve: Boolean, note: String?, internal: String?) -> Result<String?>,
    private val refundCall: suspend (id: Long, reason: String) -> Result<String?>,
) {
    data class View(
        val status: String? = "pending", val search: String = "", val country: String? = null,
        val rows: List<AdminPayments.AdminRequest> = emptyList(), val total: Int = 0, val hasMore: Boolean = false,
        val busy: Boolean = false, val failed: Throwable? = null,
    )

    private val lock = Mutex()
    private val view = MutableStateFlow(View())
    val state: StateFlow<View> = view.asStateFlow()
    // Filters are numbered: a page read for older ones is never shown.
    @Volatile private var generation = 0

    fun filter(status: String? = view.value.status, search: String = view.value.search, country: String? = view.value.country) {
        generation++
        view.update { it.copy(status = status, search = search.take(40), country = country) }
    }

    /** The first page for the filters shown now. */
    suspend fun load() {
        val mine = generation
        val f = view.value
        lock.withLock {
            view.update { it.copy(busy = true) }
            val result = page(f.status, f.search, 0, f.country)
            if (mine == generation) result.fold(
                { p -> view.update { it.copy(rows = p.items, total = p.total, hasMore = p.hasMore, failed = null) } },
                { e -> view.update { it.copy(failed = e) } })
            view.update { it.copy(busy = false) }
        }
    }

    /** The next page, each request once. */
    suspend fun more() {
        val mine = generation
        lock.withLock {
            val f = view.value
            view.update { it.copy(busy = true) }
            val result = page(f.status, f.search, f.rows.size, f.country)
            if (mine == generation) result.fold(
                { p -> view.update { v -> v.copy(rows = (v.rows + p.items).distinctBy { it.id }, total = p.total, hasMore = p.hasMore, failed = null) } },
                { e -> view.update { it.copy(failed = e) } })
            view.update { it.copy(busy = false) }
        }
    }

    /**
     * Approves or rejects; the server's refusal code, or null when applied. An applied review takes the row out of the
     * list at once, so its buttons are never pressed again; a request no longer listed is not sent at all.
     */
    suspend fun review(id: Long, approve: Boolean, note: String?, internal: String?): Result<String?> = lock.withLock {
        if (view.value.rows.none { it.id == id }) return@withLock Result.success("already_reviewed")
        view.update { it.copy(busy = true) }
        val r = reviewCall(id, approve, note, internal)
        if (r.getOrNull() == null && r.isSuccess) view.update { v -> v.copy(rows = v.rows.filterNot { it.id == id }, total = (v.total - 1).coerceAtLeast(0)) }
        view.update { it.copy(busy = false) }
        r
    }

    suspend fun refund(id: Long, reason: String): Result<String?> = lock.withLock {
        view.update { it.copy(busy = true) }
        val r = refundCall(id, reason)
        view.update { it.copy(busy = false) }
        r
    }

    companion object {
        fun live() = AdminPaymentsState(AdminPayments::requestsPage, AdminPayments::review, AdminPayments::refund)
    }
}

/**
 * The newest of a screen's loads (audit 21 NAIVE-04): starting one cancels the one before, so a slow answer for the
 * view left a moment ago never replaces the view now asked for. For reads only; an action that writes is not cancelled.
 */
class LatestJob {
    private var job: kotlinx.coroutines.Job? = null

    fun launch(scope: kotlinx.coroutines.CoroutineScope, block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): kotlinx.coroutines.Job {
        job?.cancel()
        return scope.launch(block = block).also { job = it }
    }
}

/**
 * One sensitive action at a time on a screen (audit 20 U-04): generating codes, revoking a batch, publishing zones. A tap
 * while one runs is refused, not queued behind it, and [busy] is what the buttons read.
 */
class AdminActionGate {
    private val lock = Mutex()
    private val running = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = running.asStateFlow()

    /** Runs [action] unless another one is running; false when refused. */
    suspend fun run(action: suspend () -> Unit): Boolean {
        if (!lock.tryLock()) return false
        try { running.value = true; action() } finally { running.value = false; lock.unlock() }
        return true
    }
}
