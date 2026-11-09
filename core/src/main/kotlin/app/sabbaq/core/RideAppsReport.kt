package app.sabbaq.core

/**
 * Which supported ride apps a phone has (owner, 2026-11-09: «which side to focus on»), sent every 6 hours as
 * `DEVICE_INFO ride_apps` with a detail such as `j=1:24.1.0,b=0,p=2`: 1 readable by Sabbaq (with its version),
 * 2 installed where Sabbaq cannot read it (another profile, an unlisted package), 0 not installed.
 * Package names and other apps never leave the phone.
 */
object RideAppsReport {
    val PROVIDERS = listOf("jeeny" to "j", "bolt" to "b", "petra" to "p")
    private val VERSION = Regex("[^a-z0-9.]")

    fun detail(readable: Set<String>, elsewhere: Set<String>, version: (String) -> String?): String =
        PROVIDERS.joinToString(",") { (provider, key) ->
            when (provider) {
                in readable -> "$key=1" + (version(provider)?.lowercase()?.replace(VERSION, "")?.take(16)?.takeIf { it.isNotEmpty() }?.let { ":$it" } ?: "")
                in elsewhere -> "$key=2"
                else -> "$key=0"
            }
        }
}
