package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * The reference engine's Bolt reader (`Y2.execute`, read from smali). Bolt exposes resource ids, so the
 * reader keys on them: `categoryPriceInfo` for the price, `newOrderAddressText` for addresses,
 * `riderInfoText` / `clientRating` for the rating, `acceptButton` / `button` or «قبول» for the
 * accept control, and a few active-trip ids to recognise a running ride.
 *
 * Beyond the reference, for Bolt's newer screens (their shape taken from another app's handling of them): the
 * number and its unit can be separate nodes, the trip's length is not the pickup time, and the accept bar at the
 * bottom can carry no readable label at all.
 */
class BoltScreenReader(private val config: EngineConfig) {
    private val policy = config.policy

    // Built once per policy (audit 33-02): the reader was made each frame and compiled its word sets again.
    private val w = policy.boltWords
    private val acceptIds = w.acceptIds
    private val priceIds = w.priceIds
    private val activeIds = w.activeIds
    private val ignoredIds = w.ignoredIds
    private val activeWords = w.activeWords
    private val cardWords = w.cardWords
    private val cashWords = w.cashWords
    private val noise = w.noise
    private val acceptWords = w.acceptWords
    private val acceptLabelWords = w.acceptLabelWords
    private val netWords = w.netWords
    private val tripLengthWords = w.tripLengthWords
    private val evidenceWords = w.evidenceWords
    /** Why the last [read] returned null (see [JeenyScreenReader.lastMiss]). */
    var lastMiss: String? = null
        private set
    /** What the miss saw, in the Jeeny reader's form (`p=,m=,a=`): a half-drawn card is read again on the timer schedule. */
    var lastMissDetail: String? = null
        private set

    private class Rec(val text: String, val id: String, val top: Int, val node: UiNode, val left: Int = 0)
    private class Row(val text: String, val top: Int)

    /**
     * Row and gap sizes are measured on a 2400-px-tall screen; a denser screen draws the same card with more pixels,
     * so each gap grows with it (never below its measured size): [gap].
     */
    private var density = 1.0
    private fun gap(px: Int): Int = (px * density).toInt()

    fun read(root: UiNode, screenHeight: Int): ParsedRide? {
        // The gaps follow the screen both ways (Gemini 279 #100: held at 1.0, a 1600-pixel screen kept 2400's gaps and
        // joined lines that are apart); never under half, so a height read wrong does not shrink them to nothing.
        density = (screenHeight / 2400.0).coerceAtLeast(0.5)
        val cap = if (screenHeight <= 1600) 300 else 500
        val records = ArrayList<Rec>(64)
        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        var accept: UiNode? = null
        var clickX = 0
        var clickY = 0
        val rootBounds = runCatching { root.bounds() }.getOrNull()
        val screenWidth = rootBounds?.let { it.right - it.left } ?: 0
        val screenBottom = rootBounds?.bottom?.takeIf { it > 0 } ?: screenHeight
        var bottomBar: UiNode? = null
        // A low control with Bolt's generic id «button» and no accept word: an offer's only with the offer's full evidence.
        var genericButton: UiNode? = null
        while (queue.isNotEmpty() && visited < cap) {
            val node = queue.removeFirst()
            visited++
            val text = clean(node.text ?: node.description.orEmpty())
            val id = runCatching { node.viewId }.getOrNull()?.substringAfterLast('/').orEmpty()
            if (text.isNotBlank() || id.isNotBlank()) {
                val box = node.bounds()
                records += Rec(text, id, box.top, node, box.left)
                val acceptText = acceptWords.any { w -> text.equals(w, ignoreCase = true) || text.startsWith("$w ", ignoreCase = true) }
                val acceptId = id in acceptIds
                if (accept == null && (acceptText || acceptId)) {
                    // A clickable ancestor taller than the policy's share is the whole card: tap the label itself (as Jeeny 24.1.0).
                    val target = (if (node.isClickable) node else clickableAncestor(node, 4))
                        ?.let { if (it !== node && !ScreenProfiles.parentAllowed(it, policy.tap.maxTargetShare, screenHeight)) node else it }
                    // A disabled control is no accept target (audit A1-13).
                    if (target != null && runCatching { target.isEnabled }.getOrDefault(true)) {
                        val b = target.bounds()
                        val low = b.centerY >= (screenHeight * 0.72).toInt()
                        // The generic id alone made any low button (e.g. «go online») beside an earnings line an offer.
                        if (acceptText || id != GENERIC_ID || (low && acceptLabel(node))) {
                            accept = target; clickX = b.centerX; clickY = b.centerY
                        } else if (low && genericButton == null) genericButton = target
                    }
                }
            }
            // A disabled bar is no target, as a disabled button is not (audit M-11).
            if (node.isClickable && node.isEnabled && bottomBar == null && text.isBlank()) {
                val box = node.bounds()
                val h = box.bottom - box.top
                if (box.right - box.left >= screenWidth * 0.55 && h >= gap(28) && h <= screenHeight * 0.16 && box.centerY >= screenHeight * 0.8) bottomBar = node
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.child(i) }.getOrNull() ?: continue
                if (queue.size < cap) queue.addLast(child)
            }
        }

        if (records.any { it.id in activeIds } || records.any { r -> activeWords.any { r.text.contains(it, ignoreCase = true) } }) {
            return ParsedRide(isActiveRide = true, nodesVisited = visited, provider = "bolt")
        }

        val priceRec = records.firstOrNull { it.id in priceIds && it.text.isNotBlank() }
            ?: records.firstOrNull { PRICE.found(it.text) }
        val rows = rows(records)
        var price = priceRec?.let { fare(it.text) }
        var fareTop = if (price != null) priceRec?.top else null
        if (price == null && policy.switches.splitFare) splitFare(records, rows)?.let { (value, top) -> price = value; fareTop = top }
        val floor = (fareTop ?: priceRec?.top)?.let { it - gap(8) } ?: (screenHeight * 0.45).toInt()

        val addresses = records.filter { r -> r.top >= floor && isAddress(r) }
            .sortedBy { it.top }.map { it.text }.distinct()
        val pickup = if (addresses.size >= 2) addresses.first() else null
        // One address alone is the pickup as often as the destination: only two, or Bolt's destination id, name it.
        val destination = if (addresses.size >= 2) addresses.last()
            else records.firstOrNull { it.id == "activeOrderDestinationTitle" && isAddress(it) }?.text

        val tripLength = rows.filter { hasWord(it.text, tripLengthWords) }.map { it.top }
        val isPickupTime = { top: Int -> tripLength.none { kotlin.math.abs(it - top) <= gap(ROW_GAP) } }
        val minutes = records.filter { it.top >= floor && isPickupTime(it.top) }.mapNotNull { r ->
            MINUTES.group(r.text, 1)?.toIntOrNull()?.let { r.top to it }
        }.minByOrNull { it.first }?.second ?: if (policy.switches.splitFare) splitMinutes(records, rows, fareTop, floor, isPickupTime) else null

        // The trip-length row itself, for the profit condition (audit 33-09): its minutes and its km.
        val tripRecs = records.filter { r -> tripLength.any { kotlin.math.abs(it - r.top) <= gap(ROW_GAP) } }
        val tripMinutes = tripRecs.firstNotNullOfOrNull { MINUTES.group(it.text, 1)?.toIntOrNull() }
        val tripKm = tripRecs.firstNotNullOfOrNull { JeenyScreenReader.pickupDistanceKm(it.text) }

        var paymentSeen = false
        val payment = if (config.paymentFilterMode == PaymentMode.ALL) Payment.UNKNOWN else {
            val all = records.joinToString(" ") { it.text }.lowercase()
            // As words (JeenyLexicon.paymentWords): a view name or a longer word holding «card» says nothing of the payment.
            val card = cardWords.found(all)
            val cash = cashWords.found(all)
            paymentSeen = card || cash
            // Both words on one card say nothing sure: unknown, never a rejection by itself (rule 1.5).
            when {
                card && cash -> Payment.UNKNOWN
                card -> Payment.CARD
                cash -> Payment.CASH
                else -> Payment.UNKNOWN
            }
        }

        val ratingRec = records.firstOrNull { it.id == "riderInfoText" && it.text.isNotBlank() }
            ?: records.firstOrNull { it.id == "clientRating" && it.text.isNotBlank() }
            ?: records.firstOrNull { '★' in it.text || '☆' in it.text }
        val rating = ratingRec?.let { r ->
            val t = clean(r.text)
            val raw = STAR.groupNotBlank(t, 1, 2)
                ?: DASH_RATING.group(t, 1)
                ?: if (r.id == "clientRating") LONE_RATING.group(t, 1) else null
            raw?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it in 0.0..5.0 }
        }
        val waitAndSave = records.any { isWaitAndSave(it.text) }
        val ambiguous = destination == null

        val generic = genericButton
        if (accept == null && generic != null && unlabelledOffer(records, rows, price, minutes, fareTop)) {
            val b = generic.bounds()
            accept = generic; clickX = b.centerX; clickY = b.centerY
        }
        // Without the screen's width the bar's point would be the screen's left edge: no point then (audit A1-13).
        if (accept == null && policy.switches.besideRejectFallback && (bottomBar != null || screenWidth > 0) &&
            unlabelledOffer(records, rows, price, minutes, fareTop)) {
            val target = bottomBar ?: PointTarget(Bounds(screenWidth / 2 - 1, screenBottom - maxOf((screenHeight * 0.058).toInt(), 36) - 1,
                screenWidth / 2 + 1, screenBottom - maxOf((screenHeight * 0.058).toInt(), 36) + 1))
            val b = target.bounds()
            accept = target; clickX = b.centerX; clickY = b.centerY
        }
        val node = accept ?: run {
            lastMiss = if (price == null && minutes == null && ambiguous) "not_offer_screen" else "no_accept"
            lastMissDetail = PartialFrame.seen(price != null, minutes != null, false)
            return null
        }
        if (price == null && minutes == null && ambiguous) { lastMiss = "no_data"; lastMissDetail = PartialFrame.seen(false, false, true); return null }
        return ParsedRide(
            provider = "bolt",
            price = price, minutes = minutes, destination = destination, acceptNode = node,
            addressAmbiguous = ambiguous, clickX = clickX, clickY = clickY, addresses = addresses,
            pickup = pickup, payment = payment, paymentSeen = paymentSeen, rating = rating, waitAndSave = waitAndSave, nodesVisited = visited,
            tripMinutes = tripMinutes, tripKm = tripKm,
        )
    }

    /** Nodes on one visual line, joined in reading order. */
    private fun rows(records: List<Rec>): List<Row> {
        val out = ArrayList<Row>()
        var lineTop = Int.MIN_VALUE
        var line = ArrayList<Rec>()
        fun flush() { if (line.isNotEmpty()) out += Row(line.sortedBy { it.left }.joinToString(" ") { it.text }, lineTop) }
        for (r in records.filter { it.text.isNotBlank() }.sortedBy { it.top }) {
            if (line.isEmpty() || r.top - lineTop <= gap(ROW_GAP)) { if (line.isEmpty()) lineTop = r.top; line.add(r) }
            else { flush(); line = arrayListOf(r); lineTop = r.top }
        }
        flush()
        return out
    }

    private fun fare(text: String): Double? = fareOf(text)

    /** A fare whose number and currency are separate nodes: on one line, or the nearest number within [NEAR_GAP]. */
    private fun splitFare(records: List<Rec>, rows: List<Row>): Pair<Double, Int>? {
        // A row with the distance in it too («2.5 كم  25.50 ر.س», audit 01 M-11) is read without the distance; a rate per
        // kilometre («1.50 ر.س/كم») is never a fare.
        rows.forEach { row ->
            val text = if (DISTANCE.found(row.text)) { if (PER_KM.found(row.text)) null else DISTANCE.replaceAll(row.text, " ") } else row.text
            text?.let { fare(it) }?.let { return it to row.top }
        }
        for (unit in records.filter { CURRENCY_WORD.found(it.text) }) {
            val number = records.filter { it !== unit && kotlin.math.abs(it.top - unit.top) <= gap(NEAR_GAP) && LONE_AMOUNT.matches(it.text) }
                .minByOrNull { kotlin.math.abs(it.top - unit.top) } ?: continue
            // Zero is no fare (audit M-11).
            number.text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it to unit.top }
        }
        return null
    }

    /** Pickup minutes split over nodes, below the fare: «4» beside «دقيقة». */
    private fun splitMinutes(records: List<Rec>, rows: List<Row>, fareTop: Int?, floor: Int, isPickupTime: (Int) -> Boolean): Int? {
        val lowest = fareTop?.let { it + gap(BELOW_FARE) } ?: floor
        for (row in rows) {
            if (row.top < lowest || !isPickupTime(row.top)) continue
            if (MINUTES.found(row.text)) return MINUTES.group(row.text, 1)?.toIntOrNull()
        }
        for (word in records.filter { it.top >= lowest && isPickupTime(it.top) && MINUTE_WORD.found(it.text) }) {
            val number = records.filter { it !== word && kotlin.math.abs(it.top - word.top) <= gap(NEAR_GAP) && LONE_MINUTES.matches(it.text) }
                .minByOrNull { kotlin.math.abs(it.top - word.top) } ?: continue
            return number.text.trim().toIntOrNull()
        }
        return null
    }

    /** Everything an offer shows except a readable button: the net fare, Bolt or a reject word, and two time lines below the fare. */
    private fun unlabelledOffer(records: List<Rec>, rows: List<Row>, price: Double?, minutes: Int?, fareTop: Int?): Boolean {
        if (price == null || minutes == null || fareTop == null) return false
        if (records.none { hasWord(it.text, netWords) }) return false
        if (records.none { hasWord(it.text, evidenceWords) }) return false
        val times = rows.filter { it.top > fareTop + gap(BELOW_FARE) && MINUTES.found(it.text) }.map { it.top }.sorted()
        return times.zipWithNext().any { (a, b) -> b - a > gap(TIME_LINES_GAP) }
    }

    private fun isAddress(r: Rec): Boolean {
        val t = clean(r.text)
        if (t.length < 4 || r.id in ignoredIds) return false
        if (r.id == "activeOrderDestinationTitle" || r.id == "newOrderAddressText") return true
        if ('★' in t || '☆' in t) return false
        if (DISTANCE.found(t) || MINUTES.found(t) || PRICE.found(t)) return false
        val lower = t.lowercase()
        if (noise.found(lower)) return false
        if (t.count { it.isLetter() } < 3) return false
        return ',' in t || '،' in t || CITY.found(t) || POSTCODE.found(t)
    }

    /** An accept word as a whole word on [node] or on a label inside it (two levels): «قبول», «Accept». */
    private fun acceptLabel(node: UiNode, depth: Int = 0): Boolean {
        val text = clean(node.text ?: node.description.orEmpty())
        if (text.isNotBlank() && hasWord(text, acceptLabelWords)) return true
        if (depth >= 2) return false
        for (i in 0 until minOf(node.childCount, 8)) {
            val child = runCatching { node.child(i) }.getOrNull() ?: continue
            if (acceptLabel(child, depth + 1)) return true
        }
        return false
    }

    private fun clickableAncestor(node: UiNode, maxHops: Int): UiNode? {
        var p = runCatching { node.parent() }.getOrNull()
        var hops = 0
        while (p != null && hops < maxHops) {
            if (p.isClickable) return p
            p = runCatching { p!!.parent() }.getOrNull()
            hops++
        }
        return null
    }

    companion object {
        /** The fare in one text, as the full read takes it (DirectIdRead reads the same way). */
        fun fareOf(text: String): Double? {
            // A rate per kilometre is never the fare, wherever it is read from (audit 01 M-11).
            if (PER_KM.found(text)) return null
            if (PRICE.found(text)) return JeenyLexicon.amount(PRICE.groupNotBlank(text, 1, 2))
            if (NET_FARE.found(text)) return JeenyLexicon.amount(NET_FARE.group(text, 1, 2))
            return null
        }

        /** Patterns the reference engine builds with `Xw(pattern, flags)` compile CASE_INSENSITIVE | UNICODE_CASE (0x42). */
        private val BIDI: Rx = Rx("[\\u200E\\u200F\\u061C\\u202A-\\u202E\\u2066-\\u2069]")
        // «min»/«mins» as a whole word: «20 Mina Street» is an address, not 20 minutes (audit H-4; as JeenyLexicon A1-07).
        val MINUTES: Rx = Rx("(?<!\\d)(\\d+)\\s*(?:دقيقة|دقائق|دقيقه|دقائ|(?:mins|min)${Rx.WORD_END})", true)
        // Jordan's dinar too (Gemini 279 #100), as a whole word or its marks.
        private const val CURRENCY_MARK = "ر\\.?\\s?س|﷼|⃁|sar|${Rx.WORD_START}sr${Rx.WORD_END}|ريال|${Rx.WORD_START}jod${Rx.WORD_END}|د\\.أ|د\\.ا|دينار"
        val PRICE: Rx = Rx("(\\d+(?:[.,]\\d+)?)\\s*(?:$CURRENCY_MARK)|(?:$CURRENCY_MARK)\\s*(\\d+(?:[.,]\\d+)?)", true)
        private const val NET = "صافي(?:\\s+الأرباح)?|net(?:\\s+earnings)?"
        private val NET_FARE: Rx = Rx("(?:$NET)\\s*[:：-]?\\s*(\\d{1,5}(?:[.,]\\d{1,2})?)|(\\d{1,5}(?:[.,]\\d{1,2})?)\\s*\\(?\\s*(?:$NET)", true)
        private val CURRENCY_WORD: Rx = Rx("$CURRENCY_MARK|صافي|${Rx.WORD_START}net${Rx.WORD_END}", true)
        private val MINUTE_WORD: Rx = Rx("دقيقة|دقائق|دقيقه|${Rx.WORD_START}mins?${Rx.WORD_END}", true)
        // A decimal comma as PRICE and NET_FARE take it («25,50»; audit M-11).
        private val LONE_AMOUNT: Rx = Rx("\\s*\\d{1,5}(?:[.,]\\d{1,2})?\\s*")
        private val LONE_MINUTES: Rx = Rx("\\s*\\d{1,3}\\s*")
        val NET_WORDS = listOf("صافي", "net")
        val TRIP_LENGTH_WORDS = listOf("مدة الرحلة", "وقت الرحلة", "مدة المشوار", "trip duration", "ride duration")
        val OFFER_EVIDENCE_WORDS = listOf("bolt", "بولت", "رفض", "reject", "decline")

        /** [words] appear in [text] as whole words, so «net» is not found in «network». */
        fun hasWord(text: String, words: List<String>): Boolean {
            val lower = text.lowercase()
            return words.any { w ->
                val word = w.lowercase()
                var at = lower.indexOf(word)
                while (at >= 0) {
                    val before = lower.getOrNull(at - 1)
                    val after = lower.getOrNull(at + word.length)
                    if ((before == null || !before.isLetterOrDigit()) && (after == null || !after.isLetterOrDigit())) return@any true
                    at = lower.indexOf(word, at + 1)
                }
                false
            }
        }
        private const val ROW_GAP = 18
        private const val NEAR_GAP = 42
        private const val BELOW_FARE = 24
        private const val TIME_LINES_GAP = 35
        val DISTANCE: Rx = Rx("\\d+(?:[.,]\\d+)?\\s*(?:km|كم|متر)", true)
        /** A price per kilometre: a rate, never the fare. */
        private val PER_KM: Rx = Rx("(?:ر\\.?\\s?س|sar|﷼|⃁)\\s*/\\s*(?:km|كم)", true)
        val CITY: Rx = Rx("جدة|الرياض|مكة|المكرمة|المدينة|الدمام|الخبر|الطائف|تبوك|بريدة|خميس|أبها|الجبيل|ينبع|نجران|جازان|حائل|القطيف|الأحساء|عرعر|سكاكا")
        val POSTCODE: Rx = Rx("\\d{4,5}")
        // A whole rating, one or two decimals, before or after its star: «4.95 ★» was read 5 and «4.82 ★» 2 (audit H-3).
        // The emoji star too, with its variation selector («⭐️ 4.9», «4.85⭐»; audit 08 UPG-04).
        val STAR: Rx = Rx("(?<![\\d.,])(\\d(?:[.,]\\d{1,2})?)\\s*[★☆⭐]|[★☆⭐]\\uFE0F?\\s*(\\d(?:[.,]\\d{1,2})?)(?![\\d.,])")
        val DASH_RATING: Rx = Rx("[-–—]\\s*(\\d(?:[.,]\\d{1,2})?)\\s*$")
        val LONE_RATING: Rx = Rx("^\\s*(\\d(?:[.,]\\d{1,2})?)\\s*$")
        const val WAIT_SAVE_AR = "ووفر"
        val NOISE = listOf("خارج نطاق", "لن يؤثر", "معدل القبول", "طلب مرتفع", "البطاقة", "البطا", "النقد فقط", "صافي", "الإبلاغ", "قبول", "رفض", "bolt", "التطبيق")
        val CARD_WORDS = listOf("بطاقة", "البطاقة", "البطا", "card", "visa", "mada", "mastercard", "ائتمان", "فيزا", "wallet", "محفظة")
        val CASH_WORDS = listOf("نقد", "كاش", "cash", "نقدي")
        val IGNORED_IDS = setOf("categoryPriceInfo", "activeOrderClientName", "clientRating", "activeOrderTimerText", "slideText",
            "timeoutLabelText", "timeoutLabelTime", "activeOrderMenuButton", "breakButton", "safetyToolkitButton",
            "externalNavigationButton", "internalNavigationButton", "chatButton", "reportBadPickupButton")
        val ACTIVE_IDS = setOf("slideText", "activeOrderTimerText", "activeOrderMenuButton", "activeOrderDestinationTitle", "reportBadPickupButton")
        // «Accept» of the app in English (Gemini 279 #100): Bolt's generic «button» id counts only with an accept word.
        val ACCEPT_WORDS = listOf("قبول", "accept")
        val ACCEPT_IDS = listOf("acceptButton", "button")
        /** Bolt's generic view id, shared by every button: an accept control only with an accept word or the offer's evidence. */
        const val GENERIC_ID = "button"
        val PRICE_IDS = listOf("categoryPriceInfo")
        val ACTIVE_WORDS = listOf("قد وصل", "إنهاء", "انهاء", "الغاء المشوار", "إلغاء المشوار", "في التوصيل", "بدء الرحلة", "قطع الإتصال", "قطع الاتصال")

        /** Bidi marks removed, Arabic-Indic digits to Latin, trimmed (`Y2.connect`). */
        fun clean(raw: String): String {
            val stripped = BIDI.replaceAll(raw, "")
            if (stripped.isBlank()) return ""
            return JeenyLexicon.latinDigits(stripped).replace('٫', '.').trim()
        }

        /** «ووفر», or "wait" and "save" together (`Y2.process`). */
        fun isWaitAndSave(raw: String): Boolean {
            val t = clean(raw)
            if (WAIT_SAVE_AR in t) return true
            val lower = t.lowercase()
            return "wait" in lower && "save" in lower
        }
    }
}

/** The policy's Bolt words and patterns, compiled once per policy (EnginePolicy.boltWords). */
class BoltWords(policy: EnginePolicy) {
    val acceptIds = policy.list("bolt.accept_ids").toSet()
    val priceIds = policy.list("bolt.price_ids").toSet()
    val activeIds = policy.list("bolt.active_ids").toSet()
    val ignoredIds = policy.list("bolt.ignored_ids").toSet()
    val activeWords = policy.list("bolt.active_words")
    val cardWords = JeenyLexicon.paymentWords(policy.words("bolt.card"))
    val cashWords = JeenyLexicon.paymentWords(policy.words("bolt.cash"))
    // As words: «صافي» is in «حي الصافية», «bolt» in «Cobalt Tower», «البطا» in «البطاينة» (audit 08 UPG-01).
    val noise: Rx = policy.words("bolt.noise").filter { it.isNotBlank() }.let { l ->
        if (l.isEmpty()) Rx.NOTHING else Rx(Rx.WORD_START + "(?:" + l.joinToString("|") { Rx.quote(it.trim()) } + ")" + Rx.WORD_END, true)
    }
    val acceptWords = policy.list("bolt.accept_words")
    val acceptLabelWords = acceptWords + JeenyLexicon.STRONG_ACCEPT
    val netWords = policy.list("bolt.net_words")
    val tripLengthWords = policy.list("bolt.trip_length")
    val evidenceWords = policy.list("bolt.offer_evidence")
}
