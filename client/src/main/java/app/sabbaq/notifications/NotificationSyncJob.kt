package app.sabbaq.notifications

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
import app.sabbaq.Settings
import app.sabbaq.core.SetupReminders
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.KeeperService
import app.sabbaq.ui.MainActivity
import app.sabbaq.ui.OnboardingPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Notifications reach the driver with the app closed (owner, 2026-11-03): every 30 minutes on any
 * network, whether monitoring runs or not, Android wakes this job to pull the administration's
 * messages and the account changes (trial, subscription, device, suspension) into the inbox and
 * raise the new ones as phone notifications, and to send the install-to-use reminders
 * (SetupReminders). The monitoring service does the same every 5 minutes while it runs; both share
 * [SystemAlerts], so a message is raised once.
 */
class NotificationSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        work = scope.launch {
            // A stop from Android cancels the sync where it is (audit 03 M-05: runCatching took the cancellation for a
            // failure, the calls went on and the job reported itself finished); onStopJob asks for the retry then.
            try {
                sync(applicationContext)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 51_006
        private const val PERIOD_MS = 30 * 60_000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, NotificationSyncJob::class.java))
                .setPeriodic(PERIOD_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(job) }
        }

        private const val SOON_JOB_ID = 51_007

        /**
         * One full sync as soon as Android allows (expedited on Android 12+), for a push whose ten seconds ran out
         * before the sync finished: the rest no longer waits up to 30 minutes for the periodic run.
         */
        fun runSoon(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val builder = JobInfo.Builder(SOON_JOB_ID, ComponentName(context, NotificationSyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            val expedited = android.os.Build.VERSION.SDK_INT >= 31 &&
                runCatching { scheduler.schedule(builder.setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
            if (!expedited) runCatching {
                // setExpedited exists from Android 12 only; the builder is reused after a refused expedited try.
                if (android.os.Build.VERSION.SDK_INT >= 31) builder.setExpedited(false)
                scheduler.schedule(builder.build())
            }
        }

        /**
         * The push's sync: the inbox first, because the push is what announced a new message and Android gives the
         * handler about ten seconds (the licence check can renew the session and report the fingerprint first, and a
         * cut before the inbox left the message for the periodic run). Account changes the licence answer adds are
         * raised right after it.
         */
        suspend fun syncPush(context: Context) {
            // Each step lets a cancellation through: the push's 9-second limit stops the sync there, not after every
            // step ran anyway (audit A4-06: runCatching swallowed the timeout).
            if (SupabaseClient.accountKey() == null && SupabaseClient.hasSavedSession()) step { SupabaseClient.restoreSession() }
            if (SupabaseClient.accountKey() != null) {
                val known = NotificationCenter.state.value.items.mapTo(HashSet()) { it.id }
                val raised = if (step { NotificationCenter.refresh() } == true) SystemAlerts.raiseNew(context, known) else 0
                step { SupabaseClient.revalidateLicense() }
                // The licence answer's account changes become items now, then are raised (audit A4-06); both together
                // stay within the three alerts of one sync (audit 03 M-05: six could go out).
                step { NotificationCenter.applyAccountRules() }
                SystemAlerts.raiseNew(context, known, limit = 3 - raised)
                step { app.sabbaq.fleet.EnginePolicyRepository.refresh() }
                // The fleet's learnt words too (audit 11 UPG-07): they are announced by the same push.
                step { app.sabbaq.fleet.FleetRepository.refreshLexicon() }
                step { PushSetup.register(context) }
            }
            SystemAlerts.remind(context)
        }

        /** [block]'s value, or null on its failure; a cancellation is passed on. */
        private suspend fun <T> step(block: suspend () -> T): T? = try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        suspend fun sync(context: Context) {
            // Every step lets a cancellation through (audit 03 M-05), as the push's sync does.
            if (SupabaseClient.accountKey() == null && SupabaseClient.hasSavedSession()) step { SupabaseClient.restoreSession() }
            if (SupabaseClient.accountKey() != null) {
                val known = NotificationCenter.state.value.items.mapTo(HashSet()) { it.id }
                // An administration change (suspension, extension, approval) reaches the access at once:
                // the push that announced it runs this sync, so the licence is asked again here.
                step { SupabaseClient.revalidateLicense() }
                // A new or rolled-back engine policy is announced the same way (0031).
                step { app.sabbaq.fleet.EnginePolicyRepository.refresh() }
                // The fleet's learnt words too (audit 11 UPG-07): they are announced by the same push.
                step { app.sabbaq.fleet.FleetRepository.refreshLexicon() }
                if (step { NotificationCenter.refresh() } == true) SystemAlerts.raiseNew(context, known)
                // A driver who signed in since the last run gets their instant-notification token saved.
                step { PushSetup.register(context) }
            }
            SystemAlerts.remind(context)
        }
    }
}

/** Raising inbox items and lifecycle reminders as phone notifications, each once. */
object SystemAlerts {
    private const val PREFS = "sabbaq_system_alerts"
    private const val KEY_ALERTED = "alerted"
    private const val KEY_ALERTED_LIST = "alerted_list"
    private const val KEY_REMINDED = "reminded"
    private const val BASE_ID = 20_000
    /** Not 1005, the update notice's id and request code: one replaced the other (NotificationIdsTest). */
    private const val REMINDER_ID = 1008
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    /** Account changes worth a phone alert; the others already raise their own or need none. */
    private val ACCOUNT_KEYS = listOf("local:trial-started", "local:subscription-active", "local:subscription-renewed",
        "local:sub-ending", "local:expired", "local:device-mismatch", "local:account-suspended", "local:shared-zones-")

    /**
     * New unread administration messages and account changes not in [known], at most [limit], each raised once per
     * account; how many were raised. One at a time (audit 03 M-05): the sync job, the push and the monitoring service
     * call it together, and two at once raised the same message and lost each other's record.
     */
    @Synchronized
    fun raiseNew(context: Context, known: Set<String>, limit: Int = 3): Int {
        if (limit <= 0) return 0
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Recorded per account (audit 03 M-05): a broadcast another account on this phone was alerted to is still new
        // for this one. An entry saved before (no account) counts for every account, as it did.
        val account = app.sabbaq.network.SupabaseClient.accountKey()?.let { app.sabbaq.core.Num.digest(it).take(12) } ?: return 0
        // In the order raised (a list, newest last): trimming a set cut arbitrary ids, the new ones among them, and the
        // same message was raised again (audit A4-19). A set saved before reads as it was.
        val alertedList = prefs.getString(KEY_ALERTED_LIST, null)?.split('\n')?.filter { it.isNotEmpty() }
            ?: prefs.getStringSet(KEY_ALERTED, emptySet()).orEmpty().toList()
        val alerted = alertedList.toHashSet()
        val recent = System.currentTimeMillis() - MAX_AGE_MS
        val fresh = NotificationCenter.state.value.items.filter { n ->
            !n.read && n.id !in known && n.id !in alerted && "$account|${n.id}" !in alerted && n.createdAtEpochMs >= recent &&
                (n.fromServer || ACCOUNT_KEYS.any { n.id.startsWith(it) })
        }.take(limit)
        if (fresh.isEmpty()) return 0
        fresh.forEach { post(context, BASE_ID + (it.id.hashCode() and 0xFFF), it.title, it.body, MainActivity.ROUTE_NOTIFICATIONS) }
        prefs.edit().putString(KEY_ALERTED_LIST, (alertedList + fresh.map { "$account|${it.id}" }).distinct().takeLast(200).joinToString("\n"))
            .remove(KEY_ALERTED).apply()
        return fresh.size
    }

    /** Another account signed in (AccountScope): its own first start and idle streak are reminded again. */
    fun forgetAccountReminders(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shown = prefs.getStringSet(KEY_REMINDED, emptySet()).orEmpty()
        return prefs.edit().putStringSet(KEY_REMINDED, SetupReminders.keptForNewAccount(shown)).commit()
    }

    /** The install-to-use reminder due now (SetupReminders), at most one per run. */
    fun remind(context: Context) {
        val ctx = context.applicationContext
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shown = prefs.getStringSet(KEY_REMINDED, emptySet()).orEmpty()
        val installedAt = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime }.getOrDefault(System.currentTimeMillis())
        val facts = SetupReminders.Facts(
            installedAtMs = installedAt,
            signedIn = SupabaseClient.hasSavedSession(),
            setupComplete = OnboardingPreferences.isComplete(ctx),
            everStarted = Settings.lastMonitoringStartedAtMs > 0L,
            monitoringOn = Settings.monitoringWanted,
            lastStartedAtMs = Settings.lastMonitoringStartedAtMs,
            paidOrTrial = Settings.subscriptionEndsAtMs > System.currentTimeMillis(),
        )
        val (reminder, tag) = SetupReminders.due(facts, System.currentTimeMillis(), shown) ?: return
        val ar = LocaleManager.isArabic()
        val (title, body) = when (reminder) {
            SetupReminders.Reminder.SIGN_IN -> (if (ar) "سبّاق ينتظرك" else "Sabbaq is waiting for you") to
                (if (ar) "سجّل الدخول وابدأ تجربتك، ليقبل سبّاق طلباتك المناسبة تلقائيًا." else "Sign in and start your trial so Sabbaq accepts the orders that suit you.")
            SetupReminders.Reminder.FINISH_SETUP -> (if (ar) "بقيت خطوات قليلة" else "A few steps left") to
                (if (ar) "أكمل «نجهز سبّاق معًا» في دقيقتين، وفيها فيديو يشرح كل خطوة." else "Finish the setup in two minutes; a video shows every step.")
            SetupReminders.Reminder.FIRST_START -> (if (ar) "سبّاق جاهز" else "Sabbaq is ready") to
                (if (ar) "اضبط شروطك ثم اضغط «ابدأ» ليبدأ قبول الطلبات المناسبة." else "Set your conditions, then press Start to begin accepting the orders that suit you.")
            SetupReminders.Reminder.COME_BACK -> (if (ar) "لم تشغّل سبّاق منذ أيام" else "Sabbaq has not run for days") to
                (if (ar) "اشتراكك فعّال. اضغط «ابدأ» قبل أن تعمل، ليقبل الطلبات عنك." else "Your subscription is active. Press Start before you drive so it accepts orders for you.")
        }
        post(context, REMINDER_ID, title, body)
        prefs.edit().putStringSet(KEY_REMINDED, shown + tag).apply()
        runCatching { app.sabbaq.telemetry.TelemetryRepository.trace(app.sabbaq.core.TelemetryStage.UPDATE_STATE, "reminder:" + reminder.key) }
    }

    /** An inbox item's alert opens the inbox ([route]); it disappears on the tap and stays there to be read again. */
    private fun post(context: Context, id: Int, title: String, body: String, route: String? = null) {
        val ctx = context.applicationContext
        KeeperService.createChannels(ctx)
        val intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (route != null) intent.putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, route)
        val open = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.notify(id, n) }
    }
}
