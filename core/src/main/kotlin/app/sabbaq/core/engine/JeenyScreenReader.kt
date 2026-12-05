package app.sabbaq.core.engine

/** The three resource ids learned from a successful read; later reads jump straight to them. */
data class LearnedOfferIds(val acceptId: String, val priceId: String, val timeId: String)

enum class Payment { UNKNOWN, CASH, CARD }

/** What one read of a ride-app screen produced (the reference engine `Ok`). */
data class ParsedRide(
    val price: Double? = null,
    val minutes: Int? = null,
    val destination: String? = null,
    /** The live node to tap: the very node that was read. */
    val acceptNode: UiNode? = null,
    /** Destination could not be told apart from the pickup (0 or 1 address, no label). */
    val addressAmbiguous: Boolean = false,
    val clickX: Int = 0,
    val clickY: Int = 0,
    val isActiveRide: Boolean = false,
    val addresses: List<String> = emptyList(),
    val pickup: String? = null,
    val payment: Payment = Payment.UNKNOWN,
    /**
     * Whether the offer said anything about its payment (a cash or a card word on it). An offer that says nothing is
     * not an «unknown» payment to refuse: Jeeny 24.1's offer card and Petra's never name one, so «reject if unknown»
     * refused every one of a driver's offers (owner 2026-11-24: Sabbaq's fault, not the driver's nor the app's).
     */
    val paymentSeen: Boolean = false,
    /** The bonus Jeeny shows beside the earnings («⃁ 5.31 مكافأة»), already added into [price]; null with none. */
    val bonus: Double? = null,
    /** Passenger rating; the reference engine reads it on Bolt only. */
    val rating: Double? = null,
    /** "Wait & save" / economy offer; the reference engine reads it on Bolt only. */
    val waitAndSave: Boolean = false,
    val acceptViewId: String? = null,
    val priceViewId: String? = null,
    val timeViewId: String? = null,
    val fromFastIds: Boolean = false,
    val aborted: Boolean = false,
    val nodesVisited: Int = 0,
    /** Centres (x, y px) of the offer map's markers, read only when a zone needs the direction. */
    val markers: List<IntArray> = emptyList(),
    /** Which accept word made the accept control (index in JeenyLexicon.ACCEPT), -1 when none. */
    val acceptWord: Int = -1,
    /** Which ride app the screen came from: "jeeny", "bolt" or "petra" (telemetry and the decision log). */
    val provider: String = "jeeny",
    /**
     * Where the fare came from: "cur" a number with its currency sign, "near" a number beside the
     * sign, "bare" a number without one (the weakest), "id" the learned fare view; "" unknown.
     */
    val priceSource: String = "",
    /**
     * Where the minutes came from: "read" a number on screen, "phrase" a time phrase of the
     * policy, "fixed" the policy's value for an offer without a number, "unknown" none (the offer
     * was taken with unknown minutes); "" when the reader does not say (Bolt, Petra, learned ids).
     */
    val minutesSource: String = "",
    /** The distance to the rider the card prints («يبعُد 1٫6كم», audit 32-04); null when it prints none. */
    val pickupKm: Double? = null,
    /** The trip's own minutes and km, where the card prints them (Bolt's trip-length row, audit 33-09). */
    val tripMinutes: Int? = null,
    val tripKm: Double? = null,
    /** The card says in words it has no destination («بدون وجهة»): nothing is drawn later, no wait for it (32-04). */
    val explicitNoDestination: Boolean = false,
    /** The live screen profile that read this offer (schema 5), whose follow-up taps run after the accept tap. */
    val profileId: String? = null,
    /** The driver's conditions as the remote engine decided them on this offer (DecisionEngine.decide uses it). */
    val decided: Decision? = null,
) {
    /** The reference engine's screen-offer hash: same values at the same tap point = same frame. */
    val screenHash: Int get() = identityHash(price, minutes, destination) * 31 * 31 + clickX * 31 + clickY

    /** The reference engine's offer identity (price, minutes, destination). */
    val identity: Int get() = identityHash(price, minutes, destination)

    companion object {
        fun identityHash(a: Any?, b: Any?, c: Any?): Int =
            (((a?.hashCode() ?: 0) * 31) + (b?.hashCode() ?: 0)) * 31 + (c?.hashCode() ?: 0)
    }
}

/**
 * Reads a Jeeny screen exactly as the reference engine's `Pk.provider` / `Pk.dispatch` do
 * (reference engine notes). A screen is an offer when it shows an accept control and the
 * time to the customer; the price is required only while the price filter is on, and missing
 * addresses never stop a read.
 */
class JeenyScreenReader(private val config: EngineConfig, private val uptimeMs: () -> Long) {
    /**
     * Why the last [read] returned null, for the acceptance funnel: "not_offer_screen" (no offer
     * signal at all), "online_screen", or the missing piece of an offer that was half seen:
     * "no_accept", "no_minutes", "no_price". [lastMissDetail] says what was seen (p, m, a = 0/1,
     * n = nodes read, cap = node limit hit).
     */
    var lastMiss: String? = null
        private set
    var lastMissDetail: String? = null
        private set

    private val lex = config.lexicon()
    private val switches = config.policy.switches
    private val learnedIds: Set<String> = config.acceptViewIdsExtra.split(*DecisionEngine.LIST_SEPARATORS).map { it.trim().lowercase() }
        .filter(app.sabbaq.core.SharedLexicon::validId).toSet()

    /** Learned-id shortcut (`Pk.dispatch`): three lookups instead of a tree walk. */
    fun readByLearnedIds(root: UiNode, ids: LearnedOfferIds): ParsedRide? {
        if (config.needsFullTree) return null
        var accept: UiNode? = null
        var cx = 0
        var cy = 0
        var strong = false
        for (node in runCatching { root.findByViewId(ids.acceptId) }.getOrDefault(emptyList())) {
            val label = JeenyLexicon.latinDigits(labelOf(node).trim())
            // The full read's rules: «عرض الاتجاهات» or a trip's «تأكيد» under the same view id is no accept control.
            if (label.isEmpty() || !isAcceptLabel(label) || !node.isEnabledSafe()) continue
            val b = node.bounds()
            if (b.right - b.left > 0 && b.bottom - b.top > 0) {
                accept = node; cx = b.centerX; cy = b.centerY
                strong = lex.strongAccept.found(label)
                break
            }
        }
        accept ?: return null
        // On a trip screen only an explicit accept word makes an offer (as the full read); the full read decides it.
        // Under Jeeny's offer screen tag the button is an offer's whatever its word (Gemini 279 #39): no walk of the screen.
        if (!strong && !OfferRootLocator.underJeenyOffer(accept) && activeRideShown(root)) return null
        val minutes = runCatching { root.findByViewId(ids.timeId) }.getOrDefault(emptyList()).firstNotNullOfOrNull { node ->
            lex.time.group(JeenyLexicon.latinDigits(labelOf(node).trim()), 1)?.toIntOrNull()
        } ?: return null
        val price = runCatching { root.findByViewId(ids.priceId) }.getOrDefault(emptyList()).firstNotNullOfOrNull { node ->
            JeenyLexicon.priceAmount(JeenyLexicon.latinDigits(labelOf(node).trim()))
        }
        // Without a price bound the price is not needed to decide; with one, the full read finds it.
        if (price == null && config.priceFilterOn) return null
        return ParsedRide(
            price = price, minutes = minutes, acceptNode = accept, addressAmbiguous = true,
            clickX = cx, clickY = cy, acceptViewId = ids.acceptId, priceViewId = ids.priceId,
            timeViewId = ids.timeId, fromFastIds = true, priceSource = if (price != null) "id" else "",
        )
    }

    /**
     * Full breadth-first read (`Pk.provider`). [collectAddresses] is set by the late capture;
     * [hardDeadline] (uptime ms, 0 = none) ends the walk with what was found; [idleDeadline] and
     * [abort] end it as aborted only while nothing offer-like has been seen yet.
     */
    fun read(
        root: UiNode,
        screenHeight: Int,
        collectAddresses: Boolean = false,
        hardDeadline: Long = 0L,
        idleDeadline: Long = 0L,
        abort: app.sabbaq.core.AbortFlag? = null,
        /**
         * The re-reads of this half-read offer are over: a missing minutes number is really missing,
         * not drawn late, and the policy's rule for it may apply. Earlier reads stay a miss, so a
         * number that arrives a moment later still meets the driver's time condition.
         */
        minutesSettled: Boolean = false,
    ): ParsedRide? {
        val maxNodes = nodeCap(screenHeight)
        val priceFloor = (screenHeight * 0.3).toInt()
        val collect = collectAddresses || config.needsFullTree
        val addressWhenNoPrice = config.snipingNoDest && config.priceFilterOn
        val readPayment = config.paymentFilterMode != PaymentMode.ALL
        var cardSeen = false
        var bonus: Double? = null
        // The node the fare was read from: its row is looked at for a bonus not reached when the walk ends (Gemini 279 #99).
        var priceNode: UiNode? = null
        var cashSeen = false

        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        var aborted = false

        var price: Double? = null
        var fallbackPrice: Double? = null
        var fallbackDecimals = -1
        var currencyLessPrice: Double? = null
        var currencyLessDecimals = -1
        // A fare written with its earnings label in one text and no currency («ستربح 25.50», Gemini 279 #41).
        var labelledPrice: Double? = null
        var minutes: Int? = null
        var minutesSource = ""
        var minutesAnchored = false
        var pickupKm: Double? = null
        var noDestinationSaid = false
        // A time hint («يبعُد», «min», «away») on screen: the offer speaks about time even when no number is read.
        var timeHintSeen = false
        val reading = config.policy.reading
        val phrases = reading.jeenyTimePhrases.map { it.text.lowercase() to it.minutes } + config.policy.list("jeeny.spoken_minutes").map { it.lowercase() to 1 }
        val earnWords = config.policy.words("jeeny.earn_words")
        val fareNumbers = ArrayList<SplitFare.Spot>()
        val fareUnits = ArrayList<SplitFare.Spot>()
        val fareEarnings = ArrayList<SplitFare.Spot>()
        var accept: UiNode? = null
        var acceptFound = false
        var acceptStrong = false
        var acceptWord = -1
        var acceptLabelFare: Double? = null
        var reject: UiNode? = null
        var activeRide = false
        // The trip's «تفاصيل الطلب» page: a route («12 دقيقة (5 كم)») and «الاتجاهات», never an accept button.
        var tripDetails = false
        var online = false
        var currencySeen = false
        var clickX = 0
        var clickY = 0
        var acceptViewId: String? = null
        var learnedAccept: UiNode? = null
        var priceViewId: String? = null
        var timeViewId: String? = null
        val addresses = LinkedHashSet<String>()
        val wantMarkers = config.markersWanted
        val markers = LinkedHashSet<Long>()
        var pickupLabelled: String? = null
        var dropoffLabelled: String? = null
        var nextLabel = 0
        var addressSeen = false
        // Where each pickup / destination icon and each address line sit (audit 01 N-1): an icon belongs to the address on
        // its own line, whatever order the walk met them in (a deeper address text came after both icons, and the second
        // icon took the first address).
        val iconMarks = ArrayList<Pair<Int, Int>>()
        val addressMarks = ArrayList<Triple<String, Int, Int>>()
        // Jeeny 24.1.0 names its screens in the elements' descriptions (fleet samples 2026-11-15/16): the offer sheet
        // «ride_offer_screen_root» with «ride_offer_btn_accept», the passenger chat «chat_screen_root». The screen is
        // known by these before any word is read, so a chat's «عرض الترجمة» or «10 دقائق» is never an offer and an offer
        // whose button word is new is still one.
        var offerScreen = false
        var offerRoot: UiNode? = null
        // The nodes the walk reached under the named offer sheet (Gemini 279 #41): the walk comes down from the root, so
        // it knows what lies under the sheet without asking Android for any parent (each parent() is a call to the system).
        val underOffer = HashSet<UiNode>()
        var chatScreen = false
        // Another named screen of Jeeny's (help centre, messages, incentives, side menu, the home screen): see below.
        var otherScreen = false
        // The accept button was found but Jeeny has not enabled it yet: the card is still coming in, and a tap then is
        // ignored. Every «tap refused» sample shows it (4 of 4, against 3 of 77 cards read without a tap), and the offer
        // was taken again only after the 6 s confirmation window (39 taps in 14 days; owner 2026-12-04). The card is an
        // offer not drawn whole: read again at once, and tapped when Jeeny's redraw enables the button.
        var acceptNotReady = false
        var markedAccept: UiNode? = null
        var markedLabel: UiNode? = null

        while (queue.isNotEmpty() && visited < maxNodes) {
            val node = queue.removeFirst()
            visited++
            if (hardDeadline != 0L && (visited and 7) == 0 && uptimeMs() > hardDeadline) break
            if ((idleDeadline != 0L || abort != null) && minutes == null && price == null && fallbackPrice == null &&
                !acceptFound && reject == null && !activeRide
            ) {
                if (abort?.get() == true || (idleDeadline != 0L && uptimeMs() > idleDeadline)) {
                    aborted = true
                    break
                }
            }

            val rawText = node.text.orEmpty()
            val rawDescription = node.description.orEmpty()
            // Names are read from the description of an element with no text only: a text anyone can send (a chat
            // message «ride_offer_btn_accept») is never a name. The button counts only inside the named offer sheet.
            if (rawText.isBlank() && SCREEN_MARK.matches(rawDescription)) {
                when (rawDescription) {
                    OFFER_SCREEN -> if (offerRoot == null) { offerScreen = true; offerRoot = node }
                    CHAT_SCREEN -> chatScreen = true
                    OFFER_ACCEPT -> if (markedAccept == null && node.isEnabledSafe() && offerRoot?.let { node in underOffer || within(node, it) } == true) {
                        val target = ScreenProfiles.target(node, config.policy.tap.climbHops, config.policy.tap.maxTargetShare, screenHeight)
                        if (!target.isEnabledSafe()) acceptNotReady = true else {
                            markedLabel = node
                            markedAccept = target
                            // The named button is the offer's accept control, whatever word it shows: the walk may end on it
                            // as on a known word (audit H-5).
                            acceptFound = true
                        }
                    }
                    else -> if ("_screen" in rawDescription && !rawDescription.startsWith(OFFER_PREFIX)) otherScreen = true
                }
                // An element's name is no text: it is never read as a word, a fare or an address.
                enqueueChildren(node, queue, maxNodes, if (node == offerRoot || node in underOffer) underOffer else null)
                continue
            }
            val norm = JeenyLexicon.latinDigits((if (rawText.isBlank()) rawDescription else rawText).trim())
            if (norm.isNotBlank()) {
                if (rawText.isBlank() && rawDescription.isNotBlank()) {
                    val d = rawDescription.lowercase()
                    val label = when {
                        "destination" in d -> 2
                        "pick up" in d || "pickup" in d -> 1
                        else -> 0
                    }
                    if (label != 0) {
                        nextLabel = label
                        runCatching { node.bounds() }.getOrNull()?.let { b -> iconMarks += label to (b.top + b.bottom) / 2 }
                    }
                }
                val lower = norm.lowercase()
                if (readPayment) {
                    if (!cardSeen && lex.card.found(lower)) cardSeen = true
                    if (!cashSeen && lex.cash.found(lower)) cashSeen = true
                }
                val className = node.className.orEmpty()
                if ("TextureView" in className || "google map" in lower || "map marker" in lower) {
                    if (wantMarkers && "map marker" in lower) {
                        val b = node.bounds()
                        val w = b.right - b.left
                        val h = b.bottom - b.top
                        if (w in 1..400 && h in 1..600) markers += (b.centerX.toLong() shl 32) or (b.centerY.toLong() and 0xffffffffL)
                    }
                    enqueueChildren(node, queue, maxNodes, if (node == offerRoot || node in underOffer) underOffer else null)
                    continue
                }
                val disabled = !node.isEnabledSafe()
                if (!online && onlineStatus(norm)) online = true
                if (!activeRide && lex.activeRide.found(norm)) activeRide = true
                if (!tripDetails && (TRIP_DETAILS.any { it in lower } || (node.isClickable && lower.trim() in DIRECTIONS))) tripDetails = true

                var isTimeNode = false
                val hinted = lex.timeHints.any { it in lower }
                if (hinted && !disabled) timeHintSeen = true
                // The card's «يبعد N دقائق» is the pickup time; a bare «17 mins» read before it may be the map's trip label.
                val anchored = PICKUP_TIME_MARKS.any { lower.startsWith(it) } || lower.endsWith(" away")
                // The pickup line's distance («يبعُد 1٫6كم», 25 of 605 fleet samples in 30 days, 2026-11-30).
                if (pickupKm == null && anchored && !disabled) pickupKm = pickupDistanceKm(norm)
                if (!noDestinationSaid && NO_DESTINATION_MARKS.any { it in lower }) noDestinationSaid = true
                if ((minutes == null || (anchored && !minutesAnchored && minutesSource == "read")) && !disabled && (hinted || lex.hasTimeExtra)) {
                    val read = lex.time.group(norm, 1)?.toIntOrNull()
                    if (read != null) {
                        minutes = read
                        minutesAnchored = anchored
                        if (minutes != null) {
                            minutesSource = "read"
                            timeViewId = node.viewIdSafe()
                            isTimeNode = true
                        }
                    }
                }
                // The policy's time phrases: an exact text that stands for minutes, when no number was read.
                if (minutes == null && !disabled && phrases.isNotEmpty()) {
                    phrases.firstOrNull { (text, _) -> text in lower }?.let { (_, value) ->
                        minutes = value
                        minutesSource = "phrase"
                        timeViewId = node.viewIdSafe()
                        isTimeNode = true
                    }
                }

                if (!currencySeen && lex.currency.found(norm)) currencySeen = true

                // A bonus line («⃁ 5.31 مكافأة») is added to the earnings, never taken as them (owner 2026-11-24: the bonus
            // is paid on top of the fare; fleet cards 411/412 showed «ستربح ⃁ 12.75» with «⃁ 5.31 مكافأة»).
            val isBonus = !disabled && BONUS.found(norm)
            if (isBonus && bonus == null) JeenyLexicon.priceAmount(norm)?.takeIf { it in 0.1..800.0 }?.let { bonus = it }
            // A rating («4.95 ★») or a percentage («20%») is never a fare: with two decimals it beat a whole «25» (audit M-3).
            val badge = norm.any { it in BADGE_MARKS }
            if (price == null && !isTimeNode && !disabled && !isBonus && !badge && norm.length < 24) {
                    val hasDigit = norm.any { it in '0'..'9' }
                    val earning = SplitFare.isEarning(lower, earnWords)
                    if (labelledPrice == null && hasDigit && earning && !lex.currency.found(norm) && !lex.unit.found(norm) &&
                        !JeenyLexicon.LEADING_DISTANCE.found(lower) && !lex.time.found(norm)) {
                        JeenyLexicon.amount(JeenyLexicon.firstNumber(norm))?.takeIf { it in 0.5..500.0 && node.bounds().top > priceFloor }
                            ?.let { labelledPrice = it }
                    }
                    if (hasDigit && norm.length < 10 && !lex.currency.found(norm) && !earning && !lex.unit.found(norm) &&
                        !JeenyLexicon.LEADING_DISTANCE.found(lower) && !lex.time.found(norm)) {
                        val value = JeenyLexicon.amount(JeenyLexicon.firstNumber(norm))
                        val b = node.bounds()
                        if (value != null && value in 0.5..500.0 && b.top > priceFloor) fareNumbers += SplitFare.Spot(b.centerX, b.centerY, value)
                    } else if (!hasDigit && (lex.currency.found(norm) || earning)) {
                        val b = node.bounds()
                        (if (earning) fareEarnings else fareUnits) += SplitFare.Spot(b.centerX, b.centerY)
                    }
                }

                if (price == null && !isTimeNode && !disabled && !isBonus && !badge) {
                    if (!currencySeen && !lex.currency.found(norm) && '$' !in norm) {
                        if (norm.length < 10 && norm.any { it in '0'..'9' }) {
                            val raw = JeenyLexicon.firstNumber(norm)
                            val value = JeenyLexicon.amount(raw)
                            val decimals = JeenyLexicon.decimalsOf(raw)
                            if (value != null && value in 0.5..500.0 &&
                                !lex.unit.found(norm) &&
                                !JeenyLexicon.LEADING_DISTANCE.found(lower) &&
                                !lex.time.found(norm) &&
                                (minutes == null || value != minutes!!.toDouble()) &&
                                node.bounds().top > priceFloor &&
                                (currencyLessPrice == null || decimals > currencyLessDecimals)
                            ) {
                                currencyLessDecimals = decimals
                                currencyLessPrice = value
                            }
                        }
                    } else {
                        val marked = JeenyLexicon.priceAmount(norm)
                        if (marked != null && node.bounds().top > priceFloor) {
                            price = marked
                            priceViewId = node.viewIdSafe()
                        }
                        if (price == null) {
                            val digits = JeenyLexicon.firstNumber(norm)
                            val value = JeenyLexicon.amount(digits)
                            if (value != null && value > 0.0 && node.bounds().top > priceFloor) {
                                val hasCurrency = lex.currency.found(norm)
                                // A distance first («12 كم») is no fare, here as in the branch before a currency is seen (audit 01 M-3).
                                val unit = lex.unit.found(norm) || JeenyLexicon.LEADING_DISTANCE.found(lower)
                                val looksLikeTime = lex.time.found(norm) || (minutes != null && value == minutes!!.toDouble())
                                if (hasCurrency && !unit && !looksLikeTime && value in 0.1..800.0) {
                                    price = value
                                } else if (!unit && !looksLikeTime && norm.length < 10 && value in 0.5..500.0) {
                                    val decimals = JeenyLexicon.decimalsOf(digits)
                                    if (fallbackPrice == null || decimals > fallbackDecimals) {
                                        fallbackDecimals = decimals
                                        fallbackPrice = value
                                    }
                                }
                            }
                        }
                    }
                }

                // A line with the time and the fare together («يبعد 4 دقائق • 25.50 ر.س»): the time was taken above, and a
                // number next to a currency mark cannot be the minutes, so the fare is taken from it too (audit A1-08).
                if (price == null && isTimeNode && !disabled) {
                    JeenyLexicon.priceAmount(norm)?.takeIf { it in 0.1..800.0 && node.bounds().top > priceFloor }?.let {
                        price = it
                        priceViewId = node.viewIdSafe()
                    }
                }

                // A trip phrase ("عرض الاتجاهات") is never an accept control, even though "عرض" is an accept word.
                // A weak word counts only as a whole word: «معرض السيارات» as a destination read as the button and ended the read.
                val isAccept = isAcceptLabel(norm)
                val isReject = lex.reject.found(norm)

                val addressLike = !disabled && !isAccept && !isReject && isAddressCandidate(rawText, norm, lower)
                // An address line is evidence of an offer for the accept beside «reject» whether or not addresses are
                // collected: a driver with no destination rule collects none, and the icon accept was never found.
                if (addressLike) addressSeen = true
                if ((collect || (addressWhenNoPrice && price == null && fallbackPrice == null)) && addressLike) {
                    val address = rawText.trim()
                    addresses += address
                    if (iconMarks.isNotEmpty() || nextLabel != 0) runCatching { node.bounds() }.getOrNull()?.let { b ->
                        addressMarks += Triple(address, (b.top + b.bottom) / 2, (b.bottom - b.top).coerceAtLeast(1))
                    }
                    when (nextLabel) {
                        1 -> { if (pickupLabelled == null) pickupLabelled = address; nextLabel = 0 }
                        2 -> { if (dropoffLabelled == null) dropoffLabelled = address; nextLabel = 0 }
                    }
                }
                if (isReject && reject == null) reject = node
                // A button the fleet confirmed by its id, kept for when no accept word is on screen.
                if (learnedAccept == null && !isReject && !disabled && learnedIds.isNotEmpty() && switches.learnedIdFallback && node.isClickable &&
                    node.viewIdSafe()?.substringAfter(":id/")?.lowercase() in learnedIds
                ) learnedAccept = node

                // A weak word further down («عرض», «موافق») never replaces an explicit accept control.
                if (!isReject && !disabled && isAccept && (!acceptStrong || lex.strongAccept.found(norm))) {
                    // Jeeny's floating offer card is clickable and only opens the app (24.1.0): a target taller than
                    // the policy's share is the card, not the button, so the tap stays on the label itself (schema 5).
                    val target = ScreenProfiles.target(node, config.policy.tap.climbHops, config.policy.tap.maxTargetShare, screenHeight)
                    // The button Jeeny has not enabled yet ignores a tap: wait for its enabling redraw (see acceptNotReady).
                    if (!target.isEnabledSafe()) { acceptNotReady = true; enqueueChildren(node, queue, maxNodes, if (node == offerRoot || node in underOffer) underOffer else null); continue }
                    val own = node.bounds()
                    accept = target
                    clickX = own.centerX
                    clickY = own.centerY
                    acceptViewId = target.viewIdSafe()
                    acceptFound = true
                    acceptStrong = lex.strongAccept.found(norm)
                    acceptLabelFare = fareInAcceptLabel(norm)
                    acceptWord = lex.acceptWordIndex(lower)
                }
            }

            enqueueChildren(node, queue, maxNodes, if (node == offerRoot || node in underOffer) underOffer else null)

            // Only a fare next to a currency mark (or in the accept label) ends the walk: a bare number such as the rider's
            // «4.9» came before the real «35.00 SAR» and stopped the read there (audit A1-08). A driver whose conditions read
            // the payment or the map markers has the screen walked to its node cap, so a later badge is not missed.
            val hasPrice = (price != null || acceptLabelFare != null) && !readPayment && !wantMarkers
            // A bare minutes number (the map's «17 mins» trip label) does not end the walk: the card's «يبعد 5» may still
            // come, and only nodes visited before the break can replace it (bounded by maxNodes and the deadlines).
            val minutesFinal = minutes != null && (minutesAnchored || minutesSource != "read")
            if (price != null && priceNode == null) priceNode = node
            if (hasPrice && minutesFinal && acceptFound && (addresses.size >= 2 || !collect)) {
                // The bonus sits beside the earnings («⃁ 5.31 مكافأة»), possibly deeper than the button the walk just met:
                // its row is read before the walk ends, or the fare would be short of it (Gemini 279 #99).
                if (bonus == null) priceNode?.let { rowBonus(it) }?.let { bonus = it }
                break
            }
            // A trip's words under Jeeny's named offer sheet are the trip it floats over: the sheet is read to its button
            // (audit H-5, 2026-11-24: the walk ended on the fare, before a button word not known yet, and lost the offer).
            if (activeRide && !acceptFound && hasPrice && !offerScreen) break
            // The status line of the screen under the named offer sheet is no reason to stop reading the offer (audit N-2).
            if (online && !offerScreen && !acceptFound) break
        }

        if (aborted) return ParsedRide(aborted = true, nodesVisited = visited)
        if (price == null) price = acceptLabelFare
        // The passenger chat is part of a trip, whatever its messages say.
        if (chatScreen && !offerScreen) return ParsedRide(isActiveRide = true, nodesVisited = visited)
        // On the named offer sheet the named button is the accept control, whatever word it shows; it takes the place
        // of a weak word only, and only the named button itself is a strong accept.
        val named = markedAccept
        if (named != null && (accept == null || !acceptStrong)) {
            val own = (markedLabel ?: named).bounds()
            accept = named; clickX = own.centerX; clickY = own.centerY; acceptViewId = named.viewIdSafe(); acceptWord = MARKED_ACCEPT
            acceptStrong = true
            activeRide = false
        }
        if (online && !offerScreen && accept == null) { lastMiss = "online_screen"; lastMissDetail = "n=$visited"; return null }

        // As the final fare reads it: a currency-less number counts once a currency was seen (audit M-3).
        val hasAnyPrice = price != null || fallbackPrice != null || labelledPrice != null || (currencySeen && currencyLessPrice != null)
        if (accept == null && hasAnyPrice && minutes != null) learnedAccept?.let { node ->
            val b = node.bounds()
            accept = node; clickX = b.centerX; clickY = b.centerY
            acceptViewId = node.viewIdSafe(); acceptWord = LEARNED_ACCEPT_ID
        }
        if (accept == null && reject != null && switches.besideRejectFallback && hasAnyPrice && minutes != null && (addresses.isNotEmpty() || addressSeen)) {
            findBesideReject(root, reject)?.let { (node, x, y) ->
                accept = node; clickX = x; clickY = y
            }
        }
        // On a trip screen only an explicit accept word ("قبول" / "accept") makes an offer.
        if (activeRide && (accept == null || !acceptStrong)) return ParsedRide(isActiveRide = true, nodesVisited = visited)
        // A named screen of Jeeny's without the named offer sheet is no offer: every offer card in the fleet's samples sits
        // under «ride_offer_screen_root», and the help centre («3 دقيقة» in a ticket), the messages and the incentives
        // were read as offers missing a field and sent as missed (samples 672, 676, 704, 717; owner 2026-12-04).
        if (otherScreen && !offerScreen) { lastMiss = "not_offer_screen"; lastMissDetail = "named=1,n=$visited"; return null }

        val splitPrice = if (price != null || !switches.splitFare) null else SplitFare.nearest(fareNumbers.filter { it.value != minutes?.toDouble() }, fareUnits, fareEarnings, screenHeight)
        val finalPrice = (price ?: splitPrice ?: fallbackPrice ?: labelledPrice ?: if (currencySeen) currencyLessPrice else null)?.let { it + (bonus ?: 0.0) }
        val collectMode = collect || (addressWhenNoPrice && finalPrice == null)
        // Each icon to the address on its line (within that line's height); an icon with none keeps the walk's order.
        fun lineOf(label: Int): String? = iconMarks.filter { it.first == label }.firstNotNullOfOrNull { (_, iconY) ->
            addressMarks.filter { (_, y, h) -> kotlin.math.abs(y - iconY) <= h }.minByOrNull { (_, y, _) -> kotlin.math.abs(y - iconY) }?.first
        }
        val pickupLine = lineOf(1)
        val dropoffLine = lineOf(2)
        if (pickupLine != null && dropoffLine != null && pickupLine != dropoffLine) { pickupLabelled = pickupLine; dropoffLabelled = dropoffLine }
        else if (dropoffLine != null && dropoffLine != pickupLabelled) { dropoffLabelled = dropoffLine; if (pickupLabelled == dropoffLine) pickupLabelled = null }
        else if (pickupLine != null && pickupLine != dropoffLabelled) { pickupLabelled = pickupLine; if (dropoffLabelled == pickupLine) dropoffLabelled = null }
        val destination: String?
        val ambiguous: Boolean
        // The lines joined first (a vague line and its city are one address): one address on two lines is the pickup
        // alone, never a pickup and a destination (audit A1-10).
        val joined = SplitAddress.join(addresses.toList())
        when {
            dropoffLabelled != null -> { destination = dropoffLabelled; ambiguous = false }
            joined.size >= 2 -> { destination = joined.last(); ambiguous = false }
            else -> { destination = null; ambiguous = true }
        }
        val pickup = pickupLabelled ?: if (joined.size >= 2) joined.first().takeIf { it != destination } else null
        val priceOptional = !config.priceFilterOn ||
            (ambiguous && (collect || (collectMode && config.snipingNoDest)))

        val node = accept
        // An offer whose fare and accept control were read and that speaks about time, but shows no
        // minutes number («يبعُد دقائق»): what it becomes is the policy's choice (Sabbaq: unknown minutes).
        var unknownMinutes = false
        // Only an explicit accept word: a trip's confirm dialog («تأكيد») must never be tapped as an offer.
        if (minutesSettled && minutes == null && node != null && acceptStrong && (finalPrice != null || priceOptional) && timeHintSeen) {
            when (val rule = reading.jeenyMissingMinutes) {
                EnginePolicy.MissingMinutes.Skip -> Unit
                EnginePolicy.MissingMinutes.Unknown -> { unknownMinutes = true; minutesSource = "unknown" }
                is EnginePolicy.MissingMinutes.Fixed -> { minutes = rule.minutes; minutesSource = "fixed" }
            }
        }
        if ((minutes != null || unknownMinutes) && (finalPrice != null || priceOptional) && node != null) {
            return ParsedRide(
                price = finalPrice, minutes = minutes, destination = destination, acceptNode = node, minutesSource = minutesSource,
                addressAmbiguous = ambiguous, clickX = clickX, clickY = clickY, addresses = addresses.toList(),
                pickup = pickup, acceptViewId = acceptViewId,
                // Both words on one card («نقدًا» and «أضف بطاقة») say nothing sure: unknown, never a rejection by itself (rule 1.5).
                payment = when { cardSeen && cashSeen -> Payment.UNKNOWN; cardSeen -> Payment.CARD; cashSeen -> Payment.CASH; else -> Payment.UNKNOWN },
                paymentSeen = cardSeen || cashSeen, bonus = bonus, priceViewId = priceViewId, timeViewId = timeViewId,
                nodesVisited = visited,
                markers = markers.map { intArrayOf((it shr 32).toInt(), it.toInt()) },
                acceptWord = acceptWord,
                priceSource = when { price != null -> "cur"; splitPrice != null || fallbackPrice != null || labelledPrice != null -> "near"; finalPrice != null -> "bare"; else -> "" },
                pickupKm = pickupKm, explicitNoDestination = noDestinationSaid && destination == null,
            )
        }
        val sawPrice = finalPrice != null || currencySeen
        lastMiss = when {
            !sawPrice && minutes == null && node == null -> "not_offer_screen"
            // The trip's details page read as an offer missing its button (12 «missed» samples in 48 h, 2026-11-13).
            node == null && tripDetails -> "not_offer_screen"
            node == null -> "no_accept"
            minutes == null -> "no_minutes"
            else -> "no_price"
        }
        lastMissDetail = "p=${if (sawPrice) 1 else 0},m=${if (minutes != null) 1 else 0},a=${if (node != null) 1 else 0}," +
            "aw=$acceptWord,as=${if (acceptStrong) 1 else 0},t=${if (activeRide) 1 else 0},n=$visited" + (if (visited >= maxNodes) ",cap=1" else "") +
            if (acceptNotReady && node == null) ",nr=1" else ""
        return null
    }

    /**
     * An accept control's label: an accept word, a weak one only as a whole word, never a rule line or a trip phrase
     * («عرض الاتجاهات»). One rule for the full read and the learned-id shortcut.
     */
    private fun isAcceptLabel(norm: String): Boolean =
        lex.accept.found(norm) && (lex.strongAccept.found(norm) || lex.acceptWholeWord.found(norm)) &&
            !lex.rule.found(norm) && !lex.activeRide.found(norm)

    /** A running trip's text anywhere on the screen, within the full read's node limit. */
    private fun activeRideShown(root: UiNode): Boolean {
        val height = runCatching { root.bounds() }.getOrNull()?.let { it.bottom - it.top }?.takeIf { it > 0 } ?: 2400
        val cap = nodeCap(height)
        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < cap) {
            val node = queue.removeFirst()
            visited++
            val label = JeenyLexicon.latinDigits(labelOf(node).trim())
            if (label.isNotEmpty() && lex.activeRide.found(label)) return true
            enqueueChildren(node, queue, cap)
        }
        return false
    }

    /** Jeeny can put the fare in the button instead of on its own line: «قبول العرض | 25.50 ر.س» (24.1.0). */
    private fun fareInAcceptLabel(norm: String): Double? {
        if ('|' !in norm || !lex.strongAccept.found(norm)) return null
        val segment = norm.substringAfterLast('|')
        if (lex.unit.found(segment) || lex.time.found(segment)) return null
        val value = JeenyLexicon.amount(JeenyLexicon.firstNumber(segment)) ?: return null
        return value.takeIf { it in 0.1..800.0 }
    }

    /** Address rule (`Pk.callback`): readable text that is not a value, a label or a status line. */
    /**
     * The driver's online status line («أنت متصل», «Online»): the word in a short line of its own, never inside an
     * address («Online Store, Al Malqa» ended the read before the accept button, audit 01 N-2).
     */
    private fun onlineStatus(norm: String): Boolean = onlineLine(lex.online.found(norm), norm)

    private fun isAddressCandidate(raw: String, norm: String, lower: String): Boolean {
        if (raw.isBlank() || raw.length <= 2) return false
        // Only at the start: «الصافية» is a real district.
        // Jeeny writes «You’ll earn» with a typographic apostrophe.
        val plain = lower.replace('’', '\'').replace('‘', '\'').replace('ʼ', '\'')
        if (plain.startsWith("صافي") || NOT_ADDRESS.any { it in plain } || RIDE_CHIP.any { plain.startsWith(it) } || plain.trim() in RIDE_TYPE ||
            SplitFare.isEarning(plain, config.policy.words("jeeny.earn_words"))) return false
        if (lex.noiseWord.found(norm) || onlineStatus(norm)) return false
        if (JeenyLexicon.LEADING_DISTANCE.found(lower) || lex.time.found(norm)) return false
        if (norm.startsWith("يبعُد") || norm.startsWith("يبعد")) return false
        if (JeenyLexicon.NUMERIC_ONLY.matches(raw)) return false
        if (lex.network.found(norm)) return false
        return JeenyLexicon.CURRENCY_WORDS.replaceAll(raw, "").count { it.isLetter() } >= 3
    }

    /** A clickable control on the reject button's row, to its right (accept drawn as an icon). */
    /** A bonus amount among the fare node's row: its parent's children and theirs, a dozen nodes at most. */
    private fun rowBonus(priceNode: UiNode): Double? {
        val row = runCatching { priceNode.parent() }.getOrNull() ?: return null
        val queue = ArrayDeque<UiNode>()
        for (i in 0 until row.childCount) row.childSafe(i)?.let(queue::addLast)
        var seen = 0
        while (queue.isNotEmpty() && seen < 12) {
            val n = queue.removeFirst()
            seen++
            val norm = JeenyLexicon.latinDigits(labelOf(n).trim())
            if (norm.isNotEmpty() && BONUS.found(norm)) JeenyLexicon.priceAmount(norm)?.takeIf { it in 0.1..800.0 }?.let { return it }
            for (i in 0 until n.childCount) n.childSafe(i)?.let(queue::addLast)
        }
        return null
    }

    private fun findBesideReject(root: UiNode, reject: UiNode): Triple<UiNode, Int, Int>? {
        val r = reject.bounds()
        val rowY = r.centerY
        val height = r.bottom - r.top
        val width = r.right - r.left
        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        // The nearest one on either side (audit 08 UPG-03): Arabic mirrors the row, accept is left of reject there.
        var best: Triple<UiNode, Int, Int>? = null
        var bestGap = Int.MAX_VALUE
        while (queue.isNotEmpty() && visited < 200) {
            val n = queue.removeFirst()
            visited++
            if (n.isClickable && n.isEnabledSafe()) {
                val b = n.bounds()
                val sameRow = kotlin.math.abs(b.centerY - rowY) < height
                val toTheRight = b.left >= r.right - (width * 0.5).toInt()
                val toTheLeft = b.right <= r.left + (width * 0.5).toInt()
                // Sized against the reject button itself, not fixed pixels (Gemini 279 #99: 50×30 px is a different size on
                // every screen): at least half its width and height, at most three times its height (a row or the card is
                // no button), and never another reject.
                val w = b.right - b.left
                val h = b.bottom - b.top
                val sized = w >= width / 2 && h >= height / 2 && h <= height * 3
                val label = JeenyLexicon.latinDigits(labelOf(n).trim())
                if (sameRow && (toTheRight || toTheLeft) && sized && n !== reject && !(label.isNotEmpty() && lex.reject.found(label))) {
                    val gap = if (toTheRight) b.left - r.right else r.left - b.right
                    if (kotlin.math.abs(gap) < bestGap) { bestGap = kotlin.math.abs(gap); best = Triple(n, b.centerX, b.centerY) }
                }
            }
            for (i in 0 until n.childCount) n.childSafe(i)?.let(queue::addLast)
        }
        return best
    }

    private fun enqueueChildren(node: UiNode, queue: ArrayDeque<UiNode>, maxNodes: Int, mark: MutableSet<UiNode>? = null) {
        for (i in 0 until node.childCount) {
            val child = node.childSafe(i) ?: continue
            if (queue.size < maxNodes) { queue.addLast(child); mark?.add(child) }
        }
    }

    companion object {
        /** Minutes said in words; under a minute counts as one, the smallest a condition can name. */
        val SPOKEN_MINUTES = listOf("ثلاثة أرباع دقيقة", "نصف دقيقة", "نص دقيقة", "ربع دقيقة", "half a minute", "half minute")

        /** The earnings lines above the accept button (24.1.0), which would otherwise read as the destination. */
        /**
         * Jeeny's own status line («أنت متصل», «You're online»), never a line that only says «online» about something else:
         * no comma (an address, audit N-2), three words at most, and no word of a payment or a shop (Gemini 279 #98:
         * «Online payment» on a card ended the read before its accept button). The window and the notification share it.
         */
        internal fun onlineLine(found: Boolean, norm: String): Boolean {
            if (!found || ',' in norm || '،' in norm || !wordsAtMost(norm, 3)) return false
            val lower = norm.lowercase()
            return NOT_STATUS.none { it in lower }
        }
        private val NOT_STATUS = listOf("payment", "pay ", "paid", "store", "shop", "card", "دفع", "مدفوع", "متجر", "بطاقة", "شراء")

        /** At most [n] words, counted in one pass with no list nor pattern made (audit 33-02: a Regex per node). */
        internal fun wordsAtMost(text: String, n: Int): Boolean {
            var words = 0
            var inWord = false
            for (ch in text) {
                if (ch.isWhitespace()) inWord = false
                else if (!inWord) { inWord = true; if (++words > n) return false }
            }
            return true
        }

        private val PICKUP_TIME_MARKS = listOf("يبعد", "يبعُد", "تبعد", "away", "pickup in", "pick up in")

        /** A card's words for an offer with no destination (audit 32-04); none seen in the fleet's samples yet. */
        private val NO_DESTINATION_MARKS = listOf("بدون وجهة", "بلا وجهة", "وجهة غير محددة", "no destination", "destination not set")

        private val KM = Regex("(\\d+(?:[.,٫]\\d+)?)\\s*(?:كم|km)(?![a-z])")

        /** The kilometres of a pickup line, read only with the unit right after the number; null otherwise. */
        internal fun pickupDistanceKm(text: String): Double? {
            val m = KM.find(JeenyLexicon.latinDigits(text).lowercase()) ?: return null
            return m.groupValues[1].replace(',', '.').replace('٫', '.').toDoubleOrNull()?.takeIf { it in 0.0..500.0 }
        }
        private val NOT_ADDRESS = listOf("net payout", "service fee", "you'll get", "you'll earn", "رسوم الخدمة", "ستحصل",
            "net earning", "after fees", "بعد الرسوم")
        /** The ride-type chip above an English card («Ride to Makkah»): a label, not the pickup. */
        private val RIDE_CHIP = listOf("ride to ", "trip to ")
        /** The ride-type chip as the whole line («City Ride», owner's sample 2026-11-09). */
        private val RIDE_TYPE = setOf("city ride", "مشوار داخل المدينة")
        /** [ParsedRide.acceptWord] when the button was found by a fleet-learned id, not by a word. */
        const val LEARNED_ACCEPT_ID = -2
        /** [ParsedRide.acceptWord] of a button known by its element name, not by a word. */
        const val MARKED_ACCEPT = -3
        /** Jeeny's element names for its screens (24.1.0): what [read] recognises a screen by before its words. */
        private val SCREEN_MARK = Regex("^[a-z]+(_[a-z0-9]+)+$")
        private const val BADGE_MARKS = "★☆⭐%٪"
        /** Jeeny's bonus line beside the earnings («⃁ 5.31 مكافأة», «Bonus»). */
        private val BONUS = Rx("مكافأة|مكافاة|${Rx.WORD_START}bonus${Rx.WORD_END}", true)
        const val OFFER_SCREEN = "ride_offer_screen_root"
        private const val OFFER_PREFIX = "ride_offer_"
        const val OFFER_ACCEPT = "ride_offer_btn_accept"
        const val CHAT_SCREEN = "chat_screen_root"

        /** Whether [node] lies under [ancestor] (a few levels: Jeeny's button sits two under its sheet). */
        private fun within(node: UiNode, ancestor: UiNode): Boolean {
            var p = runCatching { node.parent() }.getOrNull()
            // Compose nests more than eight containers between the offer sheet and its button (audit A1-26).
            repeat(32) {
                if (p == null) return false
                if (p == ancestor) return true
                p = runCatching { p?.parent() }.getOrNull()
            }
            return false
        }
        /** The title of a running trip's details page, Arabic and English. */
        private val TRIP_DETAILS = listOf("تفاصيل الطلب", "تفاصيل الرحلة", "order details", "trip details", "ride details")
        /** Its directions control, as the whole label of a clickable node. */
        private val DIRECTIONS = setOf("الاتجاهات", "الإتجاهات", "directions")
        /** How many nodes one read walks on a screen [screenHeight] tall; screen profiles walk no more. */
        fun nodeCap(screenHeight: Int): Int = when {
            screenHeight <= 1600 -> 300
            screenHeight <= 2400 -> 400
            else -> 600
        }
        /** Text, or the description when the node has no text at all (`Pk.dispatch`). */
        fun labelOf(node: UiNode): String = node.text ?: node.description.orEmpty()
    }
}

private fun UiNode.isEnabledSafe(): Boolean = runCatching { isEnabled }.getOrDefault(true)
private fun UiNode.viewIdSafe(): String? = runCatching { viewId }.getOrNull()?.takeIf { it.isNotBlank() }
private fun UiNode.childSafe(i: Int): UiNode? = runCatching { child(i) }.getOrNull()
