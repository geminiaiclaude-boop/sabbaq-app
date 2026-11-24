package app.sabbaq.admin

/**
 * The heartbeat's flags (`DeviceHealth.flags()`) as the driver page draws them: which way each one is good. Most are
 * good when on; background restriction, power saving, a ride app in another profile and an unlisted ride-app package
 * are problems when on (review admin #16: those four and «dis», «ses» were not drawn at all).
 */
object HeartbeatFlags {
    /** Every key the phone sends, in the order the page lists them. */
    val KEYS = listOf("a11y", "svc", "act", "dis", "ses", "lic", "tgt", "net", "bat", "ntf", "bg", "pwr", "oth", "unk")

    private val BAD_WHEN_ON = setOf("bg", "pwr", "oth", "unk")

    /** Whether [key] at [on] is the healthy state. */
    fun good(key: String, on: Boolean): Boolean = if (key in BAD_WHEN_ON) !on else on

    /** The flags in page order: the known keys first, then any key a newer phone sends, raw. */
    fun ordered(flags: Map<String, Boolean>): List<Pair<String, Boolean>> =
        KEYS.mapNotNull { k -> flags[k]?.let { k to it } } + flags.filterKeys { it !in KEYS }.toList()
}
