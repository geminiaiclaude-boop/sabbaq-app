package app.sabbaq.core.engine

import app.sabbaq.core.SharedLexicon

/**
 * The phone's half of automatic engine learning: when a screen fails to read, re-read it with each
 * shadow word the server proposed, read-only and never tapping, and report the first word that
 * would have made a complete offer (accept control, fare and arrival time). Only the list that
 * matches the miss is tried: time words for "no_minutes", fare words for "no_price", accept words
 * for "no_accept"; at most 10.
 */
object ShadowCheck {
    data class Hit(val version: Int, val category: Char, val index: Int, val falseOffer: Boolean = false) {
        /** Telemetry reason: distinct per word, so the aggregator never merges two words' counts. */
        val reason: String get() = (if (falseOffer) "shadow_fp:" else "shadow_hit:") + "$version:$category$index"
        val detail: String get() = "lv=$version,c=$category,i=$index"
    }

    /**
     * Every shadow word that makes a screen known not to be an offer (a trip, a wallet, a map) read as one (audit 11
     * UPG-04: only the misses were tried, so a word that turns a trip screen into an «offer» was adopted unseen). The
     * server never adopts such a word on its own.
     */
    fun falseOffers(base: EngineConfig, shadow: SharedLexicon, read: (EngineConfig) -> ParsedRide?): List<Hit> {
        if (shadow.version <= 0) return emptyList()
        val hits = ArrayList<Hit>()
        for ((category, words) in listOf('a' to shadow.accept, 't' to shadow.time, 'c' to shadow.currency)) {
            words.take(10).forEachIndexed { i, word ->
                if (!SharedLexicon.valid(word)) return@forEachIndexed
                val one = SharedLexicon(
                    version = 1,
                    accept = if (category == 'a') listOf(word) else emptyList(),
                    time = if (category == 't') listOf(word) else emptyList(),
                    currency = if (category == 'c') listOf(word) else emptyList(),
                )
                val ride = runCatching { read(one.applyTo(base)) }.getOrNull()
                if (ride != null && ride.acceptNode != null && ride.price != null && ride.minutes != null && !ride.isActiveRide) {
                    hits += Hit(shadow.version, category, i, falseOffer = true)
                }
            }
        }
        return hits
    }

    /** Bolt's and Petra's learned lists and the letter each is reported by (Gemini 279 #133; the server's learning_letter_category). */
    val RIDE_APP_LISTS: Map<String, Char> = linkedMapOf(
        "bolt.accept_words" to 'b', "bolt.accept_ids" to 'x', "petra.accept_words" to 'p', "petra.accept_ids" to 'y')

    private fun listsOf(app: RideApp): List<String> = when (app) {
        RideApp.BOLT -> listOf("bolt.accept_words", "bolt.accept_ids")
        RideApp.PETRA -> listOf("petra.accept_words", "petra.accept_ids")
        RideApp.JEENY -> emptyList()
    }

    /** [config] with one more entry in a policy list, as the adopted word would be: among the policy's own additions. */
    fun withListEntry(config: EngineConfig, key: String, entry: String): EngineConfig {
        val policy = config.policy
        val delta = policy.lists[key] ?: EnginePolicy.Delta()
        return config.copy(policy = policy.copy(lists = policy.lists + (key to delta.copy(add = delta.add + entry))))
    }

    /**
     * Every Bolt or Petra shadow entry that makes the screen a complete offer (Gemini 279 #133): a missed offer's accept
     * word or button id ([notOffer] false), or a screen known not to be an offer that it turns into one ([notOffer] true).
     * Their misses are an accept control not found (no_accept); their fare and minutes need no learned word.
     */
    fun rideAppHits(app: RideApp, base: EngineConfig, shadow: SharedLexicon, notOffer: Boolean, read: (EngineConfig) -> ParsedRide?): List<Hit> {
        if (shadow.version <= 0) return emptyList()
        val hits = ArrayList<Hit>()
        for (key in listsOf(app)) {
            val letter = RIDE_APP_LISTS.getValue(key)
            shadow.rideApp[key].orEmpty().take(10).forEachIndexed { i, entry ->
                val ride = runCatching { read(withListEntry(base, key, entry)) }.getOrNull()
                if (ride != null && ride.acceptNode != null && ride.price != null && ride.minutes != null && !ride.isActiveRide) {
                    hits += Hit(shadow.version, letter, i, falseOffer = notOffer)
                }
            }
        }
        return hits
    }

    fun find(base: EngineConfig, shadow: SharedLexicon, missReason: String, read: (EngineConfig) -> ParsedRide?): Hit? =
        findAll(base, shadow, missReason, read).firstOrNull()

    /**
     * Every shadow word that makes the screen a complete offer (audit 11 UPG-04: the first one found took the screen, and
     * the words after it were never credited for it).
     */
    fun findAll(base: EngineConfig, shadow: SharedLexicon, missReason: String, read: (EngineConfig) -> ParsedRide?): List<Hit> {
        if (shadow.version <= 0) return emptyList()
        val (category, words) = when (missReason) {
            "no_minutes" -> 't' to shadow.time
            "no_price" -> 'c' to shadow.currency
            "no_accept" -> 'a' to shadow.accept
            else -> return emptyList()
        }
        val hits = ArrayList<Hit>()
        words.take(10).forEachIndexed { i, word ->
            if (!SharedLexicon.valid(word)) return@forEachIndexed
            val one = SharedLexicon(
                version = 1,
                accept = if (category == 'a') listOf(word) else emptyList(),
                time = if (category == 't') listOf(word) else emptyList(),
                currency = if (category == 'c') listOf(word) else emptyList(),
            )
            val ride = runCatching { read(one.applyTo(base)) }.getOrNull()
            if (ride != null && ride.acceptNode != null && ride.price != null && ride.minutes != null) hits += Hit(shadow.version, category, i)
        }
        return hits
    }
}
