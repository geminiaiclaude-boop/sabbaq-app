package app.sabbaq.admin

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.sabbaq.Settings
import app.sabbaq.ThemeMode
import app.sabbaq.network.SupabaseClient
import app.sabbaq.notifications.NotificationCenter
import app.sabbaq.ui.LoginFlowModel
import app.sabbaq.ui.LoginScreen
import app.sabbaq.ui.SabbaqShell
import app.sabbaq.ui.SessionRetry
import app.sabbaq.ui.admin.AdminPanel
import app.sabbaq.ui.theme.SabbaqTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the administration app is: resuming the saved session, signing in, or in the panel. */
enum class AdminRoute { RESUMING, RESUME_FAILED, SIGN_IN, PANEL }

/**
 * The administration app's session (owner, 2026-11-23). The saved session resumes without a licence or device check
 * (an administrator is not a driver of this phone); whether the account is still an administrator is the panel's own
 * check (AdminPanel asks the server on entry, and every admin call is refused by the server otherwise). A resume that
 * failed for the network is tried again by itself, as in the drivers' app (SessionRetry).
 */
class AdminSessionModel : ViewModel() {
    var route by mutableStateOf(AdminRoute.SIGN_IN)
        private set
    /** Why the sign-in page is shown again (a refused role or a lost session), for the page to say. */
    var notice by mutableStateOf<Int?>(null)
        private set
    private var started = false
    private var job: Job? = null
    private var failures = 0

    fun start() {
        if (started) return
        started = true
        if (SupabaseClient.hasSavedSession()) resume() else route = AdminRoute.SIGN_IN
    }

    fun resume() {
        // A resume already on the wire is kept; a pending automatic retry gives way to the one asked for now.
        if (route == AdminRoute.RESUMING && job?.isActive == true) return
        job?.cancel()
        route = AdminRoute.RESUMING
        job = viewModelScope.launch {
            val result = try {
                SupabaseClient.resumeWithoutLicence()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Result.failure(e)
            }
            when {
                result.getOrNull() == true -> { failures = 0; route = AdminRoute.PANEL }
                // No saved session any more, or the server refused it (signed out elsewhere, blocked, deleted).
                result.isSuccess || !SupabaseClient.hasSavedSession() -> { failures = 0; route = AdminRoute.SIGN_IN }
                else -> {
                    route = AdminRoute.RESUME_FAILED
                    val wait = SessionRetry.delayMs(failures++)
                    delay(wait)
                    if (route == AdminRoute.RESUME_FAILED) { job = null; resume() }
                }
            }
        }
    }

    fun signedIn() {
        failures = 0
        notice = null
        app.sabbaq.ui.admin.AdminSession.fresh()
        route = AdminRoute.PANEL
    }

    fun signOut(reason: Int? = null) {
        job?.cancel()
        app.sabbaq.ui.admin.AdminSession.clear()
        notice = reason
        route = AdminRoute.SIGN_IN
        NotificationCenter.clear()
        // Drivers' support photos and voice notes cached while reading the inbox, and the administrator's own attachments
        // staged for a reply (support_out), do not outlive the session (Gemini 279 #189); clear() takes SupportFiles too.
        app.sabbaq.support.SupportRepository.clear()
        // Not cancelled with the screen (audit 18 M1): signing out and closing the app at once still ends the server session.
        viewModelScope.launch(kotlinx.coroutines.NonCancellable) { SupabaseClient.revokeSession() }
    }

    /** The server refused the panel: no longer an administrator, or the session is gone. Signed out, with the reason. */
    fun denied(sessionLost: Boolean) =
        signOut(if (sessionLost) R.string.admin_signed_out_session else R.string.admin_signed_out_not_admin)
}

class AdminActivity : AppCompatActivity() {
    /** Each tap on an inbox notification (AdminInboxJob): the inbox opens, once the session is back. */
    private val inboxRequests = androidx.compose.runtime.mutableIntStateOf(0)

    // Before Android 13 there is no setRecentsScreenshotEnabled: the picture of the recent apps is taken after the panel
    // leaves the screen, so it is made secure while away and opened again on return (Gemini 279 #178). The owner's own
    // screenshots of the open panel stay possible.
    override fun onPause() {
        super.onPause()
        if (android.os.Build.VERSION.SDK_INT < 33) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onResume() {
        super.onResume()
        if (android.os.Build.VERSION.SDK_INT < 33) applySecureScreen(this)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openInboxIfAsked(intent)
    }

    private fun openInboxIfAsked(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(AdminInboxJob.EXTRA_OPEN_INBOX, false) != true) return
        intent.removeExtra(AdminInboxJob.EXTRA_OPEN_INBOX)
        // The notice is read on the server once the panel is open, and opens its place, or the notices page (0208).
        intent.getStringExtra(AdminDeepLink.EXTRA_NOTICE_ID)?.let { AdminDeepLink.pendingRead = it }
        intent.removeExtra(AdminDeepLink.EXTRA_NOTICE_ID)
        val target = intent.getStringExtra(AdminDeepLink.EXTRA_TARGET)
        intent.removeExtra(AdminDeepLink.EXTRA_TARGET)
        AdminDeepLink.open(target)
        inboxRequests.intValue += 1
    }

    companion object {
        fun applySecureScreen(activity: android.app.Activity) {
            val on = activity.getSharedPreferences(AdminPrefs.FILE, android.content.Context.MODE_PRIVATE).getBoolean(AdminPrefs.SECURE_SCREEN, false)
            if (on) activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            else activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light status-bar icons over the navy bar, as the drivers' app (audit 18 M1).
        enableEdgeToEdge(statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        // The recent-apps picture of the panel is hidden (audit 18 C2); the owner's own screenshots stay possible, which
        // FLAG_SECURE would forbid (they are sent to support and development).
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        // Screenshots stay possible unless the owner turns the protection on (audit 22 §2.2): on, no app on the phone can
        // capture or record the panel, its phone numbers and bank accounts.
        applySecureScreen(this)
        app.sabbaq.ui.admin.AdminSession.idleLimitMillis = getSharedPreferences(AdminPrefs.FILE, android.content.Context.MODE_PRIVATE)
            .getLong(AdminPrefs.IDLE_MS, app.sabbaq.ui.admin.AdminSession.IDLE_LIMIT_MILLIS)
        // A release whose signature is not ours, or a debugger on it, never opens the panel (audit 18 §8.7).
        if (app.sabbaq.security.TamperInspector.tampered(this)) {
            setContent { SabbaqTheme { Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.admin_tampered), style = MaterialTheme.typography.bodyLarge)
            } } }
            return
        }
        val session = ViewModelProvider(this)[AdminSessionModel::class.java]
        val loginFlow = ViewModelProvider(this)[LoginFlowModel::class.java]
        session.start()
        if (savedInstanceState == null) openInboxIfAsked(intent)
        setContent {
            // The inbox reaches the phone only while signed in; notifications are asked for once in the panel (Android 13+).
            // Granted: the notices waiting now are raised at once, not at the next half hour.
            val inboxScope = androidx.compose.runtime.rememberCoroutineScope()
            val notificationsPermission = app.sabbaq.ui.rememberLauncherOrNull(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
                if (granted) inboxScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { AdminInboxJob.sync(this@AdminActivity) } }
            }
            // Asked once per install (audit 05 M-07: kept in memory only, a refusal was asked again at every cold start).
            val askedPrefs = remember { getSharedPreferences("sabbaq_admin_app", android.content.Context.MODE_PRIVATE) }
            var notificationsAsked by remember { mutableStateOf(askedPrefs.getBoolean("notifications_asked", false)) }
            androidx.compose.runtime.LaunchedEffect(session.route) {
                when (session.route) {
                    AdminRoute.PANEL -> {
                        if (android.os.Build.VERSION.SDK_INT >= 33 && !notificationsAsked &&
                            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            notificationsAsked = true
                            askedPrefs.edit().putBoolean("notifications_asked", true).apply()
                            notificationsPermission?.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    AdminRoute.SIGN_IN -> AdminInboxJob.signedOut(this@AdminActivity)
                    else -> Unit
                }
            }
            // The panel's own confirmation and idle lock (audit 05 H-01): the bell and a tapped notification's inbox draw
            // outside the panel's cover, so they wait for it to be open; a pending tap opens the inbox once unlocked.
            var panelOpen by remember { mutableStateOf(false) }
            androidx.compose.runtime.LaunchedEffect(session.route) { if (session.route != AdminRoute.PANEL) panelOpen = false }
            // Scheduled only after the server confirmed the administrator (audit 05 H-07: it was scheduled before the check).
            androidx.compose.runtime.LaunchedEffect(panelOpen) { if (panelOpen) AdminInboxJob.schedule(this@AdminActivity) }
            var mode by remember { mutableStateOf(Settings.themeMode) }
            val systemDark = isSystemInDarkTheme()
            val dark = when (mode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
            SabbaqTheme(darkTheme = dark) {
                SabbaqShell(
                    showHeader = true,
                    themeMode = mode,
                    onThemeChange = { mode = it; Settings.themeMode = it },
                    onLogout = { loginFlow.reset(); session.signOut() },
                    allowLogout = session.route != AdminRoute.RESUMING,
                    isAuthenticated = session.route == AdminRoute.PANEL && panelOpen,
                    panel = app.sabbaq.ui.ShellPanel(stringResource(R.string.ad_shell_badge), stringResource(R.string.ad_shell_title),
                        stringResource(R.string.ad_shell_section), stringResource(R.string.ad_shell_logout_text), stringResource(R.string.ad_shell_logout_btn)),
                    // The administration's own notices page and count, not the drivers' inbox (0208).
                    inboxUnread = AdminDeepLink.unread,
                    onOpenInbox = { AdminDeepLink.alertsOpen = true },
                ) {
                    when (session.route) {
                        AdminRoute.RESUMING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator()
                                Text(stringResource(R.string.admin_resuming), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        AdminRoute.RESUME_FAILED -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(R.string.admin_resume_failed), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = session::resume) { Text(stringResource(R.string.admin_resume_retry)) }
                                // Another account, or none: never a dead end (audit 18 M1).
                                TextButton(onClick = { loginFlow.reset(); session.signOut() }) { Text(stringResource(R.string.admin_resume_sign_out)) }
                            }
                        }
                        AdminRoute.SIGN_IN -> LoginScreen(
                            onLoginSuccess = { loginFlow.reset(); session.signedIn() },
                            // Only an administrator enters, by the administration's own check and words (audit 23 A-07).
                            restricted = app.sabbaq.ui.RestrictedSignIn(stringResource(R.string.ad_login_title_admin),
                                stringResource(R.string.ad_login_err_not_admin), stringResource(R.string.ad_login_admin_not_kept),
                                AdminNetwork::isAdminToken),
                            initialInfo = session.notice?.let { stringResource(it) },
                            flow = loginFlow,
                        )
                        AdminRoute.PANEL -> AdminPanel(
                            onDenied = { lost -> loginFlow.reset(); session.denied(lost) },
                            onOpenChange = { panelOpen = it },
                            onSignOut = { loginFlow.reset(); session.signOut() },
                        )
                    }
                }
            }
        }
    }
}
