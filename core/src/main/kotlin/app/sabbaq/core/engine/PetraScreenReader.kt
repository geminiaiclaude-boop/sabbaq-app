package app.sabbaq.core.engine

import java.util.regex.Pattern

/**
 * The reference engine's PetraRide reader (`Et.execute`, read from smali). Petra exposes resource ids:
 * `estimated_trip_price`, `estimated_time_to_pick_up`, `drop_off_location_title_label`,
 * `accept_button` / `reject_button`; trip and cancel screens are recognised by their ids.
 * The newer card (seen in another app's handling of the same screen, beyond the reference) lists its points as
 * `point_label` + `point_subtitle` rows inside `accept_reject_layout`, and «نقطة الإنطلاق» there is part of an offer.
 */
class PetraScreenReader(policy: EnginePolicy = EnginePolicy.DEFAULT) {
    private val acceptIds = policy.list("petra.accept_ids").toSet()
    private val rejectIds = policy.list("petra.reject_ids").toSet()
    private val priceIds = policy.list("petra.price_ids").toSet()
    private val timeIds = policy.list("petra.time_ids").toSet()
    private val tripIds = policy.list("petra.trip_ids").toSet()
    private val cancelIds = policy.list("petra.cancel_ids").toSet()
    private val ignoredIds = policy.list("petra.ignored_ids").toSet()
    private val tripWords = policy.list("petra.trip_words")
    private val noise = policy.words("petra.noise")
    private val acceptWords = policy.list("petra.accept_words")
    private val cardIds = policy.list("petra.card_ids").toSet()
    private val pointLabelIds = policy.list("petra.point_label_ids").toSet()
    private val pointSubtitleIds = policy.list("petra.point_subtitle_ids").toSet()
    private val pickupLabels = policy.list("petra.pickup_labels")
    private val dropoffLabels = policy.list("petra.dropoff_labels")
    private val splitFare = policy.switches.splitFare
    private val tapShare = policy.tap.maxTargetShare
    /** Why the last [read] returned null (see [JeenyScreenReader.lastMiss]). */
    var lastMiss: String? = null
        private set

    private class Rec(val text: String, val id: String, val top: Int)

    fun read(root: UiNode, screenHeight: Int): ParsedRide? {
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
                    if (target != null) {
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
            return ParsedRide(isActiveRide = true, nodesVisited = visited)
        }

        val priceRec = records.firstOrNull { it.id in priceIds && it.text.isNotBlank() }
            ?: records.firstOrNull { CURRENCY.matcher(it.text).find() && !DISTANCE.matcher(it.text).find() }
        val price = priceRec?.let { r ->
            val m = PRICE.matcher(r.text)
            if (m.find()) (m.group(1)?.takeIf { it.isNotBlank() } ?: m.group(2))?.replace(',', '.')?.toDoubleOrNull()
            // The fare's own view can show the number alone.
            else if (r.id in priceIds && LONE_NUMBER.matcher(r.text).matches()) r.text.trim().replace(',', '.').toDoubleOrNull() else null
        } ?: if (splitFare) cardFare(records) else null
        val floor = priceRec?.let { it.top - 8 } ?: (screenHeight * 0.45).toInt()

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
            ?: pointSubtitle(records, pickupLabels)?.takeIf { MINUTES.matcher(it.text).find() }
            ?: records.filter { it.top >= floor && MINUTES.matcher(it.text).find() }.minByOrNull { it.top }
        val minutes = timeRec?.let { r ->
            val m = MINUTES.matcher(r.text)
            if (m.find()) m.group(1)?.replace(',', '.')?.toDoubleOrNull()?.let { (it + 0.5).toInt().coerceAtLeast(1) }
            else if (r.id in timeIds) r.text.trim().toIntOrNull() else null
        }

        val node = accept ?: run {
            lastMiss = if (price == null && minutes == null) "not_offer_screen" else "no_accept"
            return null
        }
        if (!offerCard) { lastMiss = "no_offer_ids"; return null }
        if (price == null && minutes == null) { lastMiss = "no_data"; return null }
        return ParsedRide(
            price = price, minutes = minutes, destination = dropoff, acceptNode = node, addressAmbiguous = ambiguous,
            clickX = clickX, clickY = clickY, addresses = addresses.distinct(), pickup = pickup, nodesVisited = visited,
        )
    }

    /** A fare whose number and currency are separate views: the nearest lone number, on the card's rows. */
    private fun cardFare(records: List<Rec>): Double? {
        for (unit in records.filter { CURRENCY.matcher(it.text).find() && it.text.none(Char::isDigit) }) {
            val number = records.filter { it !== unit && kotlin.math.abs(it.top - unit.top) <= NEAR_GAP && LONE_NUMBER.matcher(it.text).matches() && it.id !in timeIds }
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
        if (r.id == "drop_off_location_title_label" || r.id in pointSubtitleIds) return !MINUTES.matcher(t).find()
        if (DISTANCE.matcher(t).find() || MINUTES.matcher(t).find() || PRICE.matcher(t).find()) return false
        val lower = t.lowercase()
        if (noise.any { it in lower }) return false
        if (t.count { it.isLetter() } < 3) return false
        return ',' in t || '،' in t || CITY.matcher(t).find() || PLUS_CODE.matcher(t).find()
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
        val PRICE: Pattern = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(?:د\\.?\\s?[أا]|دينار|jod|\\bjd\\b)|(?:د\\.?\\s?[أا]|دينار|jod|\\bjd\\b)\\s*(\\d+(?:[.,]\\d+)?)", Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val CURRENCY: Pattern = Pattern.compile("د\\.?\\s?[أا]|دينار|jod|\\bjd\\b", Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val MINUTES: Pattern = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(?:دقيقة|دقائق|دقيقه|دقائ|mins?\\b)", Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val DISTANCE: Pattern = Pattern.compile("\\d+(?:[.,]\\d+)?\\s*(?:km|كم|متر)", Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val CITY: Pattern = Pattern.compile("عمّان|عمان|الأردن|اردن|إربد|اربد|الزرقاء|العقبة|مادبا|السلط|جرش|عجلون|الكرك|amman|jordan", Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
        val PLUS_CODE: Pattern = Pattern.compile("[A-Z0-9]{3,6}\\+[A-Z0-9]{2,6}")
        val NOISE = listOf("سفير بترا", "قبول", "رفض", "دقيقة", "د.أ", "دينار")
        val IGNORED_IDS = setOf("estimated_trip_price", "estimated_time_to_pick_up", "accept_button", "reject_button", "left_buttons_layout", "map_view")
        val TRIP_IDS = setOf("trip_flow_button", "trip_flow_helper_text", "rider_name", "rider_rating", "call_rider_button",
            "chat_with_rider_button", "request_live_location_card", "cancel_trip_card")
        val CANCEL_IDS = setOf("cancel_trip_button", "keep_button", "item_reason_layout")
        val TRIP_WORDS = listOf("نقطة الإنطلاق", "إلغاء الرحلة")
        private val LONE_NUMBER: Pattern = Pattern.compile("\\s*\\d{1,5}(?:[.,]\\d{1,3})?\\s*")
        private const val NEAR_GAP = 42
        val CARD_IDS = listOf("accept_reject_layout")
        val POINT_LABEL_IDS = listOf("point_label")
        val POINT_SUBTITLE_IDS = listOf("point_subtitle")
        val PICKUP_LABELS = listOf("نقطة الإنطلاق", "نقطة الانطلاق")
        val DROPOFF_LABELS = listOf("نقطة الوصول")
        val ACCEPT_WORDS = listOf("قبول")
        val ACCEPT_IDS = listOf("accept_button")
        val REJECT_IDS = listOf("reject_button")
        val PRICE_IDS = listOf("estimated_trip_price")
        val TIME_IDS = listOf("estimated_time_to_pick_up")
    }
}
