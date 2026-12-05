package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.BilingualTerms
import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EnginePolicy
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
    private val cache = app.sabbaq.core.Platform.concurrentMap<String, List<String>>()

    // A name has two letters or digits once folded (audit 27 N-05: «---» or «!!» were kept and then matched nothing).
    fun clean(typed: List<String>): List<String> = typed.map { it.trim() }
        .filter { it.length in 2..MAX_LENGTH && DecisionEngine.fold(it).count { c -> c.isLetterOrDigit() } >= 2 }
        .distinctBy { DecisionEngine.fold(it) }.take(MAX_PER_ZONE)

    /**
     * True when [destination] names an active zone of [zonesJson] by one of its aliases, or by an alias's
     * other-language form while [rules] allow it.
     */
    fun matches(destination: String?, zonesJson: String, rules: EnginePolicy.DecisionRules = EnginePolicy.DEFAULT.decision): Boolean {
        if (destination.isNullOrBlank() || zonesJson.isBlank() || "aliases" !in zonesJson) return false
        val text = " " + BilingualTerms.words(DecisionEngine.fold(destination)) + " "
        val typed = aliases(zonesJson)
        if (typed.any { BilingualTerms.wholeWordIn(text, it) }) return true
        return rules.otherLanguage && typed.any { a -> (rules.terms.expand(a) - a).any { BilingualTerms.wholeWordIn(text, it) } || rules.terms.compoundIn(text, a) }
    }

    private fun aliases(zonesJson: String): List<String> = cache.getOrPut(zonesJson) {
        if (cache.size > 16) cache.keys.firstOrNull()?.let { cache.remove(it) }   // one out, no cliff (audit 27 M-07)
        runCatching {
            (json.parseToJsonElement(zonesJson) as JsonArray).filterIsInstance<JsonObject>()
                .filter { (it["active"] as? JsonPrimitive)?.booleanOrNull != false }
                .flatMap { z -> (z["aliases"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
                .map { BilingualTerms.words(DecisionEngine.fold(it)) }.filter { it.length >= 2 }.distinct()
        }.getOrDefault(emptyList())
    }
}
