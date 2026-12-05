package app.sabbaq.core.engine

/**
 * Reads Jeeny's offer notification (the floating offer the ride app posts when the driver is in
 * another app, or the screen is off or locked and it has no overlay window: its `offerNotification`
 * with the accept and reject actions). The reader is text only — there is no node tree — so it uses
 * the same lexicon and number rules as [JeenyScreenReader] on the notification's lines.
 *
 * The notification carries the service type and the time to the customer in its title, the fare in
 * its content, and upsell lines in its big text; it never carries the destination (24.1.0), so every
 * offer read here is [ParsedRide.addressAmbiguous]. A driver whose destination condition cannot be
 * met blind is handled by [DecisionEngine] exactly as an ambiguous window read is: it passes only
 * when the driver accepts unknown destinations, and rejects when they chose «reject when unknown».
 *
 * The accept control is the notification's own accept action, fired by the service; the reader never
 * returns a node to tap. The offer notification is told apart from Jeeny's other notifications by the
 * service (its own notification id and its accept/reject actions), so a line that mentions a trip or
 * a network error still turns the read into no offer here, but the usual signal is a fare and an ETA.
 */
class JeenyNotificationReader(private val config: EngineConfig) {
    /**
     * Why the last [read] returned null: "not_offer_screen" (a trip or online line: not an offer), or
     * "no_data" (an offer notification whose fare and time could not be read: a learning sample).
     * [lastMissDetail] mirrors the screen reader's «p=,m=,a=,…» so the missed-offer watch and the
     * learning samples read it the same way.
     */
    var lastMiss: String? = null
        private set
    var lastMissDetail: String? = null
        private set

    /**
     * What an offer the last [read] returned still lacked while the notification spoke of it: "no_minutes" (a time hint
     * but no minutes), "no_price" (a currency word but no fare), else null. A new wording of the time or the fare is
     * exactly such a line, so the service sends it as a learning sample.
     */
    var lastGap: String? = null
        private set

    private val lex = config.lexicon()

    /**
     * The offer the notification describes, or null with [lastMiss] set. [lines] are the title, the
     * content text and the big-text lines, in that order; blank lines are ignored.
     */
    fun read(lines: List<String>): ParsedRide? {
        lastMiss = null
        lastMissDetail = null
        lastGap = null
        val reading = config.policy.reading
        val phrases = reading.jeenyTimePhrases.map { it.text.lowercase() to it.minutes } +
            config.policy.list("jeeny.spoken_minutes").map { it.lowercase() to 1 }
        val earnWords = config.policy.words("jeeny.earn_words")

        var minutes: Int? = null
        var minutesSource = ""
        var timeHintSeen = false
        var price: Double? = null
        var priceSource = ""
        var currencyLessPrice: Double? = null
        var currencyLessDecimals = -1
        var currencySeen = false
        // The number on Jeeny's earnings line («ستربح 25.50»): the fare itself, with or without a currency (audit M-4).
        var earnedPrice: Double? = null
        var activeRide = false
        var online = false

        for (raw in lines) {
            val norm = JeenyLexicon.latinDigits(raw.trim())
            if (norm.isBlank()) continue
            val lower = norm.lowercase()

            // A trip or online line means this is not an offer notification, whatever the service passed.
            if (!activeRide && lex.activeRide.found(norm)) activeRide = true
            if (!online && JeenyScreenReader.onlineLine(lex.online.found(norm), norm)) online = true
            if (!currencySeen && lex.currency.found(norm)) currencySeen = true

            // The ETA to the customer, «يبعد N دقائق» / «N mins away»: the same rule as the card's pickup time.
            val hinted = lex.timeHints.any { it in lower }
            if (hinted) timeHintSeen = true
            if (minutes == null && (hinted || lex.hasTimeExtra)) {
                lex.time.group(norm, 1)?.toIntOrNull()?.let { minutes = it; minutesSource = "read" }
            }
            // A time said in words, when no number was read.
            if (minutes == null && phrases.isNotEmpty()) {
                phrases.firstOrNull { (text, _) -> text in lower }?.let { (_, value) -> minutes = value; minutesSource = "phrase" }
            }

            // The fare: a number next to a currency mark first, exactly as the screen reader marks it.
            if (price == null) {
                val isTime = minutes != null && minutesSource == "read" && lex.time.found(norm)
                // A number next to a currency mark is never the minutes: taken from a time line too (audit A1-08).
                val marked = JeenyLexicon.priceAmount(norm)
                if (marked != null && marked in 0.1..800.0) {
                    price = marked
                    priceSource = "cur"
                } else if (!isTime) {
                    if (norm.length < 24) {
                        // A bare number on a line that showed a currency word elsewhere: the weakest fare, kept only
                        // when nothing marked is found (Jeeny prepends the symbol, so this is a rare fallback).
                        val hasDigit = norm.any { it in '0'..'9' }
                        if (hasDigit && !lex.unit.found(norm) && !JeenyLexicon.LEADING_DISTANCE.found(lower) && !lex.time.found(norm)) {
                            val digits = JeenyLexicon.firstNumber(norm)
                            val value = JeenyLexicon.amount(digits)
                            val decimals = JeenyLexicon.decimalsOf(digits)
                            val earning = SplitFare.isEarning(lower, earnWords)
                            if (earning && earnedPrice == null && value != null && value in 0.5..500.0) earnedPrice = value
                            if (value != null && value in 0.5..500.0 && (minutes == null || value != minutes!!.toDouble()) &&
                                (earning || currencyLessPrice == null || decimals > currencyLessDecimals)
                            ) {
                                currencyLessDecimals = decimals
                                currencyLessPrice = value
                            }
                        }
                    }
                }
            }
        }

        if (activeRide || online) {
            lastMiss = "not_offer_screen"
            lastMissDetail = detail(price != null || currencySeen, minutes != null, timeHintSeen)
            return null
        }

        val finalPrice = price ?: earnedPrice ?: if (currencySeen) currencyLessPrice else null
        val finalSource = when {
            price != null -> priceSource
            finalPrice != null -> "bare"
            else -> ""
        }
        if (minutes != null || finalPrice != null) {
            lastGap = when {
                minutes == null && timeHintSeen -> "no_minutes"
                finalPrice == null && currencySeen -> "no_price"
                else -> null
            }
            return ParsedRide(
                price = finalPrice,
                minutes = minutes,
                destination = null,
                acceptNode = null,
                addressAmbiguous = true,
                minutesSource = minutesSource,
                priceSource = finalSource,
                provider = "jeeny",
            )
        }
        // The service passes only a notification with Jeeny's accept and reject actions: one whose fare and ETA could not
        // be read is an offer the reader must learn, never «not an offer».
        lastMiss = "no_data"
        lastMissDetail = detail(currencySeen, minutes = false, timeHint = timeHintSeen)
        return null
    }

    /** The screen reader's miss detail shape, so the missed-offer watch and samples read it the same way. */
    private fun detail(sawPrice: Boolean, minutes: Boolean, timeHint: Boolean): String =
        "p=${if (sawPrice) 1 else 0},m=${if (minutes) 1 else 0},a=1,src=notif,th=${if (timeHint) 1 else 0}"

    companion object {
        /**
         * Whether a notification action button is the accept control, by its (localized) title: an explicit accept word,
         * or a weak one as a whole word, never a reject or a rule line. Used to tell the offer notification from Jeeny's
         * others and to pick the action the service fires; pure, so it is tested without Android.
         */
        fun isAcceptAction(title: String?, config: EngineConfig): Boolean {
            val lex = config.lexicon()
            val norm = JeenyLexicon.latinDigits(title?.trim().orEmpty())
            if (norm.isBlank()) return false
            return (lex.strongAccept.found(norm) || (lex.accept.found(norm) && lex.acceptWholeWord.found(norm))) &&
                !lex.reject.found(norm) && !lex.rule.found(norm)
        }

        /** Whether a notification action button is the reject control, by its title. */
        fun isRejectAction(title: String?, config: EngineConfig): Boolean {
            val norm = JeenyLexicon.latinDigits(title?.trim().orEmpty())
            return norm.isNotBlank() && config.lexicon().reject.found(norm)
        }
    }
}
