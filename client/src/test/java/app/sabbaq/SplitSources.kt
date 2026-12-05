package app.sabbaq

import java.io.File

/**
 * A source file as one text with the files split out of it (audit 02 I-04, audit 03 I-01, audit 04 7.11): a source test
 * that reads «SettingsScreen.kt» reads what it held before the split, wherever it went.
 */
object SplitSources {
    private val PARTS = mapOf(
        "SettingsScreen.kt" to listOf("DashboardPage.kt", "SettingsPages.kt"),
        "LoginScreen.kt" to listOf("LoginCards.kt"),
        "SubscriptionScreen.kt" to listOf("AccountCards.kt", "SignedInPhones.kt"),
        "SupabaseClient.kt" to listOf("SupabaseWire.kt", "AuthSessionStore.kt", "NetworkInputs.kt", "SupabaseModels.kt", "SupabaseStorage.kt"),
        "EngineHost.kt" to listOf("EngineHostRemote.kt", "HostOrder.kt", "EngineHostAim.kt"),
        "KeeperService.kt" to listOf("KeeperNotifications.kt", "KeeperHealthMonitor.kt"),
    )

    fun read(path: String): String = read(File(path))

    fun read(file: File): String =
        (listOf(file) + PARTS[file.name].orEmpty().map { File(file.parentFile, it) }.filter { it.exists() })
            .joinToString("\n") { it.readText() }
}
