package app.sabbaq.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.sabbaq.ui.admin.HomeTarget

/**
 * The page a tapped notification opens (audit 18 M4, §8.5; owner 2026-12-03: «الإشعارات تفتح مكان البطاقة مباشرة»): the
 * server names it on each notice (0208, AdminAlerts.destination): a repair request opens the self-repair card, a guard
 * notice the remote engine, a stopped job the server's card, a transfer the requests, a support alert the conversations,
 * a stopped driver the drivers' journey. A notice of no place opens the notices page.
 */
internal object AdminDeepLink {
    const val EXTRA_TARGET = "app.sabbaq.admin.extra.TARGET"
    const val EXTRA_NOTICE_ID = "app.sabbaq.admin.extra.NOTICE_ID"

    /** The page waiting for the panel to open (and unlock). */
    var pending by mutableStateOf<HomeTarget?>(null)

    /** The notices page is open (the shell's bell, a tapped notice of no place). */
    var alertsOpen by mutableStateOf(false)

    /** The unread count on the bell, from the panel's poll and the page itself. */
    var unread by mutableIntStateOf(0)

    /** A tapped phone notice, marked read once the session is back. */
    var pendingRead by mutableStateOf<String?>(null)

    /** The page a notice's title names, for a server before 0208 (no target): the server's own rule, the same words. */
    fun targetOf(title: String): String? = when {
        title.contains("وكيل") -> "agents"
        title.contains("تحويل") -> "payments"
        title.contains("رسالة دعم") -> "support"
        title.contains("سائق سبّاق عنده متوقف") -> "drivers"
        title.contains("مهمة مجدولة") || title.contains("قاعدة البيانات") || title.contains("دوال الخادم") || title.contains("إشعارات فورية") -> "system"
        title.contains("إصلاح") || title.contains("ملف الشاشة") || title.contains("ملف شاشة") || title.contains("يعالج نسخة")
            || title.contains("إشعارات عروض") || title.contains("القبول من إشعار") -> "autoheal"
        title.contains("سياسة") || title.contains("ضبط تلقائي") || title.contains("المحرك") -> "engine"
        else -> null
    }

    /** The panel's place for a destination; null for none (the notices page then). */
    fun targetFor(destination: String?): HomeTarget? = when (destination) {
        "autoheal" -> HomeTarget.StatsCard(STATS_AUTOHEAL)
        "system" -> HomeTarget.StatsCard(STATS_SERVER)
        "engine" -> HomeTarget.Engine
        "payments" -> HomeTarget.PaymentRequests
        "agents" -> HomeTarget.Agents
        "support" -> HomeTarget.Support
        "drivers" -> HomeTarget.StuckDrivers
        // The words of builds before 0208, kept for a notice raised by one.
        "releases" -> HomeTarget.Releases
        else -> null
    }

    /** A tapped notice: its place once the panel is open, else the notices page. */
    fun open(destination: String?) {
        val target = targetFor(destination)
        if (target != null) pending = target else alertsOpen = true
    }

    /** The statistics cards a notice opens (their LazyColumn keys in AdminStatsSection). */
    const val STATS_AUTOHEAL = "autoheal"
    const val STATS_SERVER = "server"
}
