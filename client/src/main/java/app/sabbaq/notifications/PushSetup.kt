package app.sabbaq.notifications

import android.content.Context
import app.sabbaq.BuildConfig
import app.sabbaq.network.SupabaseClient
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Instant notifications (owner, 2026-11-03), like the reference's FCM: when the administration
 * sends a message or an account changes, the server wakes the phone at once (push-send, 0026)
 * instead of waiting for the next 30-minute sync. The push carries no text: it only tells the
 * phone to sync, and the message itself comes from Sabbaq's server as before (SystemAlerts).
 * Firebase is set up in code from config/public-backend.properties, without google-services.json.
 */
object PushSetup {
    private const val PREFS = "sabbaq_push"
    private const val KEY_SENT = "token_sent"
    private const val KEY_SENT_AT = "token_sent_at"
    private const val RESEND_MS = 7L * 24 * 60 * 60 * 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(context: Context) {
        if (BuildConfig.FIREBASE_APP_ID.isBlank() || BuildConfig.FIREBASE_API_KEY.isBlank()) return
        val app = context.applicationContext
        runCatching {
            if (FirebaseApp.getApps(app).isEmpty()) {
                FirebaseApp.initializeApp(app, FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .build())
            }
        }
        register(app)
    }

    /**
     * Signing out: the push token this phone sent for the signed-in account, which is forgotten here so the next sign-in
     * sends it again for its own account (audit 03 H-05). Null when none was sent.
     */
    fun forgetSent(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sent = prefs.getString(KEY_SENT, null)
        prefs.edit().remove(KEY_SENT).remove(KEY_SENT_AT).apply()
        val key = SupabaseClient.accountKey() ?: return null
        return sent?.takeIf { it.startsWith("$key:") }?.removePrefix("$key:")?.takeIf { it.isNotEmpty() }
    }

    /** Sends the token when a driver is signed in and it changed since the last send; retried on the next start. */
    fun register(context: Context, fresh: String? = null) {
        val app = context.applicationContext
        if (FirebaseApp.getApps(app).isEmpty()) return
        val save: (String) -> Unit = { token ->
            scope.launch {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val key = SupabaseClient.accountKey() ?: return@launch
                val sent = "$key:$token"
                // The same token is sent again once a week (audit 13 EF-01): a token the server forgot (a dead-token
                // sweep, a wiped table) came back only when Firebase changed it, which may be never.
                val sentAt = prefs.getLong(KEY_SENT_AT, 0L)
                val fresh = System.currentTimeMillis().let { now -> sentAt in (now - RESEND_MS)..now }
                if (prefs.getString(KEY_SENT, null) == sent && fresh) return@launch
                if (SupabaseClient.registerPushToken(token).isSuccess) {
                    prefs.edit().putString(KEY_SENT, sent).putLong(KEY_SENT_AT, System.currentTimeMillis()).apply()
                }
            }
        }
        if (fresh != null) { save(fresh); return }
        runCatching { FirebaseMessaging.getInstance().token.addOnSuccessListener { save(it) } }
    }
}

/** A push from Sabbaq's server: sync now, so new messages and account changes show at once. */
class SabbaqMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        PushSetup.register(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // The maintenance notice switched on or off (0152): read again at once.
        if (message.data["reason"] == "maintenance") {
            runBlocking { withTimeoutOrNull(9_000L) { runCatching { app.sabbaq.fleet.MaintenanceNotice.refresh() } } }
            return
        }
        // A road report from the driver's city (0149): fetched and told within the driver's distance; not a sync.
        if (message.data["reason"] == "road_alert") {
            runBlocking { withTimeoutOrNull(9_000L) { runCatching { app.sabbaq.roadalerts.RoadAlerts.refresh(applicationContext, alert = true) } } }
            return
        }
        // Android gives about ten seconds here: the inbox is pulled first (syncPush), and a sync cut by the limit
        // hands the rest to a one-off job at once instead of the 30-minute periodic run.
        val finished = runBlocking { withTimeoutOrNull(9_000L) { runCatching { NotificationSyncJob.syncPush(applicationContext) }; ensureActive(); true } }
        if (finished == null) runCatching { NotificationSyncJob.runSoon(applicationContext) }
    }
}
