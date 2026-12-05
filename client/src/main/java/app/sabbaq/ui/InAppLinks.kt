package app.sabbaq.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A page of Sabbaq a support message linked (audit 31-14), waiting for the driver screens to open it. */
internal object InAppLinks {
    private val _page = MutableStateFlow<String?>(null)
    val page: StateFlow<String?> = _page

    fun open(page: String) { _page.value = page }

    /** Taken by the screen that opened it. */
    fun consume() { _page.value = null }
}
