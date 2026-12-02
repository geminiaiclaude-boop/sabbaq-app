package app.sabbaq.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag

/**
 * Public legal pages. Google Play requires the privacy policy and the account-deletion
 * request page to be reachable from inside the app as well as from the store listing.
 */
internal object PublicLinks {
    const val PRIVACY_POLICY = "https://yahooyahoo99.github.io/privacy.html"
    const val ACCOUNT_DELETION = "https://yahooyahoo99.github.io/delete-account.html"
    /** The permanent download page sent to drivers (owner, 2026-10-30). */
    const val DOWNLOAD = "https://yahooyahoo99.github.io/download/"

    /**
     * Opens [url] in the browser; false when no app can handle it. It says so itself (audit 04 5.10: every caller ignored
     * the answer, and the tap did nothing at all on a phone with no browser).
     */
    fun open(context: Context, url: String): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess.also { if (!it) cannotOpen(context) }

    /** One short line when no app on the phone opens a link or a share; shown on the main thread. */
    fun cannotOpen(context: Context) {
        val appContext = context.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { android.widget.Toast.makeText(appContext, appContext.getString(app.sabbaq.R.string.link_open_failed), android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
}

/**
 * The privacy policy kept on the phone for reading without a connection (Gemini 279 #259). The website stays its one
 * source (handbook 1.9): its text is saved from there whenever the phone reaches it, at most once a day, and shown with
 * the day it was saved; nothing is bundled to drift from it.
 */
internal object PrivacyCopy {
    private const val FILE = "privacy_policy.txt"
    private const val MAX_BYTES = 400_000
    private const val FRESH_MS = 24L * 60 * 60 * 1000

    data class Copy(val text: String, val savedAtMs: Long)

    /** The copy on the phone, or null; read off the main thread. */
    fun saved(context: Context): Copy? = runCatching {
        val f = java.io.File(context.applicationContext.filesDir, FILE)
        if (!f.isFile) null else Copy(f.readText(), f.lastModified())
    }.getOrNull()?.takeIf { it.text.isNotBlank() }

    /** The website's text saved when the copy is a day old or more (or [force]); the copy kept when the site is not reached. */
    suspend fun refresh(context: Context, force: Boolean = false): Copy? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val old = saved(context)
        if (!force && old != null && System.currentTimeMillis() - old.savedAtMs < FRESH_MS) return@withContext old
        val html = runCatching {
            val c = java.net.URL(PublicLinks.PRIVACY_POLICY).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 15_000; c.instanceFollowRedirects = true
            try {
                if (c.responseCode != 200) null else c.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return@use null
                        out.write(buf, 0, n)
                    }
                    out.toString("UTF-8")
                }
            } finally { c.disconnect() }
        }.getOrNull()
        // A page with almost no text (an error page) does not replace a good copy.
        val text = html?.let { app.sabbaq.core.HtmlText.plain(it) }?.takeIf { it.length >= 200 } ?: return@withContext old
        runCatching {
            val f = java.io.File(context.applicationContext.filesDir, FILE)
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
        saved(context) ?: old
    }
}

/** The policy on the phone, with the day it was saved and a way to the website. */
@Composable
private fun PrivacyReaderDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var copy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<PrivacyCopy.Copy?>(null) }
    var loading by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        copy = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PrivacyCopy.saved(context) }
        copy = PrivacyCopy.refresh(context) ?: copy
        loading = false
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.privacy_policy)) },
        text = {
            androidx.compose.foundation.layout.Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val c = copy
                when {
                    c != null -> {
                        Text(stringResource(R.string.privacy_saved_on,
                            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(c.savedAtMs))),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(c.text, style = MaterialTheme.typography.bodySmall)
                    }
                    loading -> Text(stringResource(R.string.ref_loading))
                    else -> Text(stringResource(R.string.privacy_none_saved))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.privacy_close)) } },
        dismissButton = {
            TextButton(onClick = { PublicLinks.open(context, PublicLinks.PRIVACY_POLICY) }) { Text(stringResource(R.string.privacy_open_browser)) }
        },
    )
}

/** Compact privacy / deletion links; reused on sign-in, the account page and the disclosure. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SabbaqLegalLinks(modifier: Modifier = Modifier, showDeletion: Boolean = true) {
    val context = LocalContext.current
    var reading by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    // Saved while the phone is online, so it reads later without a connection (Gemini 279 #259).
    androidx.compose.runtime.LaunchedEffect(Unit) { PrivacyCopy.refresh(context) }
    if (reading) PrivacyReaderDialog { reading = false }
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { reading = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("privacy-read")) {
            Text(stringResource(R.string.privacy_policy), style = MaterialTheme.typography.labelLarge)
        }
        if (showDeletion) {
            TextButton(onClick = { PublicLinks.open(context, PublicLinks.ACCOUNT_DELETION) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.account_deletion_request), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
