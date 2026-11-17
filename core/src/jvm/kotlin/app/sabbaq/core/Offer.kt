package app.sabbaq.core

import java.math.BigDecimal

data class Offer(
    val profileId: String,
    val fare: BigDecimal?,
    val currency: String?,
    val pickupKm: BigDecimal?,
    val tripKm: BigDecimal?,
    val pickupMinutes: Int?,
    val tripMinutes: Int?,
    val addresses: List<String>,
    val texts: List<String>,
) {
    /** Parser-provided address lines contain pickup and destination when both are visible. */
    val destinationAvailable: Boolean get() = addresses.size >= 2

    /**
     * Identity that survives countdown timers ticking on screen, so one offer
     * is clicked once however many frames it is seen in.
     */
    val fingerprint: String
        get() = buildString {
            appendFingerprintPart(profileId)
            appendFingerprintPart(fare?.stripTrailingZeros()?.toPlainString())
            appendFingerprintPart(tripKm?.stripTrailingZeros()?.toPlainString())
            appendFingerprintPart(pickupKm?.stripTrailingZeros()?.toPlainString())
            append(addresses.size).append(':')
            addresses.forEach { appendFingerprintPart(it) }
        }

    private fun StringBuilder.appendFingerprintPart(value: String?) {
        if (value == null) {
            append("-1:")
        } else {
            append(value.length).append(':').append(value)
        }
    }
}
