package app.sabbaq.service

import app.sabbaq.notifications.NotificationAccent
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.TelemetryStage
import app.sabbaq.core.engine.PausedReminderPolicy
import app.sabbaq.telemetry.TelemetryRepository
import app.sabbaq.ui.MainActivity

/**
 * An offer appeared while monitoring was off: a reminder that offers are arriving and Sabbaq is stopped, the first
 * after a stop and then every hour while offers keep coming (PausedReminderPolicy). A driver's monitoring stayed off
 * for a night of offers with nothing telling them (2026-11-01), and for a day after a single reminder (2026-11-12).
 */
object PausedOfferReminder {
    /** Its own id: 1004 is the floating button's foreground notification, which this replaced (NotificationIdsTest). */
    private const val NOTIFICATION_ID = 1007
    /** MainActivity's route for the «شغّل سبّاق» action; the app in front may start the foreground service. */
    const val ROUTE_START = "start_monitoring"
    /** A one-time secret in the action's intent: MainActivity is exported, so another app could send the route. */
    const val EXTRA_START_TOKEN = "app.sabbaq.extra.START_TOKEN"

    /**
     * True once for the token of a «شغّل سبّاق» now shown, which is spent. A wrong or empty token spends nothing (audit
     * A3-08: any app could send the route and wipe the real one), and each notice has its own token, so the boot
     * notice and the offer reminder no longer overwrite each other.
     */
    @Synchronized fun takeStartToken(token: String?): Boolean {
        if (token.isNullOrEmpty()) return false
        val now = System.currentTimeMillis()
        val live = StartTokens.live(Settings.reminderStartToken, now)
        val hit = live.firstOrNull { java.security.MessageDigest.isEqual(it.first.toByteArray(), token.toByteArray()) } ?: return false
        Settings.reminderStartToken = StartTokens.write(live - hit)
        return true
    }

    /** A new token for a notice's «شغّل سبّاق», kept beside the others still shown (48 h, four at most). */
    @Synchronized fun issueStartToken(): String {
        val now = System.currentTimeMillis()
        val token = java.util.UUID.randomUUID().toString()
        Settings.reminderStartToken = StartTokens.write((StartTokens.live(Settings.reminderStartToken, now) + (token to now + StartTokens.TTL_MS)).takeLast(4))
        return token
    }
    private val ACCEPT_WORDS = listOf("\u0642\u0628\u0648\u0644", "accept")
    @Volatile private var shownSinceStop = false
    @Volatile private var lastAtMs = 0L

    /** Monitoring runs again: the next stop may remind once more. */
    fun monitoringRunning() { shownSinceStop = false }

    /**
     * A ride-app event blocked because monitoring is off. The offer is looked for in the event's source, then in the
     * ride app's window ([window]): a source that is a leaf outside the card missed it.
     */
    fun onBlockedEvent(context: Context, source: AccessibilityNodeInfo?, window: () -> AccessibilityNodeInfo? = { null }) {
        val now = SystemClock.elapsedRealtime()
        if (!PausedReminderPolicy.due(shownSinceStop, lastAtMs, now, Settings.subscriptionEndsAtMs, System.currentTimeMillis(), Settings.a11yDisclosureAccepted)) return
        val words = extraWords()
        if (!(source != null && hasAcceptWord(source, 0, words)) && !(runCatching(window).getOrNull()?.let { hasAcceptWord(it, 0, words) } ?: false)) return
        shownSinceStop = true
        lastAtMs = now
        TelemetryRepository.trace(TelemetryStage.PAUSED, "paused_offer_reminder")
        val ar = LocaleManager.isArabic()
        val title = if (ar) "وصلك عرض وسبّاق متوقف" else "An offer arrived and Sabbaq is stopped"
        val text = if (ar) "المتابعة متوقفة فلن يقبل سبّاق أي طلب. اضغط لفتح سبّاق وتشغيل المتابعة."
            else "Monitoring is off, so Sabbaq will not accept any order. Tap to open Sabbaq and start monitoring."
        KeeperService.createChannels(context)
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val start = PendingIntent.getActivity(context, NOTIFICATION_ID + 1,
            Intent(context, MainActivity::class.java).setAction("app.sabbaq.action.START_MONITORING")
                .putExtra(app.sabbaq.fleet.FloatingBubble.EXTRA_ROUTE, ROUTE_START)
                .putExtra(EXTRA_START_TOKEN, issueStartToken())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, KeeperService.ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
            .setColor(NotificationAccent.NAVY)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, if (ar) "شغّل سبّاق" else "Start Sabbaq", start)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification) }
    }

    /** The accept words the policy adds for each ride app («jeeny.accept», «bolt.accept_words», «petra.accept_words»). */
    private fun extraWords(): List<String> = runCatching {
        val policy = app.sabbaq.fleet.EnginePolicyRepository.policy()
        (policy.list("jeeny.accept") + policy.list("bolt.accept_words") + policy.list("petra.accept_words"))
            .map { it.lowercase().trim() }.filter { it.isNotEmpty() }.distinct()
    }.getOrDefault(emptyList())

    /** An accept control within depth 4, 8 children per node: an offer card, not a map or menu. */
    private fun hasAcceptWord(node: AccessibilityNodeInfo, depth: Int, extra: List<String>,
                              budget: IntArray = intArrayOf(app.sabbaq.service.engine.EngineHost.QUICK_SCAN_NODES)): Boolean {
        // A node budget beside the depth (audit 02 M-04): 4 levels of 8 children were up to 4,681 nodes.
        if (depth > 4 || budget[0]-- <= 0) return false
        val label = runCatching { (node.text?.toString() ?: node.contentDescription?.toString() ?: "").lowercase() }.getOrDefault("")
        if (ReminderWords.isAccept(label, ACCEPT_WORDS, extra)) return true
        for (i in 0 until minOf(runCatching { node.childCount }.getOrDefault(0), 8)) {
            if (budget[0] <= 0) return false
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (hasAcceptWord(child, depth + 1, extra, budget)) return true
        }
        return false
    }
}

/**
 * The reminder's accept words: the built-in «قبول»/«accept» inside any label (as before), and every accept word the
 * policy lists for a ride app as a whole word, since those lists hold short words that sit inside other labels.
 */
internal object ReminderWords {
    fun isAccept(label: String, builtIn: List<String>, policy: List<String>): Boolean {
        if (label.isBlank()) return false
        val l = label.lowercase()
        if (builtIn.any { it in l }) return true
        val spaced = " " + l.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").replace(SPACES, " ").trim() + " "
        return policy.any { w ->
            val word = w.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").replace(SPACES, " ").trim()
            word.isNotEmpty() && " $word " in spaced
        }
    }
}

/** Compiled once, not on every call (Gemini 279 #68). */
private val SPACES = Regex(" +")
