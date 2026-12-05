package app.sabbaq.admin

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The administration's inbox reaches the phone while the app is closed (review 2026-11-24): in the single app the
 * drivers' sync job and push raised the server's notices to administrators (guard rollbacks, auto-repair requests,
 * failed scheduled jobs, payment requests). Every 30 minutes on any network the saved session resumes, the inbox is
 * read, and each new unread server notice of the last day is raised once; a tap opens the inbox. Nothing of the drivers'
 * job runs here (no licence check, no setup reminders).
 */
class AdminInboxJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        // One run at a time (audit 05 H-07): a new start replaced the old run's handle and left it running.
        work?.cancel()
        work = scope.launch {
            // A run lost to the network is retried with the scheduler's backoff, not only at the next period.
            val retry = runCatching { sync(applicationContext) }.getOrDefault(Outcome.RETRY) == Outcome.RETRY
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    enum class Outcome { DONE, RETRY, SIGNED_OUT }

    companion object {
        private const val JOB_ID = 61_001
        // The shortest period JobScheduler keeps (audit 18 §8.1: urgent notices waited up to half an hour).
        private const val PERIOD_MS = 15 * 60_000L
        private const val CHANNEL_ID = "sabbaq_admin_inbox"
        private const val PREFS = "sabbaq_admin_inbox"
        private const val KEY_ALERTED = "alerted"
        private const val BASE_ID = 30_000
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
        private const val MAX_PER_RUN = 10
        const val EXTRA_OPEN_INBOX = "app.sabbaq.admin.extra.OPEN_INBOX"

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, AdminInboxJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(job) }
        }

        /** Signed out: no session to read with, nothing to raise. */
        fun cancel(context: Context) {
            runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
        }

        /**
         * Signing out takes the shown notices with it (they can name a driver or an amount) and forgets which were shown,
         * so another administrator on this phone is told of them again (audit 05 H-07).
         */
        fun signedOut(context: Context) {
            cancel(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            runCatching { manager?.activeNotifications?.filter { it.notification.channelId == CHANNEL_ID }?.forEach { manager.cancel(it.tag, it.id) } }
            runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply() }
        }

        /** What one run needs from the session, the server and the phone (a seam, so a test runs the steps; Gemini 279 #43). */
        internal interface Steps {
            fun hasSavedSession(): Boolean
            suspend fun resume(): Boolean?
            suspend fun isAdmin(): Boolean?
            suspend fun refreshInbox(): Boolean
            fun cancel()
            fun raiseNew()
        }

        suspend fun sync(context: Context): Outcome = runSteps(object : Steps {
            override fun hasSavedSession() = SupabaseClient.hasSavedSession()
            override suspend fun resume() = SupabaseClient.resumeWithoutLicence().getOrNull()
            override suspend fun isAdmin() = AdminNetwork.access().getOrNull()
            override suspend fun refreshInbox() = AdminAlerts.load(unreadOnly = true).onSuccess { latest = it.items }.isSuccess
            // Ended in the background (refused session, no longer an administrator): the shown notices, which can name a
            // driver or an amount, go with it, as at a sign-out (Gemini 279 #180).
            override fun cancel() = signedOut(context)
            override fun raiseNew() = raiseNew(context)
        })

        internal suspend fun runSteps(s: Steps): Outcome {
            // No session left (refused, or signed out): the job stops waking the phone (audit 05 H-07: it ran forever).
            if (!s.hasSavedSession()) { s.cancel(); return Outcome.SIGNED_OUT }
            if (s.resume() != true) {
                if (!s.hasSavedSession()) { s.cancel(); return Outcome.SIGNED_OUT }
                return Outcome.RETRY
            }
            // No longer an administrator: nothing of the inbox is raised, and the job ends.
            when (s.isAdmin()) {
                false -> { s.cancel(); return Outcome.SIGNED_OUT }
                null -> return Outcome.RETRY
                true -> Unit
            }
            if (!s.refreshInbox()) return Outcome.RETRY
            s.raiseNew()
            return Outcome.DONE
        }

        private fun raiseNew(context: Context) {
            // Notices the system would drop (notifications off) are not marked shown: they come once allowed (audit 05 H-07).
            if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            // Nor while the administrator switched this channel off (Gemini 279 #180).
            val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL_ID)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val alerted = prefs.getString(KEY_ALERTED, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
            val seen = alerted.toHashSet()
            val recent = System.currentTimeMillis() - MAX_AGE_MS
            val fresh = latest
                .filter { !it.read && it.id !in seen && (it.createdAt?.toEpochMilli() ?: 0L) >= recent }
                .take(MAX_PER_RUN)
            if (fresh.isEmpty()) return
            // Tagged by the notice's own id: two notices never replace each other (a 12-bit hash of the id could).
            fresh.forEach { post(context, it.id, it.title, it.body, AdminAlerts.destination(it)) }
            prefs.edit().putString(KEY_ALERTED, (alerted + fresh.map { it.id }).distinct().takeLast(200).joinToString("\n")).apply()
        }

        /** The unread notices the last run read (0208), raised by [raiseNew]. */
        @Volatile private var latest: List<AdminAlert> = emptyList()

        internal fun requestCode(tag: String): Int = BASE_ID + (tag.hashCode() and 0x3FFF_FFFF) % 1_000_000

        private fun post(context: Context, tag: String, title: String, body: String, destination: String?) {
            val ctx = context.applicationContext
            val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
            val ar = LocaleManager.isArabic()
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
                if (ar) "رسائل الإدارة" else "Administration messages", NotificationManager.IMPORTANCE_HIGH))
            val intent = Intent(ctx, AdminActivity::class.java).putExtra(EXTRA_OPEN_INBOX, true)
                .putExtra(AdminDeepLink.EXTRA_TARGET, destination)
                .putExtra(AdminDeepLink.EXTRA_NOTICE_ID, tag)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // One request code per notice (Gemini 279 #180): with one code for all, FLAG_UPDATE_CURRENT gave every shown
            // notice the last one's target.
            val open = PendingIntent.getActivity(ctx, requestCode(tag), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // An administration notice can name a driver or an amount: on a locked screen only a generic line shows, the
            // text after the phone is unlocked (security review 2026-11-24).
            val generic = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setContentTitle(if (ar) "إدارة سبّاق" else "Sabbaq Admin")
                .setContentText(if (ar) "رسالة إدارة جديدة" else "New administration message")
                .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
                .build()
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(generic)
                .setAutoCancel(true)
                .setContentIntent(open)
                // Quiet nights (audit 18 §8.8): a notice arrives without sound, the server's alarms still ring.
                .setSilent(ctx.getSharedPreferences(AdminPrefs.FILE, Context.MODE_PRIVATE).getBoolean(AdminPrefs.QUIET_NIGHTS, false)
                    && AdminPrefs.quietNow() && !AdminPrefs.alarm(title))
                .build()
            runCatching { manager.notify(tag, BASE_ID, n) }
        }
    }
}
