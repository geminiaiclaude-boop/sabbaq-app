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

/** Compact privacy / deletion links; reused on sign-in, the account page and the disclosure. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SabbaqLegalLinks(modifier: Modifier = Modifier, showDeletion: Boolean = true) {
    val context = LocalContext.current
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { PublicLinks.open(context, PublicLinks.PRIVACY_POLICY) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.privacy_policy), style = MaterialTheme.typography.labelLarge)
        }
        if (showDeletion) {
            TextButton(onClick = { PublicLinks.open(context, PublicLinks.ACCOUNT_DELETION) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.account_deletion_request), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
