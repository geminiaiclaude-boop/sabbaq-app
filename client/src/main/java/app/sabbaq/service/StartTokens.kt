package app.sabbaq.service

/** The stored «شغّل سبّاق» tokens: «token@expiresAtMs» joined by commas (PausedOfferReminder, audit A3-08). */
internal object StartTokens {
    const val TTL_MS = 48L * 60 * 60 * 1000

    /** The tokens not yet expired; a value from before (one bare token) counts as one fresh token. */
    fun live(stored: String, nowMs: Long): List<Pair<String, Long>> = stored.split(',').mapNotNull { part ->
        val t = part.trim()
        if (t.isEmpty()) return@mapNotNull null
        val at = t.lastIndexOf('@')
        if (at < 0) return@mapNotNull t to nowMs + TTL_MS
        val exp = t.substring(at + 1).toLongOrNull() ?: return@mapNotNull null
        (t.substring(0, at) to exp).takeIf { exp > nowMs && it.first.isNotEmpty() }
    }

    fun write(tokens: List<Pair<String, Long>>): String = tokens.joinToString(",") { "${it.first}@${it.second}" }
}
