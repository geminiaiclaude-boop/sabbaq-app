package app.sabbaq.core.engine

/**
 * What a driver copies and sends to support: enough to diagnose the phone without asking, and nothing about a
 * person or a ride. No name, phone, e-mail, address, fare or condition value goes in.
 */
object SupportReport {
    data class Facts(
        val appVersion: String,
        val device: String,
        val android: String,
        val family: DeviceSetup.Family,
        val account: String?,
        val subscription: String,
        val monitoringWanted: Boolean,
        val accessibilityEnabled: Boolean,
        val serviceRunning: Boolean,
        val batteryUnrestricted: Boolean,
        val notificationsEnabled: Boolean,
        val floatingAllowed: Boolean,
        val pendingSetup: List<String>,
        val targetApps: String,
        val installedRideApps: List<String>,
        val policyVersion: String,
        val anyCondition: Boolean,
        val tripMode: Boolean,
        val autoOpenMaps: Boolean,
        val lastEventAgo: String?,
        val lastOfferAgo: String?,
        val lastClickAgo: String?,
        val lastGateReason: String?,
        val lastMissReason: String?,
        val generatedAt: String,
    )

    /** Only the first 8 characters of the account id: enough for support to find it, useless alone. */
    fun shortAccount(id: String?): String = id?.take(8) ?: "-"

    fun build(f: Facts): String = buildString {
        appendLine("Sabbaq support report")
        appendLine("Time: ${f.generatedAt}")
        appendLine("App: ${f.appVersion}")
        appendLine("Device: ${f.device}")
        appendLine("Android: ${f.android}")
        appendLine("Family: ${f.family.name.lowercase()}")
        appendLine("Account: ${shortAccount(f.account)}")
        appendLine("Subscription: ${f.subscription}")
        appendLine("Monitoring on: ${f.monitoringWanted}")
        appendLine("Accessibility enabled: ${f.accessibilityEnabled}")
        appendLine("Service running: ${f.serviceRunning}")
        appendLine("Battery unrestricted: ${f.batteryUnrestricted}")
        appendLine("Notifications: ${f.notificationsEnabled}")
        appendLine("Floating button allowed: ${f.floatingAllowed}")
        appendLine("Pending setup: ${f.pendingSetup.joinToString(",").ifEmpty { "-" }}")
        appendLine("Target apps: ${f.targetApps}")
        appendLine("Installed ride apps: ${f.installedRideApps.joinToString(",").ifEmpty { "-" }}")
        appendLine("Engine policy: ${f.policyVersion}")
        appendLine("Any condition: ${f.anyCondition}")
        appendLine("Trip mode: ${f.tripMode}")
        appendLine("Open map: ${f.autoOpenMaps}")
        appendLine("Last event: ${f.lastEventAgo ?: "-"}")
        appendLine("Last offer: ${f.lastOfferAgo ?: "-"}")
        appendLine("Last click: ${f.lastClickAgo ?: "-"}")
        appendLine("Last gate: ${f.lastGateReason ?: "-"}")
        append("Last miss: ${f.lastMissReason ?: "-"}")
    }
}
