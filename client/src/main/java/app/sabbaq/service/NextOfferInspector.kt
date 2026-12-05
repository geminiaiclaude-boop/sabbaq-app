package app.sabbaq.service

import app.sabbaq.core.engine.OfferTreeSnapshot
import app.sabbaq.core.engine.ScreenSampler
import app.sabbaq.service.engine.LiveNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * «فحص شاشة العرض التالي» (audit 32-10): armed by the driver for ten minutes, it keeps the next offer's screen once, on
 * the phone, as text the driver reads before copying it to support. The capture runs on its own thread after the offer
 * was handled, so the accept path never waits for it; nothing is sent by Sabbaq.
 */
object NextOfferInspector {
    const val ARMED_MS = 10 * 60_000L
    @Volatile private var armedUntilMs = 0L
    private val _result = MutableStateFlow<String?>(null)
    val result: StateFlow<String?> = _result
    private val _armed = MutableStateFlow(false)
    val armed: StateFlow<Boolean> = _armed

    fun arm(nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        armedUntilMs = nowMs + ARMED_MS
        _result.value = null
        _armed.value = true
    }

    fun disarm() { armedUntilMs = 0L; _armed.value = false }

    fun clear() { _result.value = null }

    /** The offer just read: kept once if armed (an expired arm disarms itself). */
    fun onOffer(root: android.view.accessibility.AccessibilityNodeInfo?, nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        if (armedUntilMs == 0L) return
        if (nowMs > armedUntilMs) { disarm(); return }
        val node = root ?: return
        disarm()
        Thread({
            val text = runCatching {
                val known = ScreenSampler.vocabulary(app.sabbaq.fleet.FleetRepository.lexicon().words +
                    app.sabbaq.fleet.EnginePolicyRepository.policy().samplerWords)
                OfferTreeSnapshot.render(ScreenSampler.capture(LiveNode(node), known, verbatim = true, maxNodes = ScreenSampler.MAX_CAPTURE))
            }.getOrNull()
            _result.value = text ?: ""
        }, "sabbaq-inspect").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}
