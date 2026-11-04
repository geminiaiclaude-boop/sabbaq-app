package app.sabbaq.core.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * What the administration may change in the accept engine without an app update (owner,
 * 2026-11-03): the words and view ids each reader matches, the flow's timings within safe bounds,
 * and switches that turn one engine path off. It is data, never code: the phone runs only the
 * readers it ships with. The defaults are the reference engine's values, so version 0 (no policy)
 * reads exactly as before; a policy that fails any check is refused as a whole.
 */
data class EnginePolicy(
    val version: Int = 0,
    /** List key (see [LISTS]) to the words or ids added to and removed from its built-in list. */
    val lists: Map<String, Delta> = emptyMap(),
    val timing: Timing = Timing(),
    val switches: Switches = Switches(),
) {
    data class Delta(val add: List<String> = emptyList(), val remove: List<String> = emptyList()) {
        /** [base] without the removed entries (any case), then the added ones, no duplicates. */
        fun over(base: List<String>): List<String> {
            val gone = remove.map { it.lowercase() }.toHashSet()
            val out = LinkedHashMap<String, String>()
            for (w in base) if (w.lowercase() !in gone) out.putIfAbsent(w.lowercase(), w)
            for (w in add) out.putIfAbsent(w.lowercase(), w)
            return out.values.toList()
        }
    }

    data class Timing(
        val rereadDelaysMs: List<Long> = listOf(150L, 400L),
        val postAcceptTimeoutMs: Long = 6000L,
        val sameRideCooldownMs: Long = 2500L,
        val postClickSuppressMs: Long = 4000L,
        val globalClickCooldownMs: Long = 100L,
        val lateCaptureDelayMs: Long = 60L,
        val turboSameOfferMs: Long = 350L,
    ) {
        /** The flow's own watchdog stays 250 ms after the confirmation window, as in the reference. */
        val watchdogMs: Long get() = postAcceptTimeoutMs + 250L
    }

    data class Switches(
        val rootTap: Boolean = true,
        val turbo: Boolean = true,
        val partialReread: Boolean = true,
        val learnedIdFallback: Boolean = true,
        val besideRejectFallback: Boolean = true,
        val missedOfferWatch: Boolean = true,
        val pausedReminder: Boolean = true,
    )

    /** The list [key] as this policy makes it from its built-in [LISTS] entry. */
    fun list(key: String): List<String> {
        val base = LISTS[key]?.base ?: return emptyList()
        return lists[key]?.over(base) ?: base
    }

    /**
     * Words this policy adds that are screen labels (buttons, statuses, units), kept verbatim in
     * screen samples like the built-in ones. Address-like lists (noise) are left out: their words
     * may be place names, and a sample never carries a place name.
     */
    val samplerWords: List<String> get() = SAMPLER_LISTS.flatMap { lists[it]?.add.orEmpty() }

    /** "ep<version>" in each telemetry event, so the fleet's numbers split by policy. */
    val tag: String get() = "ep$version"

    enum class Kind { WORD, ID }

    class ListSpec(val kind: Kind, val base: List<String>)

    /** One refusal reason per bad field, for the administrator. */
    class Invalid(val errors: List<String>) : Exception(errors.joinToString("; "))

    companion object {
        val DEFAULT = EnginePolicy()

        const val MAX_ENTRIES = 60
        const val MAX_WORD = 40
        private val ID = Regex("^[A-Za-z0-9_]{1,64}$")

        /** Every list a policy may change, with its built-in value (the reference engine's). */
        val LISTS: Map<String, ListSpec> = linkedMapOf(
            "jeeny.accept" to ListSpec(Kind.WORD, JeenyLexicon.ACCEPT),
            "jeeny.strong_accept" to ListSpec(Kind.WORD, JeenyLexicon.STRONG_ACCEPT),
            "jeeny.reject" to ListSpec(Kind.WORD, JeenyLexicon.REJECT),
            "jeeny.rule" to ListSpec(Kind.WORD, JeenyLexicon.RULE_WORDS),
            "jeeny.online" to ListSpec(Kind.WORD, JeenyLexicon.ONLINE),
            "jeeny.active_ride" to ListSpec(Kind.WORD, JeenyLexicon.ACTIVE_RIDE),
            "jeeny.time_words" to ListSpec(Kind.WORD, JeenyLexicon.TIME_WORDS),
            "jeeny.time_hints" to ListSpec(Kind.WORD, JeenyLexicon.TIME_HINTS),
            "jeeny.currency" to ListSpec(Kind.WORD, JeenyLexicon.CURRENCY_SAR + JeenyLexicon.CURRENCY_JOD),
            "jeeny.noise" to ListSpec(Kind.WORD, JeenyLexicon.NOISE),
            "jeeny.unit" to ListSpec(Kind.WORD, JeenyLexicon.UNIT_WORDS),
            "jeeny.card" to ListSpec(Kind.WORD, JeenyLexicon.CARD),
            "jeeny.cash" to ListSpec(Kind.WORD, JeenyLexicon.CASH),
            "jeeny.network" to ListSpec(Kind.WORD, JeenyLexicon.NETWORK_ERRORS),
            "bolt.noise" to ListSpec(Kind.WORD, BoltScreenReader.NOISE),
            "bolt.card" to ListSpec(Kind.WORD, BoltScreenReader.CARD_WORDS),
            "bolt.cash" to ListSpec(Kind.WORD, BoltScreenReader.CASH_WORDS),
            "bolt.active_words" to ListSpec(Kind.WORD, BoltScreenReader.ACTIVE_WORDS),
            "bolt.accept_words" to ListSpec(Kind.WORD, BoltScreenReader.ACCEPT_WORDS),
            "bolt.active_ids" to ListSpec(Kind.ID, BoltScreenReader.ACTIVE_IDS.toList()),
            "bolt.ignored_ids" to ListSpec(Kind.ID, BoltScreenReader.IGNORED_IDS.toList()),
            "bolt.accept_ids" to ListSpec(Kind.ID, BoltScreenReader.ACCEPT_IDS),
            "bolt.price_ids" to ListSpec(Kind.ID, BoltScreenReader.PRICE_IDS),
            "petra.noise" to ListSpec(Kind.WORD, PetraScreenReader.NOISE),
            "petra.trip_words" to ListSpec(Kind.WORD, PetraScreenReader.TRIP_WORDS),
            "petra.accept_words" to ListSpec(Kind.WORD, PetraScreenReader.ACCEPT_WORDS),
            "petra.trip_ids" to ListSpec(Kind.ID, PetraScreenReader.TRIP_IDS.toList()),
            "petra.cancel_ids" to ListSpec(Kind.ID, PetraScreenReader.CANCEL_IDS.toList()),
            "petra.ignored_ids" to ListSpec(Kind.ID, PetraScreenReader.IGNORED_IDS.toList()),
            "petra.accept_ids" to ListSpec(Kind.ID, PetraScreenReader.ACCEPT_IDS),
            "petra.reject_ids" to ListSpec(Kind.ID, PetraScreenReader.REJECT_IDS),
            "petra.price_ids" to ListSpec(Kind.ID, PetraScreenReader.PRICE_IDS),
            "petra.time_ids" to ListSpec(Kind.ID, PetraScreenReader.TIME_IDS),
        )

        /** Timing keys with their bounds (ms); the server checks the same (0031, contract test). */
        val TIMING_BOUNDS: Map<String, LongRange> = linkedMapOf(
            "post_accept_timeout_ms" to 3000L..15000L,
            "same_ride_cooldown_ms" to 500L..10000L,
            "post_click_suppress_ms" to 1000L..10000L,
            "global_click_cooldown_ms" to 50L..2000L,
            "late_capture_delay_ms" to 0L..300L,
            "turbo_same_offer_ms" to 100L..2000L,
        )
        val REREAD_BOUNDS = 50L..2000L
        const val MAX_REREADS = 3

        private val SAMPLER_LISTS = listOf("jeeny.accept", "jeeny.strong_accept", "jeeny.reject", "jeeny.online",
            "jeeny.active_ride", "jeeny.time_words", "jeeny.currency")

        val SWITCHES = listOf("root_tap", "turbo", "partial_reread", "learned_id_fallback", "beside_reject_fallback",
            "missed_offer_watch", "paused_reminder")

        /** A word: 1-40 characters, no control characters, not only spaces. */
        fun wordOk(w: String): Boolean = w.length in 1..MAX_WORD && w.isNotBlank() && w.none { it.isISOControl() }

        /**
         * The policy in [o] ({"version", "body": {"lists", "timing", "switches"}}), or [Invalid] with
         * every reason. Unknown keys are refused too: a typo must never silently do nothing.
         */
        fun parse(o: JsonObject): Result<EnginePolicy> {
            val errors = ArrayList<String>()
            val version = (o["version"] as? JsonPrimitive)?.intOrNull
            if (version == null || version < 1) errors += "version"
            val body = o["body"] as? JsonObject
            if (body == null) return Result.failure(Invalid(errors + "body"))
            for (k in body.keys) if (k !in setOf("schema", "lists", "timing", "switches")) errors += "unknown:$k"
            (body["schema"] as? JsonPrimitive)?.intOrNull?.let { if (it != 1) errors += "schema" }

            val lists = LinkedHashMap<String, Delta>()
            (body["lists"] ?: JsonObject(emptyMap())).let { el ->
                val obj = el as? JsonObject
                if (obj == null) errors += "lists" else for ((key, value) in obj) {
                    val spec = LISTS[key]
                    if (spec == null) { errors += "unknown_list:$key"; continue }
                    val d = value as? JsonObject
                    if (d == null || d.keys.any { it !in setOf("add", "remove") }) { errors += "list:$key"; continue }
                    val add = strings(d["add"]) ; val remove = strings(d["remove"])
                    if (add == null || remove == null || add.size > MAX_ENTRIES || remove.size > MAX_ENTRIES) { errors += "list:$key"; continue }
                    val ok: (String) -> Boolean = if (spec.kind == Kind.ID) { s -> ID.matches(s) } else ::wordOk
                    if ((add + remove).any { !ok(it) }) { errors += "entry:$key"; continue }
                    // Removing everything would blind a reader: at least one built-in or added entry must stay.
                    if (Delta(add, remove).over(spec.base).isEmpty()) { errors += "empty:$key"; continue }
                    if (add.isNotEmpty() || remove.isNotEmpty()) lists[key] = Delta(add, remove)
                }
            }

            var timing = Timing()
            (body["timing"] ?: JsonObject(emptyMap())).let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "timing"; return@let }
                for (k in obj.keys) if (k != "reread_delays_ms" && k !in TIMING_BOUNDS) errors += "unknown_timing:$k"
                fun num(key: String, default: Long): Long {
                    val v = obj[key] ?: return default
                    val n = (v as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toLongOrNull()
                    val range = TIMING_BOUNDS.getValue(key)
                    if (n == null || n !in range) { errors += "timing:$key"; return default }
                    return n
                }
                val rereads = obj["reread_delays_ms"]?.let { el2 ->
                    val arr = el2 as? JsonArray
                    val values = arr?.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.contentOrNull?.toLongOrNull() }
                    if (values == null || values.size > MAX_REREADS || values.any { it == null || it !in REREAD_BOUNDS }) {
                        errors += "timing:reread_delays_ms"; null
                    } else values.filterNotNull()
                } ?: Timing().rereadDelaysMs
                timing = Timing(
                    rereadDelaysMs = rereads,
                    postAcceptTimeoutMs = num("post_accept_timeout_ms", 6000L),
                    sameRideCooldownMs = num("same_ride_cooldown_ms", 2500L),
                    postClickSuppressMs = num("post_click_suppress_ms", 4000L),
                    globalClickCooldownMs = num("global_click_cooldown_ms", 100L),
                    lateCaptureDelayMs = num("late_capture_delay_ms", 60L),
                    turboSameOfferMs = num("turbo_same_offer_ms", 350L),
                )
            }

            var switches = Switches()
            (body["switches"] ?: JsonObject(emptyMap())).let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "switches"; return@let }
                for (k in obj.keys) if (k !in SWITCHES) errors += "unknown_switch:$k"
                fun flag(key: String): Boolean {
                    val v = obj[key] ?: return true
                    return (v as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: run { errors += "switch:$key"; true }
                }
                switches = Switches(flag("root_tap"), flag("turbo"), flag("partial_reread"), flag("learned_id_fallback"),
                    flag("beside_reject_fallback"), flag("missed_offer_watch"), flag("paused_reminder"))
            }

            return if (errors.isEmpty()) Result.success(EnginePolicy(version!!, lists, timing, switches))
            else Result.failure(Invalid(errors))
        }

        private fun strings(e: JsonElement?): List<String>? = when (e) {
            null, is JsonNull -> emptyList()
            is JsonArray -> e.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }.map { it.trim() }
            else -> null
        }
    }
}
