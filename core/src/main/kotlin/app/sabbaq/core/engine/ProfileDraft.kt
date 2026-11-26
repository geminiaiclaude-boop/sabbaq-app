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
 */
object ProfileDraft {
    private data class Seen(val text: String, val top: Double, val clickable: Boolean)

    fun draft(app: String, version: String, missed: List<UiNode>, others: List<UiNode>, lexicon: JeenyLexicon = JeenyLexicon()): JsonObject? {
        if (missed.isEmpty() || !Regex("^[0-9]{1,4}(\\.[0-9]{1,5}){0,3}$").matches(version)) return null
        val missedTexts = missed.map { texts(it) }
        val otherTexts = others.map { t -> texts(t).map { it.text }.toSet() }
        val shared = missedTexts.map { s -> s.map { it.text }.toSet() }.reduce { a, b -> a intersect b }
        // The accept control: an accept word in the lower 60% on every missed screen, its shortest label.
        val accept = shared.filter { t -> lexicon.accept.found(t.lowercase()) && missedTexts.all { s -> s.any { it.text == t && it.top >= 0.4 } } }
            .minByOrNull { it.length } ?: return null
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
            put("when", JsonArray(markers.map { buildJsonObject { put("starts", it) } }))
            put("accept", buildJsonObject { put("find", buildJsonArray { add(buildJsonObject { put("starts", accept) }) }) })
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

    private fun texts(root: UiNode): List<Seen> {
        val height = runCatching { root.bounds().bottom }.getOrDefault(0).coerceAtLeast(1).toDouble()
        val out = ArrayList<Seen>()
        val queue = ArrayDeque<UiNode>().apply { add(root) }
        var walked = 0
        while (queue.isNotEmpty() && walked++ < 600) {
            val n = queue.removeFirst()
            val t = (n.text ?: n.description)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 60 }
            if (t != null) out += Seen(t, runCatching { n.bounds().top }.getOrDefault(0) / height, n.isClickable)
            for (i in 0 until n.childCount) n.child(i)?.let { queue.add(it) }
        }
        return out
    }
}
