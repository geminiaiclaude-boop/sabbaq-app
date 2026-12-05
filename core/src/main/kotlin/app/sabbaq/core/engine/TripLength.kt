package app.sabbaq.core.engine

import app.sabbaq.core.Bounds

/**
 * The trip's own length on a Jeeny or Petra card (Gemini 279 #269). Bolt's reader takes its minutes and km from its
 * «مدة الرحلة» row; the other two readers took none, so a card that prints the row is read here, after the reader, with
 * the same words (the policy list «bolt.trip_length», fixed from the server for every reader). Only for a driver whose
 * condition needs it (profit or the high-yield rescue): everyone else's accept path walks nothing more. A row it cannot
 * read leaves the trip unknown, never a rejection (rule 1.5). No field sample of Jeeny prints the row (0 of 647, 60 days):
 * the reading waits for the card that does.
 */
object TripLength {
    private const val MAX_NODES = 600

    fun needed(c: EngineConfig): Boolean = c.profitOn || c.highYieldRescueHourly > 0.0

    fun fill(ride: ParsedRide, root: UiNode, config: EngineConfig): ParsedRide {
        if (ride.isActiveRide || ride.acceptNode == null || !needed(config)) return ride
        if (ride.tripMinutes != null && ride.tripKm != null) return ride
        val words = config.policy.words("bolt.trip_length").filter { it.isNotBlank() }
        if (words.isEmpty()) return ride
        val texts = ArrayList<Pair<String, Bounds>>()
        val stack = ArrayDeque<UiNode>()
        stack.addLast(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < MAX_NODES) {
            val node = stack.removeLast()
            seen++
            val text = runCatching { (node.text ?: node.description)?.trim() }.getOrNull()
            if (!text.isNullOrEmpty()) runCatching { node.bounds() }.getOrNull()?.let { texts += text to it }
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in count - 1 downTo 0) runCatching { node.child(i) }.getOrNull()?.let { stack.addLast(it) }
        }
        val labels = texts.filter { (text, _) -> val lower = text.lowercase(); words.any { it in lower } }
        if (labels.isEmpty()) return ride
        // The label's own text first, then the texts on its row (the value printed beside it).
        val row = labels.flatMap { (label, box) -> listOf(label) + texts.filter { (text, b) -> text != label && sameRow(box, b) }.map { it.first } }
            .map { JeenyLexicon.latinDigits(it) }
        val minutes = ride.tripMinutes ?: row.firstNotNullOfOrNull { BoltScreenReader.MINUTES.group(it, 1)?.toIntOrNull() }
        val km = ride.tripKm ?: row.firstNotNullOfOrNull { JeenyScreenReader.pickupDistanceKm(it) }
        return if (minutes == ride.tripMinutes && km == ride.tripKm) ride else ride.copy(tripMinutes = minutes, tripKm = km)
    }

    private fun sameRow(label: Bounds, other: Bounds): Boolean = (other.top + other.bottom) / 2 in label.top..label.bottom
}
