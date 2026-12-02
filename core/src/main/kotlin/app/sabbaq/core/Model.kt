package app.sabbaq.core

import kotlinx.serialization.Serializable

@Serializable
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = ((left.toLong() + right.toLong()) / 2L).toInt()
    val centerY: Int get() = ((top.toLong() + bottom.toLong()) / 2L).toInt()
    val isEmpty: Boolean get() = right <= left || bottom <= top

    companion object {
        val EMPTY = Bounds(0, 0, 0, 0)
    }
}

/**
 * Describes how to read one ride-hailing app. Profiles ship inside the APK and
 * are replaced by newer versions from the server, so a changed ride-app layout
 * is fixed without a store release.
 */
@Serializable
data class RideProfile(
    val id: String,
    val name: String,
    val packages: List<String>,
    val acceptLabels: List<String>,
    val acceptViewIds: List<String> = emptyList(),
    val confirmLabels: List<String> = emptyList(),
    /**
     * Cues that also appear on offer cards (a decline/cancel button, "navigate", the pickup
     * location line). They confirm an accepted ride only once no accept control is visible;
     * as strong cues they used to mark real offers as active rides and suppress them.
     */
    val weakConfirmLabels: List<String> = emptyList(),
    val currencyTokens: List<String>,
    // Units, orders and cues the readers never read are gone (audit 01 D-5); a stored or served profile that still
    // names them is read as before (Profiles.json ignores unknown keys).
    val version: Int = 1,
    val enabled: Boolean = true,
)


