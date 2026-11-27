package app.sabbaq.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.sabbaq.ui.admin.HomeTarget

/**
 * The page a tapped notification opens (audit 18 M4, §8.5): a new transfer request opens the requests, an engine notice
 * the remote engine, a support message the conversations; anything else opens the inbox as before.
 */
internal object AdminDeepLink {
    const val EXTRA_TARGET = "app.sabbaq.admin.extra.TARGET"

    /** The page waiting for the panel to open (and unlock). */
    var pending by mutableStateOf<HomeTarget?>(null)

    /** The page a notice's title names, by its server words; null for the inbox. */
    fun targetOf(title: String): String? = when {
        title.startsWith("طلب تحويل جديد") -> "payments"
        title.contains("سياسة المحرك") || title.contains("إصلاح") || title.contains("المحرك") -> "engine"
        title.contains("رسالة دعم") || title.contains("الدعم") -> "support"
        title.contains("مهمة مجدولة") || title.contains("قاعدة البيانات") || title.contains("دوال الخادم") || title.contains("إشعارات فورية") -> "releases"
        else -> null
    }

    fun open(wire: String?) {
        pending = when (wire) {
            "payments" -> HomeTarget.PaymentRequests
            "engine" -> HomeTarget.Engine
            "support" -> HomeTarget.Support
            "releases" -> HomeTarget.Releases
            else -> null
        }
    }
}
