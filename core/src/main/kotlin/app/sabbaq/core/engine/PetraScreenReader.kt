package app.sabbaq.core.engine

/**
 * The reference engine's PetraRide reader (`Et.execute`, read from smali). Petra exposes resource ids:
 * `estimated_trip_price`, `estimated_time_to_pick_up`, `drop_off_location_title_label`,
 * `accept_button` / `reject_button`; trip and cancel screens are recognised by their ids.
 * The newer card (seen in another app's handling of the same screen, beyond the reference) lists its points as
 * `point_label` + `point_subtitle` rows inside `accept_reject_layout`, and «نقطة الإنطلاق» there is part of an offer.
 */
class PetraScreenReader(policy: EnginePolicy = EnginePolicy.DEFAULT) {

    // Built once per policy (audit 33-02): the reader was made each frame and compiled its word sets again.
    private val w = policy.petraWords
    private val acceptIds = w.acceptIds
    private val rejectIds = w.rejectIds
    private val priceIds = w.priceIds
    private val timeIds = w.timeIds
    private val tripIds = w.tripIds
    private val cancelIds = w.cancelIds
    private val ignoredIds = w.ignoredIds
    private val tripWords = w.tripWords
    private val noise = w.noise
    private val acceptWords = w.acceptWords
    private val cardIds = w.cardIds
    private val pointLabelIds = w.pointLabelIds
    private val pointSubtitleIds = w.pointSubtitleIds
    private val pickupLabels = w.pickupLabels
    private val dropoffLabels = w.dropoffLabels
    private val splitFare = w.splitFare
    private val tapShare = w.tapShare
    /** Why the last [read] returned null (see [JeenyScreenReader.lastMiss]). */
    var lastMiss: String? = null
        private set
    /** What the miss saw, in the Jeeny reader's form (`p=,m=,a=`): a half-drawn card is read again on the timer schedule. */
    var lastMissDetail: String? = null
        private set

    private class Rec(val text: String, val id: String, val top: Int)

    /**
     * Row and gap sizes are measured on a 2400-px-tall screen; a denser screen draws the same card with more pixels,
     * so each gap grows with it (never below its measured size): [gap].
     */
    private var density = 1.0
    private fun gap(px: Int): Int = (px * density).toInt()

    fun read(root: UiNode, screenHeight: Int): ParsedRide? {
        density = (screenHeight / 2400.0).coerceAtLeast(1.0)
        val cap = if (screenHeight <= 1600) 300 else 500
        val records = ArrayList<Rec>(64)
        val queue = ArrayDeque<UiNode>()
        queue.addLast(root)
        var visited = 0
        var accept: UiNode? = null
        var clickX = 0
        var clickY = 0
        while (queue.isNotEmpty() && visited < cap) {
            val node = queue.removeFirst()
            visited++
            val text = BoltScreenReader.clean(node.text ?: node.description.orEmpty())
            val id = runCatching { node.viewId }.getOrNull()?.substringAfterLast('/').orEmpty()
            if (text.isNotBlank() || id.isNotBlank()) {
                records += Rec(text, id, node.bounds().top)
                val acceptText = acceptWords.any { w -> text.equals(w, ignoreCase = true) || text.startsWith("$w ", ignoreCase = true) }
                if (accept == null && (acceptText || id in acceptIds)) {
                    // A clickable ancestor taller than the policy's share is the whole card: tap the label itself (as Jeeny 24.1.0).
                    val target = (if (node.isClickable) node else clickableAncestor(node))
                        ?.let { if (it !== node && !ScreenProfiles.parentAllowed(it, tapShare, screenHeight)) node else it }
                    // A disabled control is no accept target (audit A1-13).
                    if (target != null && runCatching { target.isEnabled }.getOrDefault(true)) {
                        val b = target.bounds()
                        accept = target; clickX = b.centerX; clickY = b.centerY
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.child(i) }.getOrNull() ?: continue
                if (queue.size < cap) queue.addLast(child)
            }
        }

        if (records.any { it.id in cancelIds }) { lastMiss = "cancel_screen"; return null }
        val hasAcceptId = records.any { it.id in acceptIds }
        val hasRejectId = records.any { it.id in rejectIds }
        val offerCard = hasAcceptId || hasRejectId || records.any { it.id in cardIds }
        if (records.any { it.id in tripIds } || (!offerCard && records.any { r -> tripWords.any { r.text.contains(it, ignoreCase = true) } })) {
            return ParsedRide(isActiveRide = true, nodesVisited = visited, provider = "petra")
        }

        val priceRec = records.firstOrNull { it.id in priceIds && it.text.isNotBlank() }
            ?: records.firstOrNull { CURRENCY.found(it.text) && !DISTANCE.found(it.text) }
        val price = priceRec?.let { r ->
            if (PRICE.found(r.text)) PRICE.groupNotBlank(r.text, 1, 2)?.replace(',', '.')?.toDoubleOrNull()
            // The fare's own view can show the number alone.
            else if (r.id in priceIds && LONE_NUMBER.matches(r.text)) r.text.trim().replace(',', '.').toDoubleOrNull() else null
        } ?: if (splitFare) cardFare(records) else null
        val floor = priceRec?.let { it.top - gap(8) } ?: (screenHeight * 0.45).toInt()

        val dropoffRec = records.firstOrNull { it.id == "drop_off_location_title_label" && it.text.isNotBlank() }
            ?: pointSubtitle(records, dropoffLabels)
        val dropoff = dropoffRec?.text
        val dropoffTop = dropoffRec?.top ?: Int.MAX_VALUE
        val candidates = records.filter { it.top >= floor && isAddress(it) }.sortedBy { it.top }
        val addresses = ArrayList<String>()
        val pickupRaw: String?
        if (dropoff != null) {
            addresses += candidates.map { it.text }
            if (dropoff !in addresses) addresses += dropoff
            pickupRaw = candidates.lastOrNull { it.top < dropoffTop }?.text
        } else {
            addresses += candidates.map { it.text }
            pickupRaw = candidates.firstOrNull()?.text
        }
        val pickup = pickupRaw?.trim()?.takeIf { it.isNotBlank() }
        val ambiguous = dropoff.isNullOrBlank()

        val timeRec = records.firstOrNull { it.id in timeIds && it.text.isNotBlank() }
            ?: pointSubtitle(records, pickupLabels)?.takeIf { MINUTES.found(it.text) }
            ?: records.filter { it.top >= floor && MINUTES.found(it.text) }.minByOrNull { it.top }
        val minutes = timeRec?.let { r ->
            if (MINUTES.found(r.text)) MINUTES.group(r.text, 1)?.replace(',', '.')?.toDoubleOrNull()?.let { (it + 0.5).toInt().coerceAtLeast(1) }
            else if (r.id in timeIds) r.text.trim().toIntOrNull() else null
        }

        val node = accept ?: run {
            lastMiss = if (price == null && minutes == null) "not_offer_screen" else "no_accept"
            lastMissDetail = PartialFrame.seen(price != null, minutes != null, false)
            return null
        }
        if (!offerCard) { lastMiss = "no_offer_ids"; return null }
        if (price == null && minutes == null) { lastMiss = "no_data"; lastMissDetail = PartialFrame.seen(false, false, true); return null }
        return ParsedRide(
            provider = "petra",
            price = price, minutes = minutes, destination = dropoff, acceptNode = node, addressAmbiguous = ambiguous,
            clickX = clickX, clickY = clickY, addresses = addresses.distinct(), pickup = pickup, nodesVisited = visited,
        )
    }

    /** A fare whose number and currency are separate views: the nearest lone number, on the card's rows. */
    private fun cardFare(records: List<Rec>): Double? {
        for (unit in records.filter { CURRENCY.found(it.text) && it.text.none(Char::isDigit) }) {
            val number = records.filter { it !== unit && kotlin.math.abs(it.top - unit.top) <= gap(NEAR_GAP) && LONE_NUMBER.matches(it.text) && it.id !in timeIds }
                .minByOrNull { kotlin.math.abs(it.top - unit.top) } ?: continue
            return number.text.trim().replace(',', '.').toDoubleOrNull()
        }
        return null
    }

    /** The subtitle under the point row whose label says [labels]: the nearest one at or below it. */
    private fun pointSubtitle(records: List<Rec>, labels: List<String>): Rec? {
        val label = records.firstOrNull { r -> r.id in pointLabelIds && labels.any { r.text.contains(it, ignoreCase = true) } } ?: return null
        return records.filter { it.id in pointSubtitleIds && it.text.isNotBlank() && it.top >= label.top }.minByOrNull { it.top - label.top }
    }

    private fun isAddress(r: Rec): Boolean {
        val t = BoltScreenReader.clean(r.text)
        if (t.length < 4 || r.id in ignoredIds) return false
        if (r.id == "drop_off_location_title_label" || r.id in pointSubtitleIds) return !MINUTES.found(t)
        if (DISTANCE.found(t) || MINUTES.found(t) || PRICE.found(t)) return false
        val lower = t.lowercase()
        if (noise.any { it in lower }) return false
        if (t.count { it.isLetter() } < 3) return false
        return ',' in t || '،' in t || CITY.found(t) || PLUS_CODE.found(t)
    }

    private fun clickableAncestor(node: UiNode): UiNode? {
        var p = runCatching { node.parent() }.getOrNull()
        var hops = 0
        while (p != null && hops < 4) {
            if (p.isClickable) return p
            p = runCatching { p!!.parent() }.getOrNull()
            hops++
        }
        return null
    }

    companion object {
        /** Patterns the reference engine builds with `Xw(pattern, flags)` compile CASE_INSENSITIVE | UNICODE_CASE (0x42). */
        val PRICE: Rx = Rx("(\\d+(?:[.,]\\d+)?)\\s*(?:د\\.?\\s?[أا]|دينار|jod|${Rx.WORD_START}jd${Rx.WORD_END})|(?:د\\.?\\s?[أا]|دينار|jod|${Rx.WORD_START}jd${Rx.WORD_END})\\s*(\\d+(?:[.,]\\d+)?)", true)
        val CURRENCY: Rx = Rx("د\\.?\\s?[أا]|دينار|jod|${Rx.WORD_START}jd${Rx.WORD_END}", true)
        val MINUTES: Rx = Rx("(\\d+(?:[.,]\\d+)?)\\s*(?:دقيقة|دقائق|دقيقه|دقائ|mins?${Rx.WORD_END})", true)
        val DISTANCE: Rx = Rx("\\d+(?:[.,]\\d+)?\\s*(?:km|كم|متر)", true)
        val CITY: Rx = Rx("عمّان|عمان|الأردن|اردن|إربد|اربد|الزرقاء|العقبة|مادبا|السلط|جرش|عجلون|الكرك|amman|jordan", true)
        val PLUS_CODE: Rx = Rx("[A-Z0-9]{3,6}\\+[A-Z0-9]{2,6}")
        val NOISE = listOf("سفير بترا", "قبول", "رفض", "دقيقة", "د.أ", "دينار")
        val IGNORED_IDS = setOf("estimated_trip_price", "estimated_time_to_pick_up", "accept_button", "reject_button", "left_buttons_layout", "map_view")
        val TRIP_IDS = setOf("trip_flow_button", "trip_flow_helper_text", "rider_name", "rider_rating", "call_rider_button",
            "chat_with_rider_button", "request_live_location_card", "cancel_trip_card")
        val CANCEL_IDS = setOf("cancel_trip_button", "keep_button", "item_reason_layout")
        val TRIP_WORDS = listOf("نقطة الإنطلاق", "إلغاء الرحلة")
        /** The fare in the fare view's text: with its currency, or the number alone (DirectIdRead). */
        fun fareOf(text: String): Double? =
            if (PRICE.found(text)) PRICE.groupNotBlank(text, 1, 2)?.replace(',', '.')?.toDoubleOrNull()
            else if (LONE_NUMBER.matches(text)) text.trim().replace(',', '.').toDoubleOrNull() else null

        private val LONE_NUMBER: Rx = Rx("\\s*\\d{1,5}(?:[.,]\\d{1,3})?\\s*")
        private const val NEAR_GAP = 42
        val CARD_IDS = listOf("accept_reject_layout")
        val POINT_LABEL_IDS = listOf("point_label")
        val POINT_SUBTITLE_IDS = listOf("point_subtitle")
        val PICKUP_LABELS = listOf("نقطة الإنطلاق", "نقطة الانطلاق")
        val DROPOFF_LABELS = listOf("نقطة الوصول")
        val ACCEPT_WORDS = listOf("قبول", "accept")
        val ACCEPT_IDS = listOf("accept_button")
        val REJECT_IDS = listOf("reject_button")
        val PRICE_IDS = listOf("estimated_trip_price")
        val TIME_IDS = listOf("estimated_time_to_pick_up")
    }
}

/** The policy's Petra words and patterns, compiled once per policy (EnginePolicy.petraWords). */
class PetraWords(policy: EnginePolicy) {
    val acceptIds = policy.list("petra.accept_ids").toSet()
    val rejectIds = policy.list("petra.reject_ids").toSet()
    val priceIds = policy.list("petra.price_ids").toSet()
    val timeIds = policy.list("petra.time_ids").toSet()
    val tripIds = policy.list("petra.trip_ids").toSet()
    val cancelIds = policy.list("petra.cancel_ids").toSet()
    val ignoredIds = policy.list("petra.ignored_ids").toSet()
    val tripWords = policy.list("petra.trip_words")
    val noise = policy.words("petra.noise")
    val acceptWords = policy.list("petra.accept_words")
    val cardIds = policy.list("petra.card_ids").toSet()
    val pointLabelIds = policy.list("petra.point_label_ids").toSet()
    val pointSubtitleIds = policy.list("petra.point_subtitle_ids").toSet()
    val pickupLabels = policy.list("petra.pickup_labels")
    val dropoffLabels = policy.list("petra.dropoff_labels")
    val splitFare = policy.switches.splitFare
    val tapShare = policy.tap.maxTargetShare
}
