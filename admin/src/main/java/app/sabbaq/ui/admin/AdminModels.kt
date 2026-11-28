package app.sabbaq.ui.admin

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminRepository
import app.sabbaq.support.SupportFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The panel's state that must outlive its screen (audit 19 §7.1): a model of the activity, so turning the phone or the
 * screen being rebuilt keeps it, and work started from it (a reply being sent) is not cut when the screen goes. Each
 * section moves here what loses the administrator's work; what the server holds is simply loaded again.
 */
@Composable
internal inline fun <reified T : ViewModel> adminModel(): T {
    val context = LocalContext.current
    return remember(context) { ViewModelProvider(context.modelOwner())[T::class.java] }
}

@PublishedApi
internal fun Context.modelOwner(): ViewModelStoreOwner {
    var c: Context = this
    while (c !is ViewModelStoreOwner && c is ContextWrapper) c = c.baseContext
    return c as? ViewModelStoreOwner ?: error("the administration screen runs in its activity")
}

/**
 * The support inbox's replies on their way (audit 19 §7.3أ) and the file staged for the next one. Sent on the model's
 * scope: a reply is not cancelled half-way (its file uploaded, the reply not sent) when the phone turns.
 */
internal class AdminSupportModel : ViewModel() {
    var outbox by mutableStateOf(listOf<AdminOutgoing>())
        private set
    /** Counts the replies the server took, and the conversation of the last one: the open screen loads it again. */
    var sentTick by mutableIntStateOf(0)
        private set
    var sentThread: String? = null
        private set
    /** The last failure, for the conversation it belongs to. */
    var lastFailure by mutableStateOf<Pair<String, AdminNotice>?>(null)
        private set

    /** The photo or voice note staged for the next reply, and its bucket path once uploaded: kept when the phone turns. */
    var staged by mutableStateOf<app.sabbaq.support.SupportAttachment?>(null)
    var uploadedPath by mutableStateOf<String?>(null)

    fun add(item: AdminOutgoing) { outbox = outbox + item }

    fun discard(item: AdminOutgoing) {
        outbox = outbox.filterNot { it.clientId == item.clientId }
        // Never sent: its local file goes; one uploaded and not sent is the daily orphan sweep's (admin_support_orphans).
        item.attachment?.file?.delete()
    }

    fun failureShown() { lastFailure = null }

    private fun update(clientId: String, change: (AdminOutgoing) -> AdminOutgoing?) {
        outbox = outbox.mapNotNull { if (it.clientId == clientId) change(it) else it }
    }

    /**
     * Sends one reply: its file once (a retry keeps the uploaded path), then the reply with its fixed id, so a retry never
     * doubles it. The bubble goes when it is sent; a failure marks it «not sent» and says why.
     */
    fun deliver(item: AdminOutgoing, session: AdminSession) {
        update(item.clientId) { it.copy(failed = false) }
        viewModelScope.launch {
            val ar = LocaleManager.isArabic()
            val attachment = item.attachment
            var path = outbox.firstOrNull { it.clientId == item.clientId }?.uploadedPath
            if (attachment != null && path == null) {
                val bytes = withContext(Dispatchers.IO) { runCatching { attachment.file.readBytes() }.getOrNull() }
                val uploaded = if (bytes == null) null else AdminRepository.uploadSupportFile(item.thread, bytes, attachment.audio)
                path = uploaded?.getOrNull()
                if (path == null) {
                    update(item.clientId) { it.copy(failed = true) }
                    lastFailure = item.thread to (if (uploaded == null) failure(if (ar) "تعذر قراءة المرفق؛ أرفقه من جديد." else "Could not read the attachment; attach it again.")
                        else session.failureOf(uploaded.exceptionOrNull() ?: IllegalStateException(), if (ar) "تعذر رفع المرفق. أعد المحاولة." else "Could not upload the attachment. Try again."))
                    return@launch
                }
                update(item.clientId) { it.copy(uploadedPath = path) }
            }
            AdminRepository.reply(item.thread, item.clientId, item.body,
                imagePath = path?.takeIf { attachment?.audio == false },
                audioPath = path?.takeIf { attachment?.audio == true },
                audioMs = attachment?.audioMs).fold(
                onSuccess = {
                    // The sent file becomes the cached copy, so it is not downloaded back.
                    if (attachment != null && path != null) SupportFiles.adopt(attachment.file, path)
                    update(item.clientId) { null }
                    sentThread = item.thread
                    sentTick++
                },
                onFailure = {
                    update(item.clientId) { o -> o.copy(failed = true) }
                    lastFailure = item.thread to session.failureOf(it, if (ar) "تعذر إرسال الرد. أعد المحاولة؛ لن يتكرر الرد." else "Could not send the reply. Try again; the reply will not be duplicated.")
                },
            )
        }
    }
}
