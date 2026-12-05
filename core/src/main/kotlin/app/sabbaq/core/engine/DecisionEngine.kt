package app.sabbaq.core.engine

/** The reference engine `DecisionResult`. [reason] is null when the offer is accepted. */
data class Decision(
    val accept: Boolean,
    val matchedPrice: Boolean,
    val matchedTime: Boolean,
    val matchedDestination: Boolean,
    val reason: String?,
    val diagnostic: String? = null,
    /** Set by [DecisionEngine.conditions] when the driver's conditions passed to the zone stage, which runs on the phone. */
    val zoneStage: Boolean = false,
)

/**
 * The reference engine's decision (`C0798b9.process`, reference engine notes) for the filters Sabbaq
 * offers: price range, time-to-customer range, destination include/exclude keywords and
 * "ignore the time when the price is high", combined with AND/OR. A bound of 0 means no limit,
 * no enabled check means accept, and an unreadable value rejects only through the driver's
 * reject-on-unknown switches.
 */
object DecisionEngine {

    /** [isBolt] enables the rating and wait-&-save filters, which the reference engine applies to Bolt only. */
    fun decide(ride: ParsedRide, config: EngineConfig, isBolt: Boolean = false, zones: app.sabbaq.core.engine.zones.ZoneEngine? = null): Decision {
        // The remote engine decides the driver's conditions with the offer it read (ParsedRide.decided); the zone stage,
        // which needs the phone's location and place cache, runs here on either decision.
        val combined = ride.decided ?: conditions(ride, config, isBolt)
        if (!combined.zoneStage) return combined
        val diagnostic = combined.diagnostic
        val plain = combined.copy(zoneStage = false)
        if (zones == null || !config.zoneStageOn) return plain
        // A broken zone stage never rejects (an offer is accepted on a damaged list), but it is said: the diagnostic
        // names the error instead of passing for a clean pass.
        val zone = runCatching { zones.evaluate(ride, config, plain.accept, diagnostic) }.getOrElse { err ->
            val name = (err::class.simpleName ?: "error").lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(40)
            return plain.copy(diagnostic = "zone_stage_error:$name")
        }
        // The zone stage still runs on a rejected offer for its address lookups, but a price or time rejection keeps
        // its own reason: field telemetry blamed «destination unknown» for offers the price had turned down.
        if (!plain.accept && config.policy.decision.keepConditionReason) return plain
        zone.rejectReason?.let { return Decision(false, plain.matchedPrice, plain.matchedTime, plain.matchedDestination, it, zone.diagnostic) }
        return plain.copy(diagnostic = zone.diagnostic)
    }

    /** The driver's conditions without the zone stage; a result that reached the zone stage carries [Decision.zoneStage]. */
    fun conditions(ride: ParsedRide, config: EngineConfig, isBolt: Boolean = false): Decision {
        val price = ride.price
        val minutes = ride.minutes
        // The reader's unknown-minutes offer (an explicit accept word and a time hint, no fare needed without a price
        // condition) has its data: the conditions on unknown values sit out as for unknown minutes.
        val unknownMinutesOffer = ride.minutesSource == "unknown" && ride.acceptNode != null && !ride.isActiveRide
        if (price == null && minutes == null && !unknownMinutesOffer) return reject("no_ride_data_detected")
        // The farthest pickup (audit 32-04): a hard limit beside every other condition, «و» or «أو»; a card that prints
        // no distance is never turned down by it (rule 1.5).
        val km = ride.pickupKm
        if (config.pickupKmOn && km != null && km > config.maxPickupKm) return reject("failed_pickup_km")
        // The trip's profit (audit 33-09): a hard limit on what the card prints, never on what it does not.
        (ProfitabilityEngine.evaluate(ride, config) as? ProfitabilityEngine.Verdict.Rejected)?.let { return reject(it.reason) }
        // «Avoid similar offers» (audit 32-06): a range the driver chose to turn away, alone like the distance limit.
        if (config.avoidBands.isNotEmpty()) {
            AvoidanceBands.rejecting(config.avoidBands, price, minutes, app.sabbaq.core.Platform.nowMs())?.let { return reject("avoid_band_" + it.kind) }
        }
        val ambiguous = ride.addressAmbiguous

        val ratingOn = isBolt && config.ratingFilterEnabled && config.minRating > 0.0
        val waitSaveOn = isBolt && config.waitSaveFilterMode == WaitSaveMode.EXCLUDE
        if (!config.includeOn && !config.excludeOn && !config.zoneStageOn && config.paymentFilterMode == PaymentMode.ALL && !ratingOn && !waitSaveOn) {
            if (ambiguous && !config.snipingNoDest && price == null) return reject("no_dest_sniping_disabled")
            // A trip that earns past the rescue line passes the fare and time limits (Gemini 279 #269).
            val rescued = ProfitabilityEngine.highYield(ride, config)
            val priceOk = rescued || priceMatches(price, ambiguous, config)
            val timeOk = rescued || timeMatches(price, minutes, config)
            val checks = buildList {
                if (config.priceFilterOn) add("price" to priceOk)
                if (timeChecked(minutes, config)) add("time" to timeOk)
            }
            return combine(checks, config.logicMode, priceOk, timeOk, true, null, unread(config, price, null), config.policy.decision.threeValuedOr)
        }

        // Only an include rule with a word turns an unknown destination down (audit A1-09): include mode with no word
        // checks nothing, so it rejected every offer whose destination was not read.
        val strictInclude = config.includeActive && config.destIncludeRejectOnUnknown
        if (ambiguous && !config.snipingNoDest && (price == null || strictInclude)) return reject("no_dest_sniping_disabled")
        // «Reject the order when its destination cannot be read» rejects in include mode as it does in exclude mode;
        // it did nothing while sniping without a destination was on (the default).
        if (ambiguous && strictInclude) return Decision(false, false, false, false, "include_no_dest_safe_reject", "include_skipped_no_dest")

        paymentReason(ride.payment, ride.paymentSeen, config)?.let { return reject(it) }
        if (ratingOn) {
            val rating = ride.rating
            if (rating == null) { if (config.ratingRejectOnUnknown) return reject("rating_unknown_reject") }
            else if (rating < config.minRating) return reject("rating_below_min")
        }
        if (waitSaveOn && ride.waitAndSave) return reject("wait_save_filtered")

        var diagnostic: String? = null
        if (config.excludeOn) {
            // Prepared once per list, not on every frame (Gemini 279 #262).
            val keywords = CompiledKeywordSet.of(config.destExcludeKeywords)
            if (keywords.words.isNotEmpty()) {
                // An ambiguous read has no destination: its one address is the pickup, which no keyword may reject.
                var candidates = if (ambiguous) emptyList() else ride.addresses.ifEmpty { listOfNotNull(ride.destination?.takeIf { it.isNotBlank() }) }
                // Only the pickup's own line goes: a round trip to the same place left nothing to check (audit 08 UPG-05).
                if (ride.pickup != null && candidates.size >= 2) {
                    val at = candidates.indexOf(ride.pickup)
                    if (at >= 0) candidates = candidates.filterIndexed { i, _ -> i != at }
                }
                if (candidates.isNotEmpty()) {
                    val hit = candidates.any { address -> keywordHit(fold(address), keywords, config.policy.decision) }
                    if (hit) {
                        return Decision(false, priceMatches(price, ambiguous, config), timeMatches(price, minutes, config),
                            false, "dest_excluded")
                    }
                } else if (config.destExcludeRejectOnUnknown) {
                    return Decision(false, false, false, false, "exclude_no_dest_safe_reject", "exclude_skipped_no_dest")
                } else {
                    diagnostic = "exclude_skipped_no_dest"
                }
            }
        }

        val rescued = ProfitabilityEngine.highYield(ride, config)
        val priceOk = rescued || priceMatches(price, ambiguous, config)
        val timeOk = rescued || timeMatches(price, minutes, config)
        val destinationOk = if (!config.includeOn || ambiguous) {
            true
        } else {
            val destination = ride.destination
            val wanted = CompiledKeywordSet.of(config.destKeywords)
            when {
                // An empty destination is one Sabbaq did not read: it rejects only when the driver asked (audit 08 UPG-05).
                destination.isNullOrBlank() -> !config.destIncludeRejectOnUnknown
                wanted.words.isEmpty() -> true
                else -> keywordHit(fold(destination), wanted, config.policy.decision)
            }
        }
        val checks = buildList {
            if (config.priceFilterOn) add("price" to priceOk)
            if (timeChecked(minutes, config)) add("time" to timeOk)
            if (config.includeActive) add("destination" to destinationOk)
        }
        return combine(checks, config.logicMode, priceOk, timeOk, destinationOk, diagnostic,
            unread(config, price, if (config.includeActive) ride.destination.orEmpty() else null), config.policy.decision.threeValuedOr).copy(zoneStage = true)
    }

    /**
     * The reference engine's payment filter: the other method rejects; unknown rejects only when asked to, and only when
     * the offer said something about its payment that Sabbaq could not settle ([seen]: both words on one card). An offer
     * that names no payment at all (Jeeny 24.1, Petra) is never refused for it (rule 1.5; owner 2026-11-24).
     */
    private fun paymentReason(payment: Payment, seen: Boolean, config: EngineConfig): String? = when (config.paymentFilterMode) {
        PaymentMode.ALL -> null
        PaymentMode.CASH -> when (payment) {
            Payment.CASH -> null
            Payment.CARD -> "payment_not_cash"
            Payment.UNKNOWN -> if (config.paymentRejectOnUnknown && seen) "payment_unknown_reject" else null
        }
        PaymentMode.CARD -> when (payment) {
            Payment.CARD -> null
            Payment.CASH -> "payment_not_card"
            Payment.UNKNOWN -> if (config.paymentRejectOnUnknown && seen) "payment_unknown_reject" else null
        }
    }

    /** The checks whose value Sabbaq did not read: the fare, and the destination when [destination] is given and blank. */
    private fun unread(config: EngineConfig, price: Double?, destination: String?): Set<String> = buildSet {
        if (config.priceFilterOn && price == null) add("price")
        if (destination != null && destination.isBlank()) add("destination")
    }

    private fun combine(
        checks: List<Pair<String, Boolean>>,
        mode: LogicMode,
        priceOk: Boolean,
        timeOk: Boolean,
        destinationOk: Boolean,
        diagnostic: String?,
        unread: Set<String> = emptySet(),
        threeValuedOr: Boolean = false,
    ): Decision {
        // What Sabbaq could not read (a fare, a destination) comes here as a check that passed, under OR as under AND
        // (owner 2026-11-13: a gap in Sabbaq never turns an offer down; the gap is fixed instead). With the policy's
        // «three_valued_or» an unread check sits out of OR: a read one must pass, and with none read the offer passes.
        val accept = when {
            checks.isEmpty() -> true
            mode == LogicMode.OR && threeValuedOr -> checks.filter { it.first !in unread }.let { read -> read.isEmpty() || read.any { it.second } }
            mode == LogicMode.OR -> checks.any { it.second }
            else -> checks.all { it.second }
        }
        val reason = if (accept) null else checks.filter { !it.second }.map { it.first }
            .let { if (it.isEmpty()) "conservative_ocr_reject" else "failed_" + it.joinToString("_") }
        return Decision(accept, priceOk, timeOk, destinationOk, reason, diagnostic)
    }

    /** Missing price passes only when the destination was ambiguous (the reader allowed it). */
    private fun priceMatches(price: Double?, ambiguous: Boolean, config: EngineConfig): Boolean = when {
        !config.priceFilterOn -> true
        price != null -> inRange(price, config.minPrice, config.maxPrice)
        // A fare Sabbaq could not read is Sabbaq's gap, not the driver's condition (owner 2026-11-13): it never
        // rejects or blocks an offer; the reader is fixed instead (failed_price.p-none-* shows where). The policy may
        // bring back the rule before it (schema 8, «unread_price_passes»).
        else -> config.policy.decision.unreadPricePasses || ambiguous
    }

    private fun timeMatches(price: Double?, minutes: Int?, config: EngineConfig): Boolean {
        // Without a price above zero the bypass would skip the time condition for every offer.
        val bypass = config.bypassTimeEnabled && (config.bypassTimePrice > 0.0 || !config.policy.decision.bypassNeedsPrice) &&
            price != null && price >= config.bypassTimePrice &&
            // Up to the driver's ceiling (audit 32-04): a high fare forty minutes away is still forty minutes away.
            (config.bypassTimeMaxMinutes <= 0 || minutes == null || minutes <= config.bypassTimeMaxMinutes)
        if (bypass || !config.timeFilterOn) return true
        if (minutes == null && config.policy.reading.unknownTimePasses) return true
        return inRange(minutes, config.minTime, config.maxTime)
    }

    /**
     * Whether the time condition takes part in the decision. Unknown minutes neither reject nor
     * approve (owner's rule: missing data never rejects): the condition simply sits out, so with
     * OR logic the other conditions decide alone and an unknown time can never accept an offer.
     * A policy with "unknown_time": "fail" restores the reference engine (unknown fails a bound).
     */
    private fun timeChecked(minutes: Int?, config: EngineConfig): Boolean =
        config.timeFilterOn && (minutes != null || !config.policy.reading.unknownTimePasses)

    /** The reference engine `b9.dispatch`: 0 = unbounded; a missing value fails only a bounded range. */
    fun inRange(value: Double?, min: Double, max: Double): Boolean {
        if (min <= 0.0 && max <= 0.0) return true
        value ?: return false
        return (min <= 0.0 || value >= min) && (max <= 0.0 || value <= max)
    }

    /** The reference engine `b9.handler`, the integer variant used for minutes. */
    fun inRange(value: Int?, min: Int, max: Int): Boolean {
        if (min <= 0 && max <= 0) return true
        value ?: return false
        return (min <= 0 || value >= min) && (max <= 0 || value <= max)
    }

    /** The driver's keywords, folded, as typed. */
    /** What separates the words of a driver's list: an Arabic keyboard writes «،» and «؛» (audit 08 UPG-02). */
    val LIST_SEPARATORS = charArrayOf(',', '،', ';', '؛', '\n', '\r')

    fun keywords(csv: String): List<String> = csv.split(*LIST_SEPARATORS).map(::fold).filter { it.isNotBlank() }.distinct()

    /**
     * True when the folded address [folded] holds one of [keywords] anywhere, as the reference engine matches them,
     * or the other-language form of a known place word as whole words ([BilingualTerms]); [rules] can turn either
     * part back remotely.
     */
    fun keywordHit(folded: String, keywords: List<String>, rules: EnginePolicy.DecisionRules = EnginePolicy.DEFAULT.decision): Boolean =
        hit(folded, keywords, keywords.map(::spaced), keywords.any { k -> k.any(::separator) }, rules)

    /** [keywordHit] over a list prepared once ([CompiledKeywordSet], Gemini 279 #262). */
    fun keywordHit(folded: String, keywords: CompiledKeywordSet, rules: EnginePolicy.DecisionRules = EnginePolicy.DEFAULT.decision): Boolean =
        hit(folded, keywords.words, keywords.spacedWords, keywords.anySeparator, rules)

    private fun hit(folded: String, keywords: List<String>, spacedKeywords: List<String>, keywordSeparator: Boolean,
                    rules: EnginePolicy.DecisionRules): Boolean {
        if (folded.isBlank() || keywords.isEmpty()) return false
        if (keywords.any { it in folded }) return true
        // A hyphen, underscore or slash between words is a space (audit 08 UPG-06: «al olaya» missed «Al-Olaya»).
        if (keywordSeparator || folded.any(::separator)) {
            val plain = spaced(folded)
            if (spacedKeywords.any { it in plain }) return true
        }
        if (!rules.otherLanguage) return false
        val spaced = " " + BilingualTerms.words(folded) + " "
        return keywords.any { k ->
            (rules.terms.expand(k) - k).any { if (rules.otherLanguageWholeWord) BilingualTerms.wholeWordIn(spaced, it) else it in folded } ||
                (rules.otherLanguageWholeWord && rules.terms.compoundIn(spaced, k))
        }
    }

    private fun separator(c: Char): Boolean = c == '-' || c == '_' || c == '/' || c == '–'

    internal fun isSeparator(c: Char): Boolean = separator(c)

    internal fun spacedForm(s: String): String = spaced(s)

    private fun spaced(s: String): String =
        s.map { if (separator(it)) ' ' else it }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * The reference engine's destination text folding (`AbstractC2709uC.connect`): Latin digits, one alef,
     * ta marbuta as ha, one ya, Persian kaf as kaf, waw hamza as waw, diacritics, tatweel and
     * bare hamza removed, lower case, single spaces.
     */
    fun fold(raw: String?): String = FastTextNorm.fold(raw)

    /** What [fold] does to a letter other than a space or its case: a digit, letter form or mark it changes or drops. */
    internal fun foldChanges(c: Char): Boolean =
        c in '٠'..'٩' || c in '۰'..'۹' || c == 'أ' || c == 'إ' || c == 'آ' || c == 'ٱ' || c == 'ٲ' || c == 'ٳ' ||
            c == 'ة' || c == 'ى' || c == 'ئ' || c == 'ی' || c == 'ک' || c == 'ؤ' ||
            c in 'ً'..'ٕ' || c == 'ٰ' || c == 'ـ' || c == 'ء' ||
            c in '\u200b'..'\u200f' || c == '\u061c' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' || c == '\ufeff'

    /** The folding itself, over text whose presentation forms are letters already (Gemini 279 #102). */
    internal fun foldLetters(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val c = if (ch.isWhitespace()) ' ' else ch.lowercaseChar()
            when {
                c == ' ' -> if (sb.isNotEmpty() && sb[sb.length - 1] != ' ') sb.append(' ')
                c in '٠'..'٩' -> sb.append('0' + (c - '٠'))
                c in '۰'..'۹' -> sb.append('0' + (c - '۰'))
                c == 'أ' || c == 'إ' || c == 'آ' || c == 'ٱ' || c == 'ٲ' || c == 'ٳ' -> sb.append('ا')
                c == 'ة' -> sb.append('ه')
                c == 'ى' || c == 'ئ' || c == 'ی' -> sb.append('ي')
                c == 'ک' -> sb.append('ك')
                c == 'ؤ' -> sb.append('و')
                c in 'ً'..'ٕ' || c == 'ٰ' || c == 'ـ' || c == 'ء' -> Unit
                // Invisible direction and width marks a ride app writes into addresses (a right-to-left mark before «المطار»): they made a
                // word the driver typed miss the same address (audit A1-09).
                c in '\u200b'..'\u200f' || c == '\u061c' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' || c == '\ufeff' -> Unit
                else -> sb.append(c)
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.setLength(sb.length - 1)
        return sb.toString()
    }

    private fun reject(reason: String) = Decision(false, false, false, false, reason)
}
