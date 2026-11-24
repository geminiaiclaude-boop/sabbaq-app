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
import app.sabbaq.notifications.NotificationCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
        work = scope.launch {
            runCatching { sync(applicationContext) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private const val JOB_ID = 61_001
        private const val PERIOD_MS = 30 * 60_000L
        private const val CHANNEL_ID = "sabbaq_admin_inbox"
        private const val PREFS = "sabbaq_admin_inbox"
        private const val KEY_ALERTED = "alerted"
        private const val BASE_ID = 30_000
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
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

        suspend fun sync(context: Context) {
            if (!SupabaseClient.hasSavedSession()) return
            if (SupabaseClient.restoreAdminSession().getOrNull() != true) return
            if (!NotificationCenter.refresh()) return
            raiseNew(context)
        }

        private fun raiseNew(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val alerted = prefs.getString(KEY_ALERTED, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
            val seen = alerted.toHashSet()
            val recent = System.currentTimeMillis() - MAX_AGE_MS
            val fresh = NotificationCenter.state.value.items
                .filter { !it.read && it.fromServer && it.id !in seen && it.createdAtEpochMs >= recent }
                .take(3)
            if (fresh.isEmpty()) return
            fresh.forEach { post(context, BASE_ID + (it.id.hashCode() and 0xFFF), it.title, it.body) }
            prefs.edit().putString(KEY_ALERTED, (alerted + fresh.map { it.id }).distinct().takeLast(200).joinToString("\n")).apply()
        }

        private fun post(context: Context, id: Int, title: String, body: String) {
            val ctx = context.applicationContext
            val manager = ctx.getSystemService(NotificationManager::class.java) ?: return
            val ar = LocaleManager.isArabic()
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
                if (ar) "رسائل الإدارة" else "Administration messages", NotificationManager.IMPORTANCE_HIGH))
            val intent = Intent(ctx, AdminActivity::class.java).putExtra(EXTRA_OPEN_INBOX, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val open = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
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
                .build()
            runCatching { manager.notify(id, n) }
        }
    }
}
