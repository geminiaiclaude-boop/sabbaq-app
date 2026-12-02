package app.sabbaq.core.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A first screen profile written from the field (audit 11 UPG-13): the screens of one broken ride-app version that the
 * built-in reader missed, set against screens of the same app that are no offers. It finds what every missed screen
 * shares and none of the others shows (the markers), the accept control (an accept word, low on the screen, on every
 * missed screen), the fare (a currency next to a number) and the pickup time (a time word after a number), and writes
 * them as selectors. It is a draft in shadow only: the replay's gates and the phones' shadow decide, never this.
 * Null when the missed screens share no accept control (nothing a profile could tap).
 *
 * The accept control is found three ways, the steadiest first (Gemini 279 #45): a view id every missed screen shows low
 * on the screen and that names an accept («btn_accept»), an element's name taken from its description
 * («ride_offer_btn_accept», Jeeny 24.1.0), or an accept word. A control that is no clickable node of its own, or whose
 * clickable parent is a whole card, is tapped on its label: `climb` 1, `max_share` 0.22, `point` "label" (a tap on a
 * clickable card opens the app instead of accepting, handbook 4.8).
 */
object ProfileDraft {
    private data class Seen(val text: String, val top: Double, val clickable: Boolean, val viewId: String? = null, val node: UiNode? = null)
    private val ELEMENT_NAME = Regex("^[a-z]+(_[a-z0-9]+)+$")
    private val ACCEPT_NAME = Regex("(^|_)accept(_|$)")
    private const val CARD_SHARE = 0.25

    fun draft(app: String, version: String, missed: List<UiNode>, others: List<UiNode>, lexicon: JeenyLexicon = JeenyLexicon()): JsonObject? {
        if (missed.isEmpty() || !Regex("^[0-9]{1,4}(\\.[0-9]{1,5}){0,3}$").matches(version)) return null
        val missedTexts = missed.map { texts(it) }
        val otherTexts = others.map { t -> texts(t).map { it.text }.toSet() }
        val shared = missedTexts.map { s -> s.map { it.text }.toSet() }.reduce { a, b -> a intersect b }
        // The accept control, the steadiest selector first: a shared view id naming an accept, a shared element name
        // naming one, then an accept word; each in the lower 60% on every missed screen.
        fun lowOnAll(pick: (Seen) -> Boolean) = missedTexts.all { s -> s.any { pick(it) && it.top >= 0.4 } }
        val sharedIds = missedTexts.map { s -> s.mapNotNull { it.viewId }.toSet() }.reduce { a, b -> a intersect b }
        val acceptId = sharedIds.filter { id -> ACCEPT_NAME.containsMatchIn(id) && lowOnAll { it.viewId == id } }.minByOrNull { it.length }
        val acceptName = shared.filter { t -> ELEMENT_NAME.matches(t) && ACCEPT_NAME.containsMatchIn(t) && lowOnAll { it.text == t } }.minByOrNull { it.length }
        val acceptWord = shared.filter { t -> !ELEMENT_NAME.matches(t) && lexicon.accept.found(t.lowercase()) && lowOnAll { it.text == t } }.minByOrNull { it.length }
        val accept = acceptName ?: acceptWord ?: acceptId ?: return null
        val acceptSelector = when {
            acceptId != null -> buildJsonObject { put("id", acceptId) }
            acceptName != null -> buildJsonObject { put("text", acceptName) }
            else -> buildJsonObject { put("starts", accept) }
        }
        // On a missed screen, the control's node: the one carrying its id, else its label.
        val controls = missedTexts.mapNotNull { s -> s.firstOrNull { (acceptId != null && it.viewId == acceptId) || it.text == accept }?.node }
        val onCard = controls.isNotEmpty() && controls.all(::tappedOnCard)
        // Markers: shared by every missed screen and on no other screen; the accept label first, then the longest one.
        val markers = (listOf(accept) + shared.filter { t -> t != accept && otherTexts.none { t in it } && t.length in 3..40 }
            .sortedByDescending { it.length }.take(1)).filter { t -> otherTexts.none { t in it } || t == accept }
        val currency = missedTexts.flatten().map { it.text }.firstNotNullOfOrNull { t ->
            if (Regex("[0-9]").containsMatchIn(t)) lexicon.currency.first(t)?.trim() else null
        }
        val timeWord = missedTexts.flatten().map { it.text }.firstNotNullOfOrNull { t -> lexicon.time.first(t)?.replace(Regex("[0-9\\s]"), "")?.takeIf { it.isNotEmpty() } }
        val id = (app + "_" + version.replace('.', '_') + "_draft").lowercase().take(32).trimEnd('_')
        return buildJsonObject {
            put("id", id)
            put("app", app)
            put("versions", buildJsonObject { put("from", version); put("to", version) })
            put("mode", "shadow")
            put("kind", "offer")
            // The accept control marks the screen by the same selector it is found by (an id is no text to start with).
            put("when", JsonArray(listOf(acceptSelector) + markers.filter { it != accept }.map { buildJsonObject { put("starts", it) } }))
            put("accept", buildJsonObject {
                put("find", buildJsonArray { add(acceptSelector) })
                if (onCard) { put("climb", 1); put("max_share", 0.22); put("point", "label") }
            })
            currency?.let { c ->
                put("price", buildJsonObject {
                    put("find", buildJsonArray { add(buildJsonObject { put("region", buildJsonArray { add(JsonPrimitive(0.3)); add(JsonPrimitive(1.0)) }); put("contains", c) }) })
                    put("take", "currency_number")
                    put("range", buildJsonArray { add(JsonPrimitive(1)); add(JsonPrimitive(800)) })
                })
            }
            timeWord?.let { w ->
                put("minutes", buildJsonObject {
                    put("find", buildJsonArray { add(buildJsonObject { put("contains", w) }) })
                    put("take", "number")
                    put("range", buildJsonArray { add(JsonPrimitive(0)); add(JsonPrimitive(120)) })
                })
            }
        }
    }

    /** The control is no clickable node of its own and its nearest clickable parent (3 hops) is a whole card, or none is. */
    private fun tappedOnCard(node: UiNode): Boolean {
        if (runCatching { node.isClickable }.getOrDefault(false)) return false
        val screen = generateSequence(node) { runCatching { it.parent() }.getOrNull() }.last()
        val h = runCatching { screen.bounds().let { it.bottom - it.top } }.getOrDefault(0).coerceAtLeast(1).toDouble()
        var p = runCatching { node.parent() }.getOrNull()
        repeat(3) {
            val up = p ?: return true
            if (runCatching { up.isClickable }.getOrDefault(false)) {
                val b = runCatching { up.bounds() }.getOrNull() ?: return true
                return (b.bottom - b.top) / h > CARD_SHARE
            }
            p = runCatching { up.parent() }.getOrNull()
        }
        return true
    }

    private fun texts(root: UiNode): List<Seen> {
        val height = runCatching { root.bounds().bottom }.getOrDefault(0).coerceAtLeast(1).toDouble()
        val out = ArrayList<Seen>()
        val queue = ArrayDeque<UiNode>().apply { add(root) }
        var walked = 0
        while (queue.isNotEmpty() && walked++ < 600) {
            val n = queue.removeFirst()
            val t = (n.text?.takeIf { it.isNotBlank() } ?: n.description)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 60 }
            val id = runCatching { n.viewId }.getOrNull()?.substringAfter(":id/")?.takeIf { Regex("^[A-Za-z0-9_]{1,64}$").matches(it) }
            if (t != null || id != null) out += Seen(t ?: "", runCatching { n.bounds().top }.getOrDefault(0) / height, n.isClickable, id, n)
            for (i in 0 until n.childCount) n.child(i)?.let { queue.add(it) }
        }
        return out
    }
}
