package app.sabbaq.service

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.sabbaq.core.TelemetryStage
import app.sabbaq.telemetry.TelemetryRepository
import java.math.BigDecimal

/**
 * The offer accepted through its notification's accept action ([SabbaqNotificationService]), from the
 * moment the action is sent to its proof. Sending the action proves nothing (Android may refuse to
 * start Jeeny's activity, the offer may have gone): the accept counts — tone, statistics, «accepted»
 * notification — only once Jeeny shows the trip, by its own «Current Ride» service notification or by
 * its trip screen read by the accessibility pipeline, within [CONFIRM_WINDOW_MS]; otherwise it is
 * reported unconfirmed. Its telemetry carries its own reasons (`notif_*`), apart from the stages the
 * policy guard and the efficiency figures count, so this path never moves the window engine's numbers.
 */
object NotificationAccepts {
    const val CONFIRM_WINDOW_MS = 90_000L
    /** The window pipeline taps nothing this long after a notification accept: the same offer, a second accept. */
    const val WINDOW_TAP_HOLD_MS = 8_000L

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var sentAt = 0L
    @Volatile private var fare: Double? = null
    /** Wall time of the send: a trip notification proves the accept only when posted after it (NotificationProof). */
    @Volatile private var sentWall = 0L
    /** A trip was already showing when the accept went out: neither its notification nor its screen proves this one. */
    @Volatile private var tripBefore = false
    private var timeout: Runnable? = null

    /**
     * The accept action was sent at [nowMs] (elapsed realtime) and [wallMs] for an offer of [price]; [tripShowing]: a
     * Jeeny trip (notification or screen) was already there.
     */
    @Synchronized fun sent(nowMs: Long, price: Double?, wallMs: Long = System.currentTimeMillis(), tripShowing: Boolean = false) {
        sentAt = nowMs
        fare = price
        sentWall = wallMs
        tripBefore = tripShowing
        timeout?.let(main::removeCallbacks)
        val r = Runnable { expire(nowMs) }
        timeout = r
        main.postDelayed(r, CONFIRM_WINDOW_MS)
    }

    /** True while an accept waits for its proof. */
    fun pending(nowMs: Long = SystemClock.elapsedRealtime()): Boolean = sentAt > 0L && nowMs - sentAt in 0..CONFIRM_WINDOW_MS

    /** True shortly after a notification accept, while the window pipeline must not tap the same offer again. */
    fun holdsWindowTaps(nowMs: Long): Boolean = sentAt > 0L && nowMs - sentAt in 0..WINDOW_TAP_HOLD_MS

    /** Jeeny posted a trip notification titled [title] at [postTimeWall]: the proof when it is a new trip (NotificationProof). */
    fun tripNotification(title: String?, postTimeWall: Long, titles: List<String>) {
        // The send's fields read together, as sent() wrote them (audit A3-13: a new time with the last send's trip flag).
        val (wall, before) = synchronized(this) { sentWall to tripBefore }
        if (!pending() || !NotificationProof.byNotification(title, postTimeWall, wall, before, titles)) return
        confirm("current_ride")
    }

    /** [app]'s trip screen was read: the proof when it is Jeeny's and no trip was on screen before the accept. */
    fun tripScreen(app: app.sabbaq.core.engine.RideApp?) {
        val before = synchronized(this) { tripBefore }
        if (!pending() || !NotificationProof.byTripScreen(app, before)) return
        confirm("trip_screen")
    }

    /** Jeeny shows the trip ([how]: "current_ride" or "trip_screen"): the pending accept is confirmed, once. */
    private fun confirm(how: String) {
        val price: Double?
        synchronized(this) {
            if (!pending()) return
            price = fare
            sentAt = 0L
            fare = null
            timeout?.let(main::removeCallbacks)
            timeout = null
        }
        TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_confirmed", detail = "by=$how", provider = "jeeny")
        runCatching { DiagnosisRepository.funnel.confirmed() }
        app.sabbaq.Settings.context?.let { ctx -> runCatching { app.sabbaq.stats.WinLedger.confirmed(ctx, price, null, "jeeny") } }
            ?: runCatching { app.sabbaq.stats.OfferStatsStore.recordWin(price, locked = true, tapMs = null) }
        runCatching { app.sabbaq.celebrate.CelebrationCenter.acceptConfirmed() }
        val amount = price?.let { BigDecimal.valueOf(it) }
        runCatching { app.sabbaq.notifications.NotificationCenter.postAcceptedRide(amount, null, "jeeny") }
        runCatching { app.sabbaq.voice.OfferEvents.accepted(amount, null, "jeeny") }
        // Played here, not through the accessibility service: this path works with accessibility off (AcceptFeedback).
        main.post { AcceptFeedback.play() }
    }

    @Synchronized private fun expire(at: Long) {
        if (sentAt != at) return
        sentAt = 0L
        fare = null
        timeout = null
        TelemetryRepository.trace(TelemetryStage.ACCEPT_LEARNED, "notif_unconfirmed", provider = "jeeny")
    }
}
