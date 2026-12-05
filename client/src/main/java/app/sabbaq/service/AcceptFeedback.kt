package app.sabbaq.service

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * The accept tone and buzz, shared by both accept paths: the window engine (EngineHost) and the notification accept
 * (NotificationAccepts). The notification path played them through the accessibility service, so with accessibility
 * off (the case it exists for) a confirmed accept gave no tone or vibration. Main thread.
 */
object AcceptFeedback {
    /** The reference engine's accept tone id (A11y 1103: startTone(86, 800)). */
    const val ACCEPT_TONE = 86
    /** With the accept tone (Settings.vibrateOnAccept): off, pulse, pause, pulse (milliseconds). */
    val ACCEPT_VIBRATION = longArrayOf(0L, 140L, 90L, 220L)

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var tone: ToneGenerator? = null
    @Volatile private var appContext: Context? = null

    /** Remembers the application context for a play without one (the notification path). */
    fun attach(context: Context) { appContext = context.applicationContext }

    /** Creates the tone ahead of the first accept, as the reference does when its service connects. */
    fun warmUp() { runCatching { if (tone == null) tone = ToneGenerator(AudioManager.STREAM_ALARM, 100) } }

    /** The reference engine's accept tone (alarm stream raised to max for it, then restored) and the accept buzz. */
    fun play(context: Context? = appContext) {
        val ctx = context ?: return
        AlarmBoost.raise(ctx, "accept")
        runCatching {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_ALARM, 100).also { tone = it }
            t.startTone(ACCEPT_TONE, 800)
        }
        vibrate(ctx)
        main.postDelayed({ AlarmBoost.release(ctx, "accept") }, 1000)
    }

    fun release() {
        runCatching { tone?.release() }
        tone = null
    }

    /**
     * A short buzz the moment the order is accepted, alongside the tone (an improvement over the reference, which
     * only sounds the tone). Off when the driver turned it off; never crashes a confirmation if the phone has no
     * vibrator or denies the effect.
     */
    private fun vibrate(context: Context) {
        if (!app.sabbaq.Settings.vibrateOnAccept) return
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            // As an alarm, like the tone on the alarm stream: Android 13+ would otherwise filter an untagged buzz by
            // the phone's touch-vibration setting, and many drivers turn that off.
            // Two firm pulses: felt in a pocket or a car mount as «accepted», unlike any notification's single buzz.
            @Suppress("DEPRECATION")
            vibrator.vibrate(VibrationEffect.createWaveform(ACCEPT_VIBRATION, -1),
                android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        }
    }
}
