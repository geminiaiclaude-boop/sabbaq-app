package app.sabbaq.service

import android.view.accessibility.AccessibilityEvent

/**
 * قرارات حارسة لا تعتمد على حالة واجهة المستخدم. أي مدخل غير مكتمل أو غير
 * متوقع يرفض بدلًا من تنفيذ إيماءة أو إبقاء خدمة أمامية غير مرئية للمستخدم.
 */
internal object ServicesSafetyPolicy {
    private const val CONTENT_CHANGE_MIN_INTERVAL_MS = 25L

    fun canProcessOffers(
        isExplicitlyEnabled: Boolean,
        hasDisclosureConsent: Boolean,
        hasValidLicense: Boolean,
    ): Boolean = isExplicitlyEnabled && hasDisclosureConsent && hasValidLicense

    fun isRelevantAccessibilityEvent(eventType: Int): Boolean =
        eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    fun shouldParse(eventType: Int, nowMs: Long, lastParseMs: Long?): Boolean {
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return true
        if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return false
        if (lastParseMs == null || nowMs < lastParseMs) return true
        return nowMs - lastParseMs >= CONTENT_CHANGE_MIN_INTERVAL_MS
    }

    fun isSupportedPackage(packageName: CharSequence?, supportedPackages: Set<String>): Boolean =
        packageName?.toString()?.let(supportedPackages::contains) == true

    /**
     * The keeper runs whenever monitoring is explicitly on. Without the notification permission (Android 13+) the
     * foreground service still runs and still protects monitoring from being killed; Android lists it in the running
     * apps, only its notification is hidden (owner, 2026-11-12: refusing the start left a driver stopped for a day).
     */
    fun canRunForegroundService(isExplicitlyEnabled: Boolean): Boolean = isExplicitlyEnabled
}
