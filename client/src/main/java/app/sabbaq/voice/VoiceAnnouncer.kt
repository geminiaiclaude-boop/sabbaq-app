package app.sabbaq.voice

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import app.sabbaq.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Spoken alerts in the app's language (VoiceLines follow LocaleManager). A short tone marks the kind of alert, then
 * the phone's text-to-speech says the sentence while other audio (navigation, music) is ducked, not stopped. It never
 * talks over a call, stays quiet in silent / do-not-disturb mode unless the driver allowed it, and does not repeat
 * itself. Without a voice for the language it plays the tone only and never reads a sentence with a foreign voice:
 * an English app used to look for an Arabic voice only and fall silent on a phone with English speech alone. The voice
 * follows a language switch at the next sentence. The engine is started on demand and released when idle.
 * All state lives on the main thread; [announce] may be called from any thread.
 */
object VoiceAnnouncer {
    /** NoArabicVoice: the app is in Arabic and the phone has no Arabic voice; NoVoiceForLanguage: the same in English. */
    enum class Readiness { Unknown, Preparing, Ready, NoArabicVoice, NoVoiceForLanguage, Unavailable }

    private val readinessState = MutableStateFlow(Readiness.Unknown)
    val readiness: StateFlow<Readiness> = readinessState.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private val gate = VoiceGate { SystemClock.elapsedRealtime() }
    private var appContext: Context? = null
    private var engine: TextToSpeech? = null
    private var engineReady = false
    /** The language the engine's voice was set for (true = Arabic); null before it is set. */
    private var engineArabic: Boolean? = null
    /** Sentences said while the voice starts: a few, and only fresh ones (audit A3-11). */
    private val waiting = ArrayList<Triple<String, Float, Long>>()
    private val speaking = HashSet<String>()
    private val cutoffs = HashMap<String, Runnable>()
    /**
     * The language (Arabic or not) found with no voice on this phone: sentences in it start no engine until the settings
     * screen asks again ([probe], [test]) or the language changes (audit M-14: every sentence bound the system's speech
     * service again only to find the same voice missing; the tone still plays).
     */
    private var voiceMissingFor: Boolean? = null
    private var nextId = 0L
    private var focus: AudioFocusRequest? = null
    private val releaseWhenIdle = Runnable { releaseEngine() }

    private val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** Speaks [text] if the driver's choices and the phone's state allow it. */
    fun announce(kind: VoiceKind, text: String) {
        main.post { spoken { speak(kind, text, test = false) } }
    }

    /** The «جرّب الصوت» button: ignores the repeat window and silent mode, never a call. */
    fun test() {
        main.post { spoken { speak(VoiceKind.Status, VoiceLines.TEST, test = true) } }
    }

    /**
     * The system's speech service answers over IPC and throws when its engine died (audit H-07): on the main thread the
     * throw ended Sabbaq's process, the accessibility service and the keeper with it. A failed sentence drops the engine,
     * and the next sentence starts a new one.
     */
    private inline fun spoken(block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.w(TAG, "text-to-speech failed", e)
            speaking.clear()
            cutoffs.values.forEach(main::removeCallbacks)
            cutoffs.clear()
            waiting.clear()
            abandonFocus()
            runCatching { engine?.shutdown() }
            engine = null
            engineReady = false
            readinessState.value = Readiness.Unavailable
        }
    }

    /** Starts the engine without speaking, so settings can show whether an Arabic voice exists. */
    fun probe() {
        main.post { spoken {
            voiceMissingFor = null
            if (engine == null) {
                startEngine()
                scheduleRelease()
            } else if (engineReady && engineArabic != app.sabbaq.LocaleManager.isArabic()) {
                // The settings screen asks after a language switch: say now whether that language has a voice.
                engine?.let { selectLanguage(it) }
            }
        } }
    }

    private fun speak(kind: VoiceKind, text: String, test: Boolean) {
        val context = appContext ?: return
        val prefs = Settings.voicePreferences
        val phone = phoneState(context)
        val allowed = if (test) !phone.inCall else gate.shouldSpeak(kind, text, prefs, phone)
        if (!allowed) return
        playTone(kind, prefs.volume)
        if (engineReady && engineArabic != app.sabbaq.LocaleManager.isArabic()) {
            // The driver switched the app's language since the voice was set: follow it before speaking.
            val tts = engine
            if (tts == null || !selectLanguage(tts)) return
        }
        if (!test && !engineReady && voiceMissingFor == app.sabbaq.LocaleManager.isArabic()) return
        if (engineReady) say(text, prefs.volume) else {
            waiting += Triple(text, prefs.volume, SystemClock.elapsedRealtime())
            while (waiting.size > MAX_WAITING) waiting.removeAt(0)
            if (engine == null) startEngine()
        }
    }

    private fun startEngine() {
        val context = appContext ?: return
        main.removeCallbacks(releaseWhenIdle)
        readinessState.value = Readiness.Preparing
        engine = try {
            TextToSpeech(context) { status -> main.post { spoken { onEngineStarted(status) } } }
        } catch (e: RuntimeException) {
            Log.w(TAG, "text-to-speech unavailable", e)
            readinessState.value = Readiness.Unavailable
            waiting.clear()
            null
        }
    }

    private fun onEngineStarted(status: Int) {
        val tts = engine ?: return
        if (status != TextToSpeech.SUCCESS) {
            readinessState.value = Readiness.Unavailable
            waiting.clear()
            releaseEngine()
            return
        }
        if (!selectLanguage(tts)) {
            waiting.clear()
            scheduleRelease()
            return
        }
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            // The longest time of a sentence counts from when it starts, not from when it was queued (audit M-14: a second
            // sentence queued behind a long one was cut while speaking, and the navigation voice came back over it).
            override fun onStart(utteranceId: String?) { main.post { spoken { utteranceId?.let { armCutoff(it, UTTERANCE_MAX_MS) } } } }
            override fun onDone(utteranceId: String?) { main.post { finished(utteranceId) } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { main.post { finished(utteranceId) } }
            override fun onError(utteranceId: String?, errorCode: Int) { main.post { finished(utteranceId) } }
            // Cut by another sentence or the engine stopping: the sentence is over too (audit A3-11).
            override fun onStop(utteranceId: String?, interrupted: Boolean) { main.post { finished(utteranceId) } }
        })
        engineReady = true
        readinessState.value = Readiness.Ready
        // A sentence from before the voice was ready is said only while it is still news.
        val now = SystemClock.elapsedRealtime()
        val queued = waiting.filter { now - it.third <= WAITING_TTL_MS }
        waiting.clear()
        if (queued.isEmpty()) scheduleRelease() else queued.forEach { (text, volume, _) -> say(text, volume) }
    }

    /**
     * Sets the voice for the app's language now; false (and the readiness saying which voice is missing) when the
     * phone has none: the tone already played, and reading a sentence with a foreign voice would be noise.
     */
    private fun selectLanguage(tts: TextToSpeech): Boolean {
        val arabic = app.sabbaq.LocaleManager.isArabic()
        val locale = VoiceRules.localesFor(arabic).firstOrNull { candidate ->
            runCatching { tts.isLanguageAvailable(candidate) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
        }
        if (locale == null || runCatching { tts.setLanguage(locale) }.getOrDefault(TextToSpeech.ERROR) < TextToSpeech.LANG_AVAILABLE) {
            readinessState.value = if (arabic) Readiness.NoArabicVoice else Readiness.NoVoiceForLanguage
            engineArabic = null
            voiceMissingFor = arabic
            return false
        }
        voiceMissingFor = null
        engineArabic = arabic
        if (engineReady) readinessState.value = Readiness.Ready
        return true
    }

    private fun say(text: String, volume: Float) {
        val tts = engine ?: return
        main.removeCallbacks(releaseWhenIdle)
        requestFocus()
        val id = "sabbaq-${nextId++}"
        speaking += id
        // An engine that never answers for a sentence would hold the focus (the navigation voice ducked) and the engine
        // for ever: the sentence ends here after its longest time (audit A3-11).
        // Until it starts, the sentences queued before it may each take their longest time.
        armCutoff(id, UTTERANCE_MAX_MS * speaking.size)
        // A short pause lets the tone finish before the voice starts.
        tts.playSilentUtterance(TONE_MILLIS + 120L, TextToSpeech.QUEUE_ADD, null)
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, VoiceRules.clampVolume(volume)) }
        if (tts.speak(text, TextToSpeech.QUEUE_ADD, params, id) == TextToSpeech.ERROR) finished(id)
    }

    /** Sentence [id] ends here after [ms] if the engine never said it ended (main thread). */
    private fun armCutoff(id: String, ms: Long) {
        if (id !in speaking) return
        cutoffs.remove(id)?.let(main::removeCallbacks)
        val r = Runnable { spoken { cutoffs.remove(id); if (id in speaking) finished(id) } }
        cutoffs[id] = r
        main.postDelayed(r, ms)
    }

    private fun finished(id: String?) {
        if (id != null) { speaking -= id; cutoffs.remove(id)?.let(main::removeCallbacks) }
        if (speaking.isEmpty()) {
            abandonFocus()
            scheduleRelease()
        }
    }

    private fun scheduleRelease() {
        main.removeCallbacks(releaseWhenIdle)
        main.postDelayed(releaseWhenIdle, IDLE_RELEASE_MILLIS)
    }

    private fun releaseEngine() {
        if (speaking.isNotEmpty()) return
        waiting.clear()
        runCatching { engine?.shutdown() }
        engine = null
        engineReady = false
        engineArabic = null
        abandonFocus()
    }

    private fun requestFocus() {
        if (focus != null) return
        val audio = appContext?.getSystemService(AudioManager::class.java) ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        // Speak even if focus is refused: an alert about monitoring must not be lost.
        runCatching { audio.requestAudioFocus(request) }
        focus = request
    }

    private fun abandonFocus() {
        val request = focus ?: return
        focus = null
        runCatching { appContext?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(request) }
    }

    private var toneGenerator: ToneGenerator? = null

    private fun playTone(kind: VoiceKind, volume: Float) {
        val tone = when (kind) {
            VoiceKind.Status -> ToneGenerator.TONE_PROP_ACK
            VoiceKind.Problem -> ToneGenerator.TONE_PROP_NACK
            VoiceKind.Connection, VoiceKind.Subscription -> ToneGenerator.TONE_PROP_BEEP2
            VoiceKind.Offer -> ToneGenerator.TONE_PROP_PROMPT
        }
        // One native tone player at a time: the previous one is released before a new one exists.
        toneGenerator?.let { old -> runCatching { old.release() } }
        toneGenerator = null
        val generator = runCatching {
            ToneGenerator(AudioManager.STREAM_MUSIC, (VoiceRules.clampVolume(volume) * 80).toInt())
        }.getOrNull() ?: return
        toneGenerator = generator
        runCatching { generator.startTone(tone, TONE_MILLIS) }
        main.postDelayed({
            if (toneGenerator === generator) { runCatching { generator.release() }; toneGenerator = null }
        }, TONE_MILLIS + 400L)
    }

    private fun phoneState(context: Context): PhoneAudioState {
        val audio = context.getSystemService(AudioManager::class.java)
        val mode = audio?.mode ?: AudioManager.MODE_NORMAL
        val inCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        val ringerQuiet = audio != null && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
        val doNotDisturb = runCatching {
            val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            filter != null && filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }.getOrDefault(false)
        return PhoneAudioState(inCall = inCall, ringerSilent = ringerQuiet || doNotDisturb)
    }

    private const val TAG = "VoiceAnnouncer"
    private const val TONE_MILLIS = 180
    private const val MAX_WAITING = 3
    private const val WAITING_TTL_MS = 10_000L
    private const val UTTERANCE_MAX_MS = 20_000L
    private const val IDLE_RELEASE_MILLIS = 90_000L
}
