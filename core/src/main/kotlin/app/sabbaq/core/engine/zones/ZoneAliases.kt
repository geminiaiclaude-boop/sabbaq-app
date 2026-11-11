package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The other names a driver gives a zone («الجامعة الأردنية», «UJ»). A ride app's address often says a name no map
 * knows, so the zone's polygon alone cannot place it. A name matches whole words only: «UJ» is not inside «Bujairi».
 */
object ZoneAliases {
    const val MAX_PER_ZONE = 10
    const val MAX_LENGTH = 60
    private val json = Json { ignoreUnknownKeys = true }
    // Keyed by the list itself: two lists with the same hash must never share aliases.
    private val cache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    fun clean(typed: List<String>): List<String> = typed.map { it.trim() }.filter { it.length in 2..MAX_LENGTH }
        .distinctBy { DecisionEngine.fold(it) }.take(MAX_PER_ZONE)

    /** True when [destination] names an active zone of [zonesJson] by one of its aliases. */
    fun matches(destination: String?, zonesJson: String): Boolean {
        if (destination.isNullOrBlank() || zonesJson.isBlank() || "aliases" !in zonesJson) return false
        val text = " " + words(DecisionEngine.fold(destination)) + " "
        return aliases(zonesJson).any { " $it " in text }
    }

    private fun words(folded: String) = folded.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(Regex("\\s+"), " ")

    private fun aliases(zonesJson: String): List<String> = cache.getOrPut(zonesJson) {
        if (cache.size > 16) cache.clear()
        runCatching {
            (json.parseToJsonElement(zonesJson) as JsonArray).filterIsInstance<JsonObject>()
                .filter { (it["active"] as? JsonPrimitive)?.booleanOrNull != false }
                .flatMap { z -> (z["aliases"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
                .flatMap { app.sabbaq.core.engine.BilingualTerms.expand(DecisionEngine.fold(it)) }
                .map { words(it) }.filter { it.length >= 2 }.distinct()
        }.getOrDefault(emptyList())
    }
}
