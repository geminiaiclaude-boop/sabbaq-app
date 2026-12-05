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
    val reading: Reading = Reading(),
    /** How taps are aimed and sent (schema 5). */
    val tap: TapRules = TapRules(),
    /** Ride-app screens described as data (schema 5, docs/REMOTE_ENGINE_V5.md). */
    val profiles: List<ScreenProfile> = emptyList(),
    /** The zone stage's thresholds (schema 5). */
    val zones: ZoneRules = ZoneRules(),
    /** How offers are decided beyond the driver's conditions (schema 6). */
    val decision: DecisionRules = DecisionRules(),
    /** The remote engine's code to run (schema 10, docs/REMOTE_ENGINE_CODE.md); null: the built-in engine. */
    val code: EngineCodeRef? = null,
) {
    /**
     * A signed engine package (schema 10): the same engine compiled to JavaScript, run in the phone's V8 sandbox in place
     * of the built-in one ([mode] "live") or beside it to compare ("shadow"). The phone loads it only when the file's
     * SHA-256 is [sha256] and [sig] is the publisher key's signature of it, and only for the boundary version [api].
     */
    data class EngineCodeRef(val version: Int, val api: Int, val url: String, val sha256: String, val sig: String, val mode: String) {
        val live: Boolean get() = mode == "live"
    }

    private val resolved = app.sabbaq.core.Platform.concurrentMap<String, List<String>>()
    private val lowered = app.sabbaq.core.Platform.concurrentMap<String, List<String>>()

    /**
     * How offers are decided beyond the driver's own conditions (schema 6, owner 2026-11-11: the decision logic must
     * be fixable remotely once this version is out). Every behaviour of the 2026-11-11 review can be tuned or turned
     * back without an app update; the defaults are the engine's own.
     */
    data class DecisionRules(
        /** How long an offer with its fare and accept control waits for its destination when a rule needs it. */
        val destinationHoldMs: Long = PartialFrame.DESTINATION_HOLD_MS,
        /** A price or time rejection keeps its own reason over the zone stage's. */
        val keepConditionReason: Boolean = true,
        /** Keywords and zone names also match their other-language form ([BilingualTerms]). */
        val otherLanguage: Boolean = true,
        /** The other-language form matches whole words only («port» never inside «airport»). */
        val otherLanguageWholeWord: Boolean = true,
        /** An avoided zone's own name rejects before the driver's position is known. */
        val aliasWithoutLocation: Boolean = true,
        /** The price that lifts the time condition must be above zero. */
        val bypassNeedsPrice: Boolean = true,
        /** More groups of one place in both languages, added to the built-in ones. */
        val placeTerms: List<List<String>> = emptyList(),
        /** How many times one offer waits for its fare or destination before it is decided. */
        val maxHolds: Int = 2,
        /** How far behind the server's time the phone's clock may be before taps stop as tampering. */
        val clockTamperHours: Int = 2,
        /** Schema 8: how long, and how many times, an offer waits for its destination's place (PartialFrame.zoneHoldMs). */
        val zoneHoldMs: Long = PartialFrame.ZONE_HOLD_MS,
        val zoneHolds: Int = PartialFrame.ZONE_HOLDS,
        /** Schema 8: a fare Sabbaq could not read never rejects (owner 2026-11-13); false is the rule before it. */
        val unreadPricePasses: Boolean = true,
        /** Schema 8: a weak accept word beside an amount is no missed offer (PartialFrame.notAnOffer); false is the rule before it. */
        val weakAcceptNotOffer: Boolean = true,
        /** Schema 9: turbo's instant tap is off while any condition the decision applies is on (EngineConfig.anyFilterActive); false is the reference engine's shorter list. */
        val turboWaitsForEveryCondition: Boolean = true,
        /** Schema 12: a fare or destination wait that cannot change the decision is skipped (NeedlessHold); false waits as before. */
        val skipNeedlessHolds: Boolean = true,
        /**
         * Schema 15 (Gemini 279 #101): under «or», a fare or destination Sabbaq could not read no longer satisfies the
         * rule by itself; a condition it did read must pass. Off by default: rule 1.5 as the owner set it on 2026-11-13.
         * Under «and» nothing changes (the unread one still never rejects).
         */
        val threeValuedOr: Boolean = false,
    ) {
        /** The built-in groups and [placeTerms]. */
        val terms: BilingualTerms.Dictionary by lazy { BilingualTerms.withExtra(placeTerms) }

        companion object {
            /** Boolean keys with their built-in values, in the order the administration shows them. */
            val FLAGS: Map<String, Boolean> = linkedMapOf(
                "keep_condition_reason" to true, "other_language" to true, "other_language_whole_word" to true,
                "alias_without_location" to true, "bypass_needs_price" to true,
                "unread_price_passes" to true, "weak_accept_not_offer" to true,
                "turbo_waits_for_every_condition" to true,
                "skip_needless_holds" to true,
                "three_valued_or" to false,
            )
            /** Flags phones of schema 7 and below refuse as unknown. */
            val SCHEMA8_FLAGS = setOf("unread_price_passes", "weak_accept_not_offer")
            /** Flags phones of schema 8 and below refuse as unknown. */
            val SCHEMA9_FLAGS = setOf("turbo_waits_for_every_condition")
            /** Flags phones of schema 11 and below refuse as unknown. */
            val SCHEMA12_FLAGS = setOf("skip_needless_holds")
            /** Flags phones of schema 14 and below refuse as unknown. */
            val SCHEMA15_FLAGS = setOf("three_valued_or")
        }
    }

    /**
     * How the zone stage decides (schema 5): around the driver, how far an avoided zone still makes an unknown
     * destination a risk, and how long a destination's verdict is reused. The defaults are the engine's own.
     */
    data class ZoneRules(
        val unknownExcludeRadiusKm: Double = 15.0,
        val verdictTtlMs: Long = 600_000L,
        /** Places: a geocoded answer farther than this (degrees) from the driver is another city's street. */
        val regionDeg: Double = 1.0,
        /** Places: the order addresses are placed in ("server" Sabbaq's shared cache, "phone" the phone's geocoder, "photon", "nominatim"). */
        val geocodeOrder: List<String> = GEOCODERS,
        /** How often the street names on the way to the driver's zones are fetched while monitoring. */
        val corridorEveryMs: Long = 90_000L,
    ) {
        companion object { val GEOCODERS = listOf("server", "phone", "photon", "nominatim") }
    }

    /**
     * How screens are read beyond the word lists (schema 2, owner 2026-11-04: the reference engine
     * is the floor, not the ceiling). A Jeeny offer that shows its fare and accept control but no
     * minutes number («يبعُد دقائق») is still an offer, with unknown minutes; unknown minutes never
     * fail a time condition (missing data never rejects an offer). The reference behaviour
     * ("skip", "fail") stays one published setting away.
     */
    data class Reading(
        val jeenyMissingMinutes: MissingMinutes = MissingMinutes.Unknown,
        val unknownTimePasses: Boolean = true,
        /** Exact texts that stand for a number of minutes, tried when no number was read. */
        val jeenyTimePhrases: List<TimePhrase> = emptyList(),
    )

    /** What a Jeeny offer without a minutes number becomes. */
    sealed class MissingMinutes {
        /** Not an offer (the reference engine). */
        object Skip : MissingMinutes()
        /** An offer whose minutes are unknown. */
        object Unknown : MissingMinutes()
        /** An offer [minutes] away. */
        data class Fixed(val minutes: Int) : MissingMinutes()
    }

    data class TimePhrase(val text: String, val minutes: Int)

    data class Delta(val add: List<String> = emptyList(), val remove: List<String> = emptyList()) {
        /** [base] without the removed entries (any case), then the added ones, no duplicates. */
        fun over(base: List<String>): List<String> {
            val gone = remove.map { it.lowercase() }.toHashSet()
            val out = LinkedHashMap<String, String>()
            for (w in base) if (w.lowercase() !in gone) out.getOrPut(w.lowercase()) { w }
            for (w in add) out.getOrPut(w.lowercase()) { w }
            return out.values.toList()
        }
    }

    data class Timing(
        val rereadDelaysMs: List<Long> = listOf(50L, 150L, 400L),
        val postAcceptTimeoutMs: Long = 6000L,
        val sameRideCooldownMs: Long = 2500L,
        val postClickSuppressMs: Long = 4000L,
        val globalClickCooldownMs: Long = 100L,
        val lateCaptureDelayMs: Long = 60L,
        val turboSameOfferMs: Long = 350L,
        val priceHoldMs: Long = 120L,
        val boltPriceHoldMs: Long = 150L,
        val clickRetryGapMs: Long = 70L,
        val clickRetryWindowMs: Long = 220L,
        val boltClickRetryWindowMs: Long = 560L,
        /** Reading budgets and the tap's hold (schema 6): a slow phone whose reads run out of time is fixed here. */
        val subtreeParseBudgetMs: Long = OfferFlow.SUBTREE_PARSE_BUDGET_MS,
        val probeBudgetMs: Long = OfferFlow.PROBE_BUDGET_MS,
        val bookedReadIdleBudgetMs: Long = OfferFlow.BOOKED_READ_IDLE_BUDGET_MS,
        val lateCaptureBudgetMs: Long = OfferFlow.LATE_CAPTURE_BUDGET_MS,
        val minTapHoldMs: Long = OfferFlow.MIN_TAP_HOLD_MS,
        /** How long the accept tap waits for the accessibility click before it reads the button afresh (TapLadder). */
        val semanticCapMs: Long = TapLadder.SEMANTIC_CAP_MS,
        /** How long an offer read from Jeeny's notification waits for its floating window before it is decided (schema 11). */
        val notifGraceMs: Long = EnginePolicy.NOTIF_GRACE_MS,
        /** Schema 15: the foreground offer probe's period, 0 = off (ForegroundOfferProbe; Gemini 279 #42). */
        val probeIntervalMs: Long = 0L,
        /**
         * Schema 12: the card of the same offer still shown this long after a tap means the tap did not take (the card
         * was still moving, or its button not ready): it is tapped again, at most [retakes] times; 0 waits for the
         * confirmation window as before (OfferFlow).
         */
        val retakeAfterMs: Long = EnginePolicy.RETAKE_AFTER_MS,
        val retakes: Long = EnginePolicy.RETAKES,
        /** Schema 17 (Gemini 279 #35): the ride app's quiet time after which the touch and read paths are warmed again (ReWarm), 0 = only at connect. */
        val rewarmIdleMs: Long = ReWarm.IDLE_MS,
        /** Schema 17: how long a full aim read's answer serves the same offer at the same point (TouchAim.Memo), 0 = never. */
        val aimMemoMs: Long = EnginePolicy.AIM_MEMO_MS,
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
        val postClickRetry: Boolean = true,
        val splitFare: Boolean = true,
        val tripMode: Boolean = true,
        val setupMoves: Boolean = true,
        /** Offers accepted from Jeeny's notification when no window can be read (schema 11); off = the window path only. */
        val notificationAccept: Boolean = true,
        /** The built-in tap order learned on the phone from its own confirmations (schema 15, AdaptiveTapOrder). */
        val adaptiveTapOrder: Boolean = true,
        /** Bolt and Petra offers read by their ids before the tree walk (schema 17, DirectIdRead); off until field samples prove it. */
        val directIdPath: Boolean = false,
    )

    /** The list [key] as this policy makes it from its built-in [LISTS] entry. */
    /** The street words in force for matching place names (schema 8 lists over the built-in ones). */
    val skeletonWords: app.sabbaq.core.engine.zones.SkeletonWords by lazy {
        if (lists["zones.street_words"] == null && lists["zones.son_words"] == null) app.sabbaq.core.engine.zones.SkeletonWords.BUILT_IN
        else app.sabbaq.core.engine.zones.SkeletonWords(list("zones.street_words").map { it.lowercase() }.toSet(),
            list("zones.son_words").map { it.lowercase() }.toSet())
    }

    /** The list in force for [key]: the built-in one, or it with this policy's words added and removed (built once, not per screen node). */
    fun list(key: String): List<String> {
        val base = LISTS[key]?.base ?: return emptyList()
        val delta = lists[key] ?: return base
        return resolved.getOrPut(key) { delta.over(base) }
    }

    /**
     * [list] in lower case, for words looked for in a text that was lower-cased first. A word the administrator
     * writes with a capital letter stays as written in [list], and compared that way it never matched.
     */
    fun words(key: String): List<String> = lowered.getOrPut(key) { list(key).map { it.lowercase() } }

    /**
     * Words this policy adds that are screen labels (buttons, statuses, units), kept verbatim in
     * screen samples like the built-in ones. Address-like lists (noise) are left out: their words
     * may be place names, and a sample never carries a place name.
     */
    /** The Bolt and Petra readers' words and patterns, compiled once per policy, not each frame (audit 33-02). */
    val boltWords: BoltWords by lazy { BoltWords(this) }
    val petraWords: PetraWords by lazy { PetraWords(this) }

    val samplerWords: List<String> get() = SAMPLER_LISTS.flatMap { lists[it]?.add.orEmpty() } + reading.jeenyTimePhrases.map { it.text }

    /** "ep<version>" in each telemetry event, so the fleet's numbers split by policy. */
    val tag: String get() = "ep$version"

    enum class Kind { WORD, ID, PACKAGE }

    class ListSpec(val kind: Kind, val base: List<String>)

    /** One refusal reason per bad field, for the administrator. */
    class Invalid(val errors: List<String>) : Exception(errors.joinToString("; "))

    companion object {
        val DEFAULT = EnginePolicy()

        const val MAX_ENTRIES = 60
        const val MAX_WORD = 40
        private val ID = Regex("^[A-Za-z0-9_]{1,64}$")
        /**
         * The words a policy-added package must hold for its ride app (0074): a policy can follow Jeeny, Bolt or Petra
         * to a new package name, never point the reader and the taps at another app (a messenger, a bank, the system).
         */
        val PACKAGE_VENDORS: Map<String, List<String>> = mapOf(
            "apps.jeeny_packages" to listOf("jeeny", "easytaxi"),
            "apps.bolt_packages" to listOf("mtakso", "bolt"),
            "apps.petra_packages" to listOf("petra"),
        )
        /** Packages no policy may add, whatever they contain. */
        val PACKAGE_DENIED = listOf("app.sabbaq", "android", "com.android.", "com.google.", "com.samsung.", "com.miui.", "com.huawei.")

        fun packageOk(key: String, s: String): Boolean {
            if (!PACKAGE_NAME.matches(s)) return false
            val p = s.lowercase()
            if (PACKAGE_DENIED.any { p == it.trimEnd('.') || p.startsWith(it.trimEnd('.') + ".") }) return false
            // The vendor begins a part of the name («ee.mtakso.driver», «me.com.easytaxista»): «com.thunderbolt.wallet»
            // is no Bolt (audit A1-21). The server checks the same (0125).
            return p.split('.').any { part -> PACKAGE_VENDORS[key].orEmpty().any { part.startsWith(it) } }
        }

        /** An Android package name, as the server checks it (0074). */
        val PACKAGE_NAME = Regex("^(?=.{3,100}$)[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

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
            "verify.still_offer" to ListSpec(Kind.WORD, PostAcceptVerifier.STILL_OFFER),
            "verify.active_ride" to ListSpec(Kind.WORD, PostAcceptVerifier.ACTIVE_RIDE),
            "host.offer_signal" to ListSpec(Kind.WORD, OfferSignal.WORDS),
            "setup.no_restrictions" to ListSpec(Kind.WORD, DeviceSetup.NO_RESTRICTIONS),
            "setup.background" to ListSpec(Kind.WORD, DeviceSetup.BACKGROUND),
            "setup.background_text" to ListSpec(Kind.WORD, DeviceSetup.BACKGROUND_TEXT),
            "setup.auto_launch" to ListSpec(Kind.WORD, DeviceSetup.AUTO_LAUNCH),
            "setup.autostart" to ListSpec(Kind.WORD, DeviceSetup.AUTOSTART_WORDS),
            "setup.vivo_power" to ListSpec(Kind.WORD, DeviceSetup.VIVO_POWER),
            "setup.quick_freeze" to ListSpec(Kind.WORD, DeviceSetup.QUICK_FREEZE),
            "setup.cleanup" to ListSpec(Kind.WORD, DeviceSetup.CLEANUP_LABELS),
            "setup.never_sleeping" to ListSpec(Kind.WORD, DeviceSetup.NEVER_SLEEPING),
            "setup.memory_excluded" to ListSpec(Kind.WORD, DeviceSetup.MEMORY_EXCLUDED),
            "setup.app_launch" to ListSpec(Kind.WORD, DeviceSetup.APP_LAUNCH),
            "setup.manual_sheet" to ListSpec(Kind.WORD, DeviceSetup.MANUAL_SHEET),
            "setup.battery_entry" to ListSpec(Kind.WORD, DeviceSetup.BATTERY_ENTRY),
            "setup.battery_menu" to ListSpec(Kind.WORD, DeviceSetup.BATTERY_MENU),
            "setup.apps_menu" to ListSpec(Kind.WORD, DeviceSetup.APPS_MENU),
            "setup.picker" to ListSpec(Kind.WORD, DeviceSetup.PICKER),
            "setup.vivo_battery_menu" to ListSpec(Kind.WORD, DeviceSetup.VIVO_BATTERY_MENU),
            "setup.special_access" to ListSpec(Kind.WORD, DeviceSetup.SPECIAL_ACCESS),
            "setup.toolbox" to ListSpec(Kind.WORD, DeviceSetup.TOOLBOX),
            "setup.main_menu" to ListSpec(Kind.WORD, DeviceSetup.MAIN_MENU),
            "setup.memory_menu" to ListSpec(Kind.WORD, DeviceSetup.MEMORY_MENU),
            "trip.petra_go_offline" to ListSpec(Kind.WORD, TripMode.PETRA_GO_OFFLINE),
            "trip.petra_confirm" to ListSpec(Kind.WORD, TripMode.PETRA_CONFIRM),
            "trip.petra_offline" to ListSpec(Kind.WORD, TripMode.PETRA_OFFLINE),
            "trip.petra_prompt" to ListSpec(Kind.WORD, TripMode.PETRA_PROMPT),
            "trip.jeeny_available" to ListSpec(Kind.WORD, TripMode.JEENY_AVAILABLE),
            "trip.jeeny_busy" to ListSpec(Kind.WORD, TripMode.JEENY_BUSY),
            "trip.jeeny_end" to ListSpec(Kind.WORD, TripMode.JEENY_END),
            "trip.jeeny_offline" to ListSpec(Kind.WORD, TripMode.JEENY_OFFLINE),
            "trip.jeeny_menu" to ListSpec(Kind.WORD, TripMode.JEENY_MENU),
            "trip.petra_go_online" to ListSpec(Kind.WORD, TripMode.PETRA_GO_ONLINE),
            "trip.jeeny_go_online" to ListSpec(Kind.WORD, emptyList()),
            "maps.jeeny" to ListSpec(Kind.WORD, DirectionsButton.JEENY),
            "maps.petra" to ListSpec(Kind.WORD, DirectionsButton.PETRA),
            "maps.google" to ListSpec(Kind.WORD, DirectionsButton.GOOGLE),
            "maps.bolt_ids" to ListSpec(Kind.ID, DirectionsButton.BOLT_IDS),
            "jeeny.earn_words" to ListSpec(Kind.WORD, SplitFare.EARNING),
            "jeeny.spoken_minutes" to ListSpec(Kind.WORD, JeenyScreenReader.SPOKEN_MINUTES),
            "bolt.net_words" to ListSpec(Kind.WORD, BoltScreenReader.NET_WORDS),
            "bolt.trip_length" to ListSpec(Kind.WORD, BoltScreenReader.TRIP_LENGTH_WORDS),
            "bolt.offer_evidence" to ListSpec(Kind.WORD, BoltScreenReader.OFFER_EVIDENCE_WORDS),
            "petra.card_ids" to ListSpec(Kind.ID, PetraScreenReader.CARD_IDS),
            "petra.point_label_ids" to ListSpec(Kind.ID, PetraScreenReader.POINT_LABEL_IDS),
            "petra.point_subtitle_ids" to ListSpec(Kind.ID, PetraScreenReader.POINT_SUBTITLE_IDS),
            "petra.pickup_labels" to ListSpec(Kind.WORD, PetraScreenReader.PICKUP_LABELS),
            "petra.dropoff_labels" to ListSpec(Kind.WORD, PetraScreenReader.DROPOFF_LABELS),
            // Package names a ride app may move to (schema 6): added to RideApps' own, never replacing them.
            "apps.jeeny_packages" to ListSpec(Kind.PACKAGE, emptyList()),
            "apps.bolt_packages" to ListSpec(Kind.PACKAGE, emptyList()),
            "apps.petra_packages" to ListSpec(Kind.PACKAGE, emptyList()),
            // How a Latin street name is reduced to match another spelling of it (schema 8, PoiIndex.latinSkeleton).
            "zones.street_words" to ListSpec(Kind.WORD, app.sabbaq.core.engine.zones.PoiIndex.SKELETON_DROP.toList()),
            "zones.son_words" to ListSpec(Kind.WORD, app.sabbaq.core.engine.zones.PoiIndex.SON.toList()),
        )

        /** Lists older phones (schema 1) do not know: a policy using them, or "reading", is schema 2. */
        val SCHEMA2_LISTS = setOf("verify.still_offer", "verify.active_ride", "host.offer_signal")
        /** The newest policy schema this build reads; sent with every policy request. */
        const val SCHEMA = 17

        /** A screen profile field's «exclude» guards (schema 13, audit 08 UPG-07): older phones refuse the key. */
        fun usesSchema13(body: JsonObject): Boolean = (body["profiles"] as? kotlinx.serialization.json.JsonArray).orEmpty().any { p ->
            (p as? JsonObject)?.values.orEmpty().any { field -> (field as? JsonObject)?.containsKey("exclude") == true }
        }

        /** A profile's «bonus» or a selector's «word» (schema 16, Gemini 279 #103): older phones refuse both keys. */
        fun usesSchema16(body: JsonObject): Boolean = (body["profiles"] as? kotlinx.serialization.json.JsonArray).orEmpty().any { p ->
            val o = p as? JsonObject ?: return@any false
            o.containsKey("bonus") || hasKey(o, "word")
        }
        private fun hasKey(e: kotlinx.serialization.json.JsonElement, key: String): Boolean = when (e) {
            is JsonObject -> e.containsKey(key) || e.values.any { hasKey(it, key) }
            is kotlinx.serialization.json.JsonArray -> e.any { hasKey(it, key) }
            else -> false
        }

        /** How a rooted phone writes its touch (schema 14, audit 09 P0-3): older phones refuse the tap key. */
        val SCHEMA14_KEYS = setOf("root_write", "cycle")

        /** The phone's learned tap order (schema 15, Gemini 279 #25): older phones refuse the switch. */
        // An older package without «three_valued_or» decides as before it (off), like schema 12's flag.
        val SCHEMA15_KEYS = setOf("adaptive_tap_order", "probe_interval_ms") + DecisionRules.SCHEMA15_FLAGS

        /** The re-warm, the aim memo and the id path (schema 17, Gemini 279 #35 #39): an older package goes without them as before. */
        val SCHEMA17_KEYS = setOf("rewarm_idle_ms", "aim_memo_ms", "direct_id_path", "trip.petra_go_online", "trip.jeeny_go_online")
        /** The built-in aim memo (TouchAim.Memo): the click retries' spacing, so a retry of the same offer reads nothing again. */
        const val AIM_MEMO_MS = 300L

        /** The notification path's switch and wait (schema 11): a policy using one is never served to older phones. */
        val SCHEMA11_KEYS = setOf("notification_accept", "notif_grace_ms")
        /** The built-in wait of an offer read from Jeeny's notification for its floating window. */
        const val NOTIF_GRACE_MS = 700L
        /** Skipping the waits that cannot change a decision (schema 12): a policy using it is never served to older phones. */
        val SCHEMA12_KEYS: Set<String> = DecisionRules.SCHEMA12_FLAGS + setOf("retake_after_ms", "retakes")
        /**
         * The built-in early retake is off (owner 2026-11-19: no tap whose need is not proven): a card may stay in front a
         * moment after an accept that took, and a second tap on it is not wanted. It is switched on remotely once a real
         * phone has shown how Jeeny's card looks after a taken accept; until then only a card still in front when the
         * confirmation window ends is tapped again (OfferFlow.onWatchdog).
         */
        const val RETAKE_AFTER_MS = 0L
        const val RETAKES = 2L

        /**
         * Keys a schema added that an older engine package may go without: it never reads them (schema 11: the notification
         * path runs on the phone), or without them it does what it did before (schema 12: it waits as it always did).
         * Only these may be left out of a policy for an older package ([forPackage]).
         */
        private val PHONE_ONLY_KEYS: Map<Int, Set<String>> = mapOf(11 to SCHEMA11_KEYS, 12 to SCHEMA12_KEYS, 13 to emptySet(), 14 to SCHEMA14_KEYS,
            15 to SCHEMA15_KEYS, 17 to SCHEMA17_KEYS)

        /**
         * The raw policy [raw] for an engine package that reads [packageSchema] and below. The package parses the policy
         * with the engine it was built from, and refused a newer schema as a whole («bad_policy»), so one phone-only key
         * would have shut every older package out. The phone-only keys of the newer schemas are left out and the schema
         * lowered; a policy with any other newer part is passed as it is, and the package still refuses it.
         */
        fun forPackage(raw: String, packageSchema: Int): String = runCatching {
            // The served policy: {"version", "body": {"schema", …}} as [parse] reads it.
            val wrapper = kotlinx.serialization.json.Json.parseToJsonElement(raw) as? JsonObject ?: return raw
            val body = wrapper["body"] as? JsonObject ?: return raw
            val schema = (body["schema"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return raw
            if (schema <= packageSchema) return raw
            val newer = (packageSchema + 1..schema)
            if (newer.any { it !in PHONE_ONLY_KEYS }) return raw
            val drop = newer.flatMap { PHONE_ONLY_KEYS.getValue(it) }.toSet()
            // A package before schema 13 refuses a profile with «exclude»: it reads that screen with its built-in reader
            // instead (the profile left out, never changed into another one).
            val kept = if (packageSchema < 13) (body["profiles"] as? kotlinx.serialization.json.JsonArray)?.let { all ->
                kotlinx.serialization.json.JsonArray(all.filterNot { p -> (p as? JsonObject)?.values.orEmpty().any { (it as? JsonObject)?.containsKey("exclude") == true } })
            } else null
            // Wherever it stands (audit 10 UPG-10): a top-level key, or one inside any section (lists included), so a
            // phone-only key a later schema puts in another section never shuts the older package out.
            val out = body.filterKeys { it !in drop }.toMutableMap()
            for ((part, value) in body) {
                val section = value as? JsonObject ?: continue
                if (part !in drop) out[part] = JsonObject(section.filterKeys { it !in drop })
            }
            if (kept != null) out["profiles"] = kept
            out["schema"] = JsonPrimitive(packageSchema)
            JsonObject(wrapper + ("body" to JsonObject(out))).toString()
        }.getOrDefault(raw)

        /** The engine package's limits (schema 10), the server's spec "code" word for word. */
        val CODE_MODES = listOf("shadow", "live")
        val CODE_API = 1..99
        val CODE_VERSION = 1..1_000_000
        const val CODE_MAX_URL = 300
        const val CODE_MAX_SIG = 200
        private val HEX64 = Regex("^[0-9a-f]{64}$")
        private val BASE64 = Regex("^[A-Za-z0-9+/]+={0,2}$")

        /** "code": exactly its six keys, an https link to a .js file, a SHA-256 and a base64 signature. */
        private fun parseCode(el: kotlinx.serialization.json.JsonElement, errors: MutableList<String>): EngineCodeRef? {
            val o = el as? JsonObject ?: run { errors += "code"; return null }
            val keys = setOf("version", "api", "url", "sha256", "sig", "mode")
            if (o.keys != keys) { errors += "code:keys"; return null }
            val version = (o["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            val api = (o["api"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            val url = (o["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val sha = (o["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val sig = (o["sig"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val mode = (o["mode"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val before = errors.size
            if (version == null || version !in CODE_VERSION) errors += "code:version"
            if (api == null || api !in CODE_API) errors += "code:api"
            if (url == null || url.length > CODE_MAX_URL || !url.startsWith("https://") || !url.endsWith(".js") || url.any { it.isWhitespace() }) errors += "code:url"
            if (sha == null || !HEX64.matches(sha)) errors += "code:sha256"
            if (sig == null || sig.length > CODE_MAX_SIG || !BASE64.matches(sig)) errors += "code:sig"
            if (mode == null || mode !in CODE_MODES) errors += "code:mode"
            return if (errors.size == before) EngineCodeRef(version!!, api!!, url!!, sha!!, sig!!, mode!!) else null
        }
        const val MAX_FIXED_MINUTES = 60
        const val MAX_PHRASES = 20
        const val MAX_PHRASE_MINUTES = 120

        /** Timing keys with their bounds (ms); the server checks the same (0031, contract test). */
        val TIMING_BOUNDS: Map<String, LongRange> = linkedMapOf(
            "post_accept_timeout_ms" to 3000L..15000L,
            "same_ride_cooldown_ms" to 500L..10000L,
            "post_click_suppress_ms" to 1000L..10000L,
            "global_click_cooldown_ms" to 50L..2000L,
            "late_capture_delay_ms" to 0L..300L,
            "turbo_same_offer_ms" to 100L..2000L,
            "price_hold_ms" to 0L..400L,
            "bolt_price_hold_ms" to 0L..400L,
            "click_retry_gap_ms" to 40L..200L,
            "click_retry_window_ms" to 0L..1000L,
            "bolt_click_retry_window_ms" to 0L..1500L,
            "subtree_parse_budget_ms" to 5L..100L,
            "probe_budget_ms" to 5L..60L,
            "booked_read_idle_budget_ms" to 10L..200L,
            "late_capture_budget_ms" to 20L..300L,
            "min_tap_hold_ms" to 20L..200L,
            "semantic_cap_ms" to 50L..1000L,
            "notif_grace_ms" to 0L..3000L,
            "retake_after_ms" to 0L..6000L,
            "retakes" to 0L..3L,
            "probe_interval_ms" to 0L..1000L,
            "rewarm_idle_ms" to 0L..3_600_000L,
            "aim_memo_ms" to 0L..1000L,
        )
        val REREAD_BOUNDS = 50L..2000L
        const val MAX_REREADS = 3

        private val SAMPLER_LISTS = listOf("jeeny.accept", "jeeny.strong_accept", "jeeny.reject", "jeeny.online",
            "jeeny.active_ride", "jeeny.time_words", "jeeny.currency")

        val SWITCHES = listOf("root_tap", "turbo", "partial_reread", "learned_id_fallback", "beside_reject_fallback",
            "missed_offer_watch", "paused_reminder", "post_click_retry", "split_fare", "trip_mode", "setup_moves", "notification_accept",
            "adaptive_tap_order", "direct_id_path")
        /** The switches a policy that does not name them leaves off (every other one is on unless named off). */
        val SWITCHES_OFF_BY_DEFAULT = setOf("direct_id_path")
        fun switchDefault(key: String): Boolean = key !in SWITCHES_OFF_BY_DEFAULT
        /** Switches older phones (schema 2 and below) refuse as unknown: a policy using one is schema 3. */
        val SCHEMA3_SWITCHES = setOf("post_click_retry")
        /** Lists, timings and switches older phones (schema 3 and below) refuse: a policy using one is schema 4. */
        val SCHEMA4_KEYS = setOf("setup.no_restrictions", "setup.background", "setup.background_text", "setup.auto_launch", "setup.autostart", "setup.vivo_power", "setup.quick_freeze", "setup.cleanup", "setup.never_sleeping", "setup.memory_excluded", "setup.app_launch", "setup.manual_sheet", "setup.battery_entry", "setup.battery_menu", "setup.apps_menu", "setup.picker", "setup.vivo_battery_menu", "setup.special_access", "setup.toolbox", "setup.main_menu", "setup.memory_menu", "trip.petra_go_offline", "trip.petra_confirm", "trip.petra_offline", "trip.petra_prompt", "trip.jeeny_available", "trip.jeeny_busy", "trip.jeeny_end", "trip.jeeny_offline", "trip.jeeny_menu", "maps.jeeny", "maps.petra", "maps.google", "maps.bolt_ids", "jeeny.earn_words", "jeeny.spoken_minutes", "bolt.net_words", "bolt.trip_length", "bolt.offer_evidence", "petra.card_ids", "petra.point_label_ids", "petra.point_subtitle_ids", "petra.pickup_labels", "petra.dropoff_labels", "price_hold_ms", "bolt_price_hold_ms", "click_retry_gap_ms", "click_retry_window_ms", "bolt_click_retry_window_ms", "split_fare", "trip_mode", "setup_moves")

        /** A word: 1-40 characters, no control characters, not only spaces. */
        fun wordOk(w: String): Boolean = w.length in 1..MAX_WORD && w.isNotBlank() && w.none { it.isISOControl() }

        /**
         * The policy in [o] ({"version", "body": {"lists", "timing", "switches"}}), or [Invalid] with
         * every reason. Unknown keys are refused too: a typo must never silently do nothing.
         */
        /**
         * The lowest schema [body] may declare: the highest «schema_needs_N» its own check finds at schema 1 (audit 21
         * NAIVE-02). One rule for the panel and the phones: the panel kept its own chain of conditions, to forget with
         * every new schema.
         */
        fun requiredSchema(body: JsonObject): Int {
            val probe = JsonObject(body + ("schema" to JsonPrimitive(1)))
            val errors = (parse(JsonObject(mapOf("version" to JsonPrimitive(1), "body" to probe))).exceptionOrNull() as? Invalid)?.errors.orEmpty()
            return errors.mapNotNull { Regex("""^schema_needs_(\d+)$""").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 1
        }

        fun parse(o: JsonObject): Result<EnginePolicy> {
            val errors = ArrayList<String>()
            val version = (o["version"] as? JsonPrimitive)?.intOrNull
            if (version == null || version < 1) errors += "version"
            val body = o["body"] as? JsonObject
            if (body == null) return Result.failure(Invalid(errors + "body"))
            for (k in body.keys) if (k !in setOf("schema", "lists", "timing", "switches", "reading", "tap", "profiles", "zones", "decision", "code")) errors += "unknown:$k"
            val schemaEl = body["schema"]
            val schema = if (schemaEl == null) 1 else (schemaEl as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            if (schema == null || schema !in 1..SCHEMA) errors += "schema"
            // A policy using a schema-2 part must say so, so the server never sends it to older phones.
            val usesSchema2 = body.containsKey("reading") ||
                ((body["lists"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA2_LISTS })
            if (usesSchema2 && schema != null && schema < 2) errors += "schema_needs_2"
            val usesSchema3 = (body["switches"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA3_SWITCHES }
            if (usesSchema3 && schema != null && schema < 3) errors += "schema_needs_3"
            val usesSchema4 = listOf("lists", "timing", "switches").any { part -> (body[part] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA4_KEYS } }
            if (usesSchema4 && schema != null && schema < 4) errors += "schema_needs_4"
            // Older phones refuse "tap" and "profiles" as unknown: a policy using them is schema 5.
            if (SCHEMA5_KEYS.any { body.containsKey(it) } && schema != null && schema < 5) errors += "schema_needs_5"
            // Older phones refuse "decision" as unknown: a policy using it is schema 6.
            val usesSchema6 = body.containsKey("decision") ||
                listOf("lists", "timing").any { part -> (body[part] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA6_KEYS } }
            if (usesSchema6 && schema != null && schema < 6) errors += "schema_needs_6"
            // Older phones refuse the semantic tap cap as an unknown timing: a policy using it is schema 7.
            val usesSchema7 = (body["timing"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA7_KEYS }
            if (usesSchema7 && schema != null && schema < 7) errors += "schema_needs_7"
            // Older phones refuse the place wait, the two rules and the street lists as unknown: a policy using one is schema 8.
            val usesSchema8 = (body["decision"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA8_KEYS } ||
                (body["lists"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA8_KEYS }
            if (usesSchema8 && schema != null && schema < 8) errors += "schema_needs_8"
            // Older phones refuse turbo's condition rule as unknown: a policy using it is schema 9.
            val usesSchema9 = (body["decision"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA9_KEYS }
            if (usesSchema9 && schema != null && schema < 9) errors += "schema_needs_9"
            // Older phones refuse "code" as unknown: a policy carrying an engine package is schema 10.
            if (body.containsKey("code") && schema != null && schema < 10) errors += "schema_needs_10"
            // Phones of schema 10 and below refuse the notification path's switch and wait: a policy using one is schema 11.
            val usesSchema11 = listOf("timing", "switches").any { part -> (body[part] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA11_KEYS } }
            if (usesSchema11 && schema != null && schema < 11) errors += "schema_needs_11"
            // Phones of schema 11 and below refuse the needless-wait rule: a policy using it is schema 12.
            val usesSchema12 = listOf("decision", "timing").any { part -> (body[part] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA12_KEYS } }
            if (usesSchema12 && schema != null && schema < 12) errors += "schema_needs_12"
            if (usesSchema13(body) && schema != null && schema < 13) errors += "schema_needs_13"
            val usesSchema14 = (body["tap"] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA14_KEYS }
            if (usesSchema14 && schema != null && schema < 14) errors += "schema_needs_14"
            val usesSchema15 = listOf("switches", "timing", "decision").any { part -> (body[part] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA15_KEYS } }
            if (usesSchema15 && schema != null && schema < 15) errors += "schema_needs_15"
            if (usesSchema16(body) && schema != null && schema < 16) errors += "schema_needs_16"
            val usesSchema17 = listOf("switches", "timing", "lists").any { part -> (body[part] as? JsonObject)?.keys.orEmpty().any { it in SCHEMA17_KEYS } }
            if (usesSchema17 && schema != null && schema < 17) errors += "schema_needs_17"
            val code = body["code"]?.let { el -> parseCode(el, errors) }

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
                    val ok: (String) -> Boolean = when (spec.kind) { Kind.ID -> { s -> ID.matches(s) }; Kind.PACKAGE -> { s -> packageOk(key, s) }; Kind.WORD -> ::wordOk }
                    if ((add + remove).any { !ok(it) }) { errors += "entry:$key"; continue }
                    // Removing everything would blind a reader: at least one built-in or added entry must stay.
                    // A list with no built-in entries (the extra ride-app packages) is empty by design: nothing is blinded
                    // there (audit M-12: a removal on it refused the whole policy on every phone).
                    if (spec.base.isNotEmpty() && Delta(add, remove).over(spec.base).isEmpty()) { errors += "empty:$key"; continue }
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
                // One source for every default: the Timing class itself.
                val d = Timing()
                timing = Timing(
                    rereadDelaysMs = rereads,
                    postAcceptTimeoutMs = num("post_accept_timeout_ms", d.postAcceptTimeoutMs),
                    sameRideCooldownMs = num("same_ride_cooldown_ms", d.sameRideCooldownMs),
                    postClickSuppressMs = num("post_click_suppress_ms", d.postClickSuppressMs),
                    globalClickCooldownMs = num("global_click_cooldown_ms", d.globalClickCooldownMs),
                    lateCaptureDelayMs = num("late_capture_delay_ms", d.lateCaptureDelayMs),
                    turboSameOfferMs = num("turbo_same_offer_ms", d.turboSameOfferMs),
                    priceHoldMs = num("price_hold_ms", d.priceHoldMs),
                    boltPriceHoldMs = num("bolt_price_hold_ms", d.boltPriceHoldMs),
                    clickRetryGapMs = num("click_retry_gap_ms", d.clickRetryGapMs),
                    clickRetryWindowMs = num("click_retry_window_ms", d.clickRetryWindowMs),
                    boltClickRetryWindowMs = num("bolt_click_retry_window_ms", d.boltClickRetryWindowMs),
                    subtreeParseBudgetMs = num("subtree_parse_budget_ms", d.subtreeParseBudgetMs),
                    probeBudgetMs = num("probe_budget_ms", d.probeBudgetMs),
                    bookedReadIdleBudgetMs = num("booked_read_idle_budget_ms", d.bookedReadIdleBudgetMs),
                    lateCaptureBudgetMs = num("late_capture_budget_ms", d.lateCaptureBudgetMs),
                    minTapHoldMs = num("min_tap_hold_ms", d.minTapHoldMs),
                    semanticCapMs = num("semantic_cap_ms", d.semanticCapMs),
                    notifGraceMs = num("notif_grace_ms", d.notifGraceMs),
                    retakeAfterMs = num("retake_after_ms", d.retakeAfterMs),
                    retakes = num("retakes", d.retakes),
                    probeIntervalMs = num("probe_interval_ms", d.probeIntervalMs),
                    rewarmIdleMs = num("rewarm_idle_ms", d.rewarmIdleMs),
                    aimMemoMs = num("aim_memo_ms", d.aimMemoMs),
                )
            }

            var switches = Switches()
            (body["switches"] ?: JsonObject(emptyMap())).let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "switches"; return@let }
                for (k in obj.keys) if (k !in SWITCHES) errors += "unknown_switch:$k"
                fun flag(key: String): Boolean {
                    val v = obj[key] ?: return switchDefault(key)
                    return (v as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: run { errors += "switch:$key"; true }
                }
                switches = Switches(flag("root_tap"), flag("turbo"), flag("partial_reread"), flag("learned_id_fallback"),
                    flag("beside_reject_fallback"), flag("missed_offer_watch"), flag("paused_reminder"), flag("post_click_retry"), flag("split_fare"), flag("trip_mode"), flag("setup_moves"),
                    flag("notification_accept"), flag("adaptive_tap_order"), flag("direct_id_path"))
            }

            var reading = Reading()
            body["reading"]?.let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "reading"; return@let }
                for (k in obj.keys) if (k !in READING_KEYS) errors += "unknown_reading:$k"
                var missing: MissingMinutes = MissingMinutes.Unknown
                obj["jeeny_missing_minutes"]?.let { v ->
                    val p = v as? JsonPrimitive
                    val n = p?.let(::wholeNumber)
                    missing = when {
                        p != null && p.isString && p.content == "skip" -> MissingMinutes.Skip
                        p != null && p.isString && p.content == "unknown" -> MissingMinutes.Unknown
                        n != null && n in 0..MAX_FIXED_MINUTES -> MissingMinutes.Fixed(n)
                        else -> { errors += "reading:jeeny_missing_minutes"; MissingMinutes.Unknown }
                    }
                }
                var passes = true
                obj["unknown_time"]?.let { v ->
                    val p = v as? JsonPrimitive
                    passes = when {
                        p != null && p.isString && p.content == "pass" -> true
                        p != null && p.isString && p.content == "fail" -> false
                        else -> { errors += "reading:unknown_time"; true }
                    }
                }
                val phrases = ArrayList<TimePhrase>()
                obj["jeeny_time_phrases"]?.let { v ->
                    val arr = v as? JsonArray
                    if (arr == null || arr.size > MAX_PHRASES) { errors += "reading:jeeny_time_phrases"; return@let }
                    for (item in arr) {
                        val o2 = item as? JsonObject
                        val text = (o2?.get("text") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                        val mins = (o2?.get("minutes") as? JsonPrimitive)?.let(::wholeNumber)
                        if (o2 == null || o2.keys.any { it !in setOf("text", "minutes") } || text == null || !wordOk(text) ||
                            mins == null || mins !in 0..MAX_PHRASE_MINUTES) { errors += "reading:jeeny_time_phrases"; break }
                        phrases += TimePhrase(text, mins)
                    }
                }
                reading = Reading(missing, passes, phrases)
            }

            var tap = TapRules()
            body["tap"]?.let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "tap"; return@let }
                for (k in obj.keys) if (k !in TAP_KEYS) errors += "unknown_tap:$k"
                val climb = obj["climb_hops"]?.let { v -> (v as? JsonPrimitive)?.let(::wholeNumber)?.takeIf { it in TapRules.CLIMB } ?: run { errors += "tap:climb_hops"; null } }
                val share = obj["max_target_share"]?.let { v ->
                    (v as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toDoubleOrNull()?.takeIf { it in TapRules.SHARE } ?: run { errors += "tap:max_target_share"; null }
                }
                val methods = obj["methods"]?.let { v ->
                    val m = strings(v)
                    if (m == null || m.isEmpty() || m.size > TapRules.METHODS.size || m.any { it !in TapRules.METHODS } || m.toSet().size != m.size) { errors += "tap:methods"; null } else m
                }
                val rootWrite = obj["root_write"]?.let { v ->
                    (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in RootTap.WRITES } ?: run { errors += "tap:root_write"; null }
                }
                val cycle = obj["cycle"]?.let { v ->
                    (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in TapRules.CYCLES } ?: run { errors += "tap:cycle"; null }
                }
                tap = TapRules(climb ?: TapRules().climbHops, share ?: TapRules().maxTargetShare, methods ?: TapRules.DEFAULT_METHODS,
                    rootWrite ?: RootTap.WRITE_SENDEVENT, cycle ?: TapRules.CYCLE_PHONE)
            }
            val profiles = if (body.containsKey("profiles")) ScreenProfile.parseAll(body["profiles"], errors) else emptyList()
            var zones = ZoneRules()
            body["zones"]?.let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "zones"; return@let }
                for (k in obj.keys) if (k !in ZONE_KEYS) errors += "unknown_zones:$k"
                val radius = obj["unknown_exclude_radius_km"]?.let { v ->
                    (v as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toDoubleOrNull()?.takeIf { it in ZONE_RADIUS } ?: run { errors += "zones:unknown_exclude_radius_km"; null }
                }
                val ttl = obj["verdict_ttl_ms"]?.let { v ->
                    (v as? JsonPrimitive)?.let(::wholeNumber)?.toLong()?.takeIf { it in ZONE_TTL } ?: run { errors += "zones:verdict_ttl_ms"; null }
                }
                val region = obj["region_deg"]?.let { v ->
                    (v as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toDoubleOrNull()?.takeIf { it in ZONE_REGION } ?: run { errors += "zones:region_deg"; null }
                }
                val order = obj["geocode_order"]?.let { v ->
                    val o = strings(v)
                    if (o == null || o.isEmpty() || o.any { it !in ZoneRules.GEOCODERS } || o.toSet().size != o.size) { errors += "zones:geocode_order"; null } else o
                }
                val corridor = obj["corridor_every_ms"]?.let { v ->
                    (v as? JsonPrimitive)?.let(::wholeNumber)?.toLong()?.takeIf { it in ZONE_CORRIDOR } ?: run { errors += "zones:corridor_every_ms"; null }
                }
                val d = ZoneRules()
                zones = ZoneRules(radius ?: d.unknownExcludeRadiusKm, ttl ?: d.verdictTtlMs, region ?: d.regionDeg, order ?: d.geocodeOrder, corridor ?: d.corridorEveryMs)
            }

            var decision = DecisionRules()
            body["decision"]?.let { el ->
                val obj = el as? JsonObject
                if (obj == null) { errors += "decision"; return@let }
                for (k in obj.keys) if (k !in DECISION_KEYS) errors += "unknown_decision:$k"
                val d = DecisionRules()
                val hold = obj["destination_hold_ms"]?.let { v ->
                    (v as? JsonPrimitive)?.let(::wholeNumber)?.toLong()?.takeIf { it in DESTINATION_HOLD } ?: run { errors += "decision:destination_hold_ms"; null }
                }
                fun flag(key: String): Boolean = obj[key]?.let { v ->
                    (v as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: run { errors += "decision:$key"; null }
                } ?: DecisionRules.FLAGS.getValue(key)
                val terms = obj["place_terms"]?.let { v -> placeTerms(v) ?: run { errors += "decision:place_terms"; null } }
                fun int(key: String, range: IntRange, default: Int): Int = obj[key]?.let { v ->
                    (v as? JsonPrimitive)?.let(::wholeNumber)?.takeIf { it in range } ?: run { errors += "decision:$key"; null }
                } ?: default
                val zoneHold = obj["zone_hold_ms"]?.let { v ->
                    (v as? JsonPrimitive)?.let(::wholeNumber)?.toLong()?.takeIf { it in ZONE_HOLD } ?: run { errors += "decision:zone_hold_ms"; null }
                }
                decision = DecisionRules(hold ?: d.destinationHoldMs, flag("keep_condition_reason"), flag("other_language"),
                    flag("other_language_whole_word"), flag("alias_without_location"), flag("bypass_needs_price"), terms ?: d.placeTerms,
                    int("max_holds", MAX_HOLDS, d.maxHolds), int("clock_tamper_hours", CLOCK_TAMPER_HOURS, d.clockTamperHours),
                    zoneHoldMs = zoneHold ?: d.zoneHoldMs, zoneHolds = int("zone_holds", ZONE_HOLDS_RANGE, d.zoneHolds),
                    unreadPricePasses = flag("unread_price_passes"), weakAcceptNotOffer = flag("weak_accept_not_offer"),
                    turboWaitsForEveryCondition = flag("turbo_waits_for_every_condition"),
                    skipNeedlessHolds = flag("skip_needless_holds"), threeValuedOr = flag("three_valued_or"))
            }

            return if (errors.isEmpty()) Result.success(EnginePolicy(version!!, lists, timing, switches, reading, tap, profiles, zones, decision, code))
            else Result.failure(Invalid(errors))
        }

        val READING_KEYS = setOf("jeeny_missing_minutes", "unknown_time", "jeeny_time_phrases")
        val TAP_KEYS = setOf("climb_hops", "max_target_share", "methods", "root_write", "cycle")
        val ZONE_KEYS = setOf("unknown_exclude_radius_km", "verdict_ttl_ms", "region_deg", "geocode_order", "corridor_every_ms")
        val ZONE_REGION = 0.2..3.0
        val ZONE_CORRIDOR = 30_000L..600_000L
        val ZONE_RADIUS = 1.0..50.0
        val ZONE_TTL = 0L..3_600_000L
        /** Parts phones of schema 4 and below refuse as unknown: a policy using one is schema 5. */
        val SCHEMA5_KEYS = setOf("tap", "profiles", "zones")
        /** Parts phones of schema 5 and below refuse as unknown: a policy using one is schema 6. */
        val SCHEMA6_KEYS = setOf("decision", "apps.jeeny_packages", "apps.bolt_packages", "apps.petra_packages", "subtree_parse_budget_ms", "probe_budget_ms", "booked_read_idle_budget_ms", "late_capture_budget_ms", "min_tap_hold_ms")
        /** Timings older phones (schema 6 and below) refuse: a policy using one is schema 7. */
        val SCHEMA7_KEYS = setOf("semantic_cap_ms")
        val DECISION_KEYS = setOf("destination_hold_ms", "place_terms", "max_holds", "clock_tamper_hours", "zone_hold_ms", "zone_holds") + DecisionRules.FLAGS.keys
        /** Parts phones of schema 7 and below refuse: a policy using one is schema 8. */
        val SCHEMA8_KEYS = setOf("zone_hold_ms", "zone_holds", "zones.street_words", "zones.son_words") + DecisionRules.SCHEMA8_FLAGS
        /** Parts phones of schema 8 and below refuse: a policy using one is schema 9. */
        val SCHEMA9_KEYS: Set<String> = DecisionRules.SCHEMA9_FLAGS
        val ZONE_HOLD = 0L..600L
        val ZONE_HOLDS_RANGE = 0..4
        val MAX_HOLDS = 0..4
        val CLOCK_TAMPER_HOURS = 1..72
        val DESTINATION_HOLD = 0L..600L
        const val MAX_PLACE_GROUPS = 40
        val PLACE_GROUP_SIZE = 2..6

        /** Groups of 2–6 words of 2–40 characters each, up to [MAX_PLACE_GROUPS]; null when any part is wrong. */
        private fun placeTerms(e: JsonElement): List<List<String>>? {
            val groups = e as? JsonArray ?: return null
            if (groups.size > MAX_PLACE_GROUPS) return null
            return groups.map { g ->
                val words = strings(g as? JsonArray ?: return null) ?: return null
                if (words.size !in PLACE_GROUP_SIZE || words.any { it.length < 2 || !wordOk(it) }) return null
                words
            }
        }

        /** A JSON number without a fraction or exponent, as an Int; null otherwise (strings too). */
        private fun wholeNumber(p: JsonPrimitive): Int? =
            if (p.isString || p.content.any { it == '.' || it == 'e' || it == 'E' }) null else p.content.toIntOrNull()

        private fun strings(e: JsonElement?): List<String>? = when (e) {
            null, is JsonNull -> emptyList()
            is JsonArray -> e.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }.map { it.trim() }
            else -> null
        }
    }
}
