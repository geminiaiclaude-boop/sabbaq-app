package app.sabbaq.celebrate

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.sabbaq.network.SubscriptionSnapshot
import app.sabbaq.service.KeeperService
import app.sabbaq.ui.CelebrationCopy
import app.sabbaq.ui.MainActivity
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * The celebration layer (owner, 2026-11-03): every gain — a trial, a subscription, an upgrade, an
 * extension, access back, the first accept, accept milestones — is celebrated once, in its place
 * and at its time.
 *
 * Where and when: with Sabbaq on screen the ceremony plays at once (full screen for the big
 * moments, a banner for the small ones). When the gain arrives with Sabbaq in the background —
 * the administration approved a transfer, a referral paid, an accept while the driver is in the
 * ride app — the ceremony waits for the next time Sabbaq opens; a driver taking a ride is never
 * interrupted. Accepts also leave a quiet notification (access gains already have the server's).
 */
object CelebrationCenter {
    private const val PREFS = "sabbaq_celebrations"
    private const val KEY_MARK = "mark_v1"
    private const val KEY_PREVIOUS = "previous_mark_v1"
    private const val KEY_SHOWN = "shown_v1"
    private const val KEY_PENDING = "pending_v1"
    private const val KEY_ACCEPTS = "accepts_v1"
    private const val KEY_ACCOUNT = "account_v1"
    private const val NOTIFICATION_ID = 1006
    private const val MAX_SHOWN = 60

    @Volatile private var appContext: Context? = null
    @Volatile private var foreground = false
    private val state = MutableStateFlow<CelebrationMoment?>(null)
    private val lock = Any()

    /** The celebration on screen now, if any. */
    val current: StateFlow<CelebrationMoment?> = state.asStateFlow()

    fun init(context: Context) { appContext = context.applicationContext }

    /** Sabbaq came to the screen: a celebration that waited plays now. */
    fun onForeground() {
        foreground = true
        val account = app.sabbaq.network.SupabaseClient.accountKey()
        synchronized(lock) {
            // A celebration of the account that signed out is not shown to the next (audit A4-07).
            if (account != null && prefs()?.getString(KEY_ACCOUNT, null).let { it != null && it != account }) { forAccount(account); state.value = null }
        }
        if (account == null) return
        // Taken and shown under the lock deliver() holds (audit 03 M-05): shown after it, a celebration the service had
        // just put on screen was replaced, and recorded as shown it never came back.
        synchronized(lock) {
            if (state.value != null) return
            val pending = pending()
            val next = pending.firstOrNull() ?: return
            savePending(pending.drop(1))
            state.value = next
        }
        runCatching { appContext?.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    fun onBackground() { foreground = false }

    /** Signed out (audit 03 M-05): nothing of that account's is celebrated on the sign-in screen or for the next one. */
    fun signedOut() {
        state.value = null
        runCatching { prefs()?.edit()?.remove(KEY_PENDING)?.apply() }
    }

    /** The driver closed the celebration; the next waiting one (if any) follows. */
    fun dismiss() {
        state.value = null
        if (foreground) onForeground()
    }

    /**
     * Every licence answer passes here (SupabaseClient). The first answer on a phone only records
     * the access as it is: a reinstall or a new sign-in is not a gain.
     */
    fun observe(snapshot: SubscriptionSnapshot, nowMs: Long = System.currentTimeMillis()) {
        val moment = synchronized(lock) {
            forAccount(app.sabbaq.network.SupabaseClient.accountKey())
            snapshot.confirmedAccepts?.let { server ->
                prefs()?.let { p ->
                    val local = p.getInt(KEY_ACCEPTS, 0)
                    val seeded = CelebrationRules.seededCount(local, server)
                    if (seeded != local) p.edit().putInt(KEY_ACCEPTS, seeded).apply()
                }
            }
            val before = mark(KEY_MARK)
            val after = CelebrationRules.mark(snapshot, nowMs, before)
            if (before == after) return
            save(KEY_PREVIOUS, before ?: AccessMark.NONE)
            save(KEY_MARK, after)
            before?.let { CelebrationRules.detect(it, after) }
        } ?: return
        deliver(moment)
    }

    /**
     * Access was just granted on this screen (trial started, code redeemed, payment shown as
     * approved): compared with the access before the latest answer, so the gain is celebrated
     * even on a new phone, and only once with [observe].
     */
    fun accessGranted(snapshot: SubscriptionSnapshot?, nowMs: Long = System.currentTimeMillis()) {
        snapshot ?: return
        observe(snapshot, nowMs)
        val moment = synchronized(lock) {
            val before = mark(KEY_PREVIOUS) ?: AccessMark.NONE
            CelebrationRules.detect(before, CelebrationRules.mark(snapshot, nowMs, before))
        } ?: return
        deliver(moment)
    }

    /** A confirmed accept (SabbaqA11yService): the first, and each milestone, is celebrated. */
    fun acceptConfirmed(tapMs: Long? = null) {
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return
        val count = synchronized(lock) {
            forAccount(app.sabbaq.network.SupabaseClient.accountKey())
            (prefs.getInt(KEY_ACCEPTS, 0) + 1).also { prefs.edit().putInt(KEY_ACCEPTS, it).apply() }
        }
        CelebrationRules.accepts(count, tapMs)?.let(::deliver)
    }

    private fun deliver(moment: CelebrationMoment) {
        synchronized(lock) {
            val shown = shown()
            if (moment.key in shown) return
            saveShown((shown + moment.key).takeLast(MAX_SHOWN))
            if (foreground && state.value == null) { state.value = moment; return }
            savePending((pending() + moment).takeLast(5))
        }
        // A gain of access already arrives with the administration's own notification (0029, 0030);
        // only accepts, which nothing else announces, get one here.
        if (!foreground && (moment.occasion == Occasion.FIRST_ACCEPT || moment.occasion == Occasion.ACCEPT_MILESTONE)) notify(moment)
    }

    /** An accept celebrated in the background: one quiet notification; tapping it opens Sabbaq and the ceremony. */
    private fun notify(moment: CelebrationMoment) {
        val ctx = appContext ?: return
        runCatching {
            KeeperService.createChannels(ctx)
            val open = PendingIntent.getActivity(ctx, NOTIFICATION_ID,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(ctx, KeeperService.ALERT_CHANNEL_ID)
                .setSmallIcon(app.sabbaq.R.drawable.ic_stat_sabbaq)
                .setColor(0xFFF2C14E.toInt())
                .setContentTitle(CelebrationCopy.notificationTitle(moment))
                .setContentText(CelebrationCopy.notificationText(moment))
                .setStyle(NotificationCompat.BigTextStyle().bigText(CelebrationCopy.notificationText(moment)))
                .setAutoCancel(true)
                // The driver is usually driving: no sound, no pop-up over the ride app.
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(open)
                .build()
            ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, n)
        }
    }

    // ---- storage

    /**
     * Everything recorded belongs to one account, kept by its one-way key (SupabaseClient.accountKey), never its id
     * (audit A4-07): another account signing in starts afresh.
     */
    private fun forAccount(account: String?) {
        val p = prefs() ?: return
        if (account == null || p.getString(KEY_ACCOUNT, null) == account) return
        p.edit().clear().putString(KEY_ACCOUNT, account).apply()
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun mark(key: String): AccessMark? = prefs()?.getString(key, null)?.let { text ->
        runCatching {
            val o = Json.parseToJsonElement(text) as JsonObject
            AccessMark((o["s"] as JsonPrimitive).content, (o["p"] as? JsonPrimitive)?.longOrNull, (o["t"] as? JsonPrimitive)?.longOrNull,
                (o["ep"] as? JsonPrimitive)?.content == "true", (o["et"] as? JsonPrimitive)?.content == "true")
        }.getOrNull()
    }

    private fun save(key: String, m: AccessMark) {
        prefs()?.edit()?.putString(key, buildJsonObject {
            put("s", m.state); m.proUntilMs?.let { put("p", it) }; m.trialUntilMs?.let { put("t", it) }
            put("ep", m.everPaid); put("et", m.everTrial)
        }.toString())?.apply()
    }

    private fun shown(): List<String> = prefs()?.getString(KEY_SHOWN, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    private fun saveShown(keys: List<String>) { prefs()?.edit()?.putString(KEY_SHOWN, keys.joinToString("\n"))?.apply() }

    private fun pending(): List<CelebrationMoment> = prefs()?.getString(KEY_PENDING, null)?.let { text ->
        runCatching {
            (Json.parseToJsonElement(text) as JsonArray).mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val occasion = (o["o"] as? JsonPrimitive)?.contentOrNull?.let { n -> Occasion.entries.firstOrNull { it.name == n } } ?: return@mapNotNull null
                CelebrationMoment(occasion, (o["u"] as? JsonPrimitive)?.longOrNull?.let(Instant::ofEpochMilli),
                    (o["d"] as? JsonPrimitive)?.intOrNull, (o["c"] as? JsonPrimitive)?.intOrNull, (o["t"] as? JsonPrimitive)?.longOrNull)
            }
        }.getOrNull()
    }.orEmpty()

    private fun savePending(list: List<CelebrationMoment>) {
        prefs()?.edit()?.putString(KEY_PENDING, buildJsonArray {
            list.forEach { m ->
                add(buildJsonObject {
                    put("o", m.occasion.name); m.until?.let { put("u", it.toEpochMilli()) }
                    m.addedDays?.let { put("d", it) }; m.count?.let { put("c", it) }; m.tapMs?.let { put("t", it) }
                })
            }
        }.toString())?.apply()
    }
}
