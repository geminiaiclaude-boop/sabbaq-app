package app.sabbaq.ui.admin

import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminExports
import app.sabbaq.admin.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The shared export of every admin screen (audit 20 U-03). [start] reads the rows page by page into a cache file as they
 * come (telling how many so far), whose path survives a rebuilt screen, then offers «حفظ في الجهاز» and «مشاركة الملف».
 */
internal class AdminExport(
    private val run: (name: String, read: suspend (Appendable, (Int) -> Unit) -> Result<Int>) -> Unit,
    private val progressState: () -> Int?,
) {
    /** Starts reading; [read] writes the file's text to its first argument, off the main thread, and answers the row count:
     * 0 = nothing to export, below 0 = it already said why no file is made. */
    fun start(name: String, read: suspend (out: Appendable, progress: (Int) -> Unit) -> Result<Int>) = run(name, read)
    /** Rows read so far while an export runs, else null. */
    val progress: Int? get() = progressState()
}

@Composable
internal fun rememberAdminExport(session: AdminSession, mime: String = "text/csv", sensitive: Boolean = true): AdminExport {
    val ar = LocaleManager.isArabic()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var path by rememberSaveable { mutableStateOf<String?>(null) }
    var rows by rememberSaveable { mutableIntStateOf(0) }
    var progress by remember { mutableStateOf<Int?>(null) }
    val save = app.sabbaq.ui.rememberLauncherOrNull(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val file = AdminExports.file(context, path)
        if (uri == null || file == null) return@rememberLauncherOrNull
        scope.launch {
            val ok = withContext(Dispatchers.IO) { AdminExports.saveTo(context, file, uri) }
            AdminToast.show(if (ok) success((if (ar) "حُفظ ملف فيه $rows سطرًا." else "Saved a file with $rows rows.") +
                    if (sensitive) (if (ar) " فيه بيانات حساسة: احفظه في مكان آمن." else " It holds sensitive data: keep it safe.") else "")
                else failure(if (ar) "تعذر حفظ الملف في الموقع المختار." else "Could not save the file at the chosen location."))
        }
    }
    val export = remember {
        lateinit var go: (String, suspend (Appendable, (Int) -> Unit) -> Result<Int>) -> Unit
        go = { name, read ->
            if (progress == null) scope.launch {
                progress = 0
                // Read and written off the main thread, one page at a time; nothing of it is kept in memory.
                val result = withContext(Dispatchers.IO) {
                    AdminExports.cleanup(context)
                    AdminExports.stream(AdminExports.dir(context), name) { out -> read(out) { n -> progress = n } }
                }
                progress = null
                result.fold({ (file, count) ->
                    // Below zero: the reader already said why no file is made.
                    if (count < 0) return@fold
                    if (count == 0 || file == null) { AdminToast.show(info(if (ar) "لا سطور تطابق؛ لم يُنشأ ملف." else "No rows match; no file was made.")); return@fold }
                    rows = count; path = file.path
                }, {
                    val why = if (it is AdminExports.WriteFailed) failure(if (ar) "تعذر كتابة الملف المؤقت." else "Could not write the temporary file.")
                        else session.failureOf(it, if (ar) "تعذر التصدير." else "Could not export.")
                    AdminToast.show(why.copy(action = AdminNoticeAction(if (ar) "حاول مرة أخرى" else "Try again") { go(name, read) }))
                })
            }
        }
        AdminExport(go, { progress })
    }
    progress?.let { n ->
        AlertDialog(onDismissRequest = {}, confirmButton = {},
            title = { Text(stringResource(R.string.ad_export_reading)) }, text = { Text(stringResource(R.string.ad_export_progress, n)) })
    }
    AdminExports.file(context, path)?.let { file ->
        AlertDialog(onDismissRequest = { path = null },
            title = { Text(stringResource(R.string.ad_export_ready, rows)) },
            text = { Text(stringResource(R.string.ad_export_ready_sub)) },
            confirmButton = {
                TextButton(onClick = { save?.launch(file.name) }, enabled = save != null) { Text(stringResource(R.string.ad_export_save)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    runCatching { context.startActivity(AdminExports.shareIntent(context, file, mime)) }
                        .onFailure { AdminToast.show(failure(if (ar) "لا تطبيق يستقبل الملف." else "No app takes the file.")) }
                }) { Text(stringResource(R.string.ad_export_share)) }
            })
    }
    return export
}
