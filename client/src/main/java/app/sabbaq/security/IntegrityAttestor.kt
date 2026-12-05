package app.sabbaq.security

import android.content.Context
import app.sabbaq.BuildConfig
import app.sabbaq.network.SupabaseClient
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Google Play Integrity on this phone (0179; Gemini 279 #38): once a day, when the server says one is due, a classic
 * request with the server's one-time nonce and the Cloud project number (Sabbaq is an APK outside Google Play, so the
 * project is named in the request; it is the Firebase sender id, the same project). The token goes to the server, which
 * decodes it with Google; the verdict is for the administration and refuses nothing. The library ships in the drivers'
 * app only: elsewhere (the administration app, a phone without Google Play services) the call fails and is skipped.
 */
object IntegrityAttestor {
    @Volatile private var lastTryMs = 0L

    /** Asks at most every 6 hours a run; the server keeps it to one check a day and three nonces a day. */
    suspend fun checkIfDue(context: Context, nowMs: Long) {
        if (nowMs - lastTryMs < RETRY_MS && lastTryMs != 0L) return
        lastTryMs = nowMs
        val project = BuildConfig.FIREBASE_SENDER_ID.toLongOrNull() ?: return
        val nonce = SupabaseClient.integrityNonce().getOrNull() ?: return
        val token = withTimeoutOrNull(TOKEN_TIMEOUT_MS) { requestToken(context.applicationContext, nonce, project) } ?: return
        SupabaseClient.sendIntegrityToken(token)
    }

    private suspend fun requestToken(context: Context, nonce: String, project: Long): String? = runCatching {
        suspendCancellableCoroutine { cont ->
            IntegrityManagerFactory.create(context)
                .requestIntegrityToken(IntegrityTokenRequest.builder().setNonce(nonce).setCloudProjectNumber(project).build())
                .addOnSuccessListener { if (cont.isActive) cont.resume(it.token()) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
    }.getOrNull()

    private const val RETRY_MS = 6 * 60 * 60_000L
    private const val TOKEN_TIMEOUT_MS = 30_000L
}
