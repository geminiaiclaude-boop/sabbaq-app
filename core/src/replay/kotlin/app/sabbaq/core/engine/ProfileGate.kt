package app.sabbaq.core.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The gate a screen profile passes before it is published: field samples read without it and with it made live on
 * top of the active policy, plus the fixed negative screens (audit 11 UPG-09/UPG-14). One code for the repair tool on
 * the host (ProfileReplay) and the server's writer, which runs it from the engine package compiled to JavaScript
 * (engineProfileGate, audit 11 UPG-02: no second copy of the reader to drift apart).
 */
object ProfileGate {
    class Row(val id: String?, val reason: String?, val before: SampleReplay.Outcome, val after: SampleReplay.Outcome, val harm: String?)
    /**
     * [broken]: samples the profile applied to that were no offer before it (the screens it is written to repair), and
     * [recovered] those it reads as an offer (Gemini 279 #138): a profile that matches broken screens and repairs fewer
     * than [MIN_RECOVERY_PCT] of them is not the repair, whatever else it does.
     */
    class Result(val refused: List<String>?, val rows: List<Row>, val applied: Int, val offers: Int, val broken: Int = 0, val recovered: Int = 0) {
        val harms: List<String> get() = rows.mapNotNull { r -> r.harm?.let { "${r.id}:$it" } }
        val recovers: Boolean get() = broken == 0 || recovered * 100 >= MIN_RECOVERY_PCT * broken
        val passes: Boolean get() = refused == null && harms.isEmpty() && applied > 0 && recovers
    }

    /** The share of the broken screens a repair must read as offers. */
    const val MIN_RECOVERY_PCT = 80

    fun check(samples: JsonArray, profile: JsonObject, active: JsonObject?, negatives: JsonArray = JsonArray(emptyList())): Result {
        val live = JsonObject(profile + ("mode" to JsonPrimitive("live")))
        // On top of the active policy: its own profiles kept, one with the same id replaced.
        val others = (active?.get("profiles") as? JsonArray).orEmpty().filter { (it as? JsonObject)?.get("id") != live["id"] }
        val body = JsonObject((active ?: JsonObject(mapOf("schema" to JsonPrimitive(5)))) + ("profiles" to JsonArray(others + live)))
        val policy = EnginePolicy.parse(buildJsonObject { put("version", 1); put("body", body) }).getOrElse {
            return Result((it as? EnginePolicy.Invalid)?.errors ?: listOf(it.message ?: "invalid"), emptyList(), 0, 0)
        }
        val base = active?.let { EnginePolicy.parse(buildJsonObject { put("version", 1); put("body", it) }).getOrNull() }
        // The fixed negative screens carry no ride-app version: they are replayed as the version the profile targets, or a
        // profile bound to one version never applied to them and the guard passed everything.
        val target = ((profile["versions"] as? JsonObject)?.get("from") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val rows = ArrayList<Row>()
        var applied = 0; var offers = 0; var broken = 0; var recovered = 0
        for (row in samples + negatives) {
            val o = row as? JsonObject ?: continue
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val root = (o["nodes"] as? JsonArray)?.let { SampleReplay.tree(SampleReplay.nodesOf(it)) } ?: continue
            val provider = s("provider") ?: "jeeny"
            val negative = (o["negative"] as? JsonPrimitive)?.content == "true"
            val version = s("target_app_version") ?: if (negative) target else null
            val before = SampleReplay.read(root, provider, base?.let { EngineConfig(policy = it) } ?: EngineConfig(), version)
            val after = SampleReplay.read(root, provider, EngineConfig(policy = policy), version)
            val harm = if (negative && after.offer) "negative_made_offer" else SampleReplay.harm(before, after, policy.tap.maxTargetShare)
            rows += Row(s("id"), s("reason"), before, after, harm)
            // The fixed set only guards: it never counts as a sample the profile applied to.
            if (negative) continue
            if (after.profile != null) applied++
            if (after.offer) offers++
            // A screen the profile matched that the reader before it took for no offer and no trip: one it should repair.
            if (after.profile != null && !before.offer && !before.trip && !after.trip) {
                broken++
                if (after.offer) recovered++
            }
        }
        return Result(null, rows, applied, offers, broken, recovered)
    }

    /** The result as the server's writer reads it. */
    fun summary(r: Result): JsonObject = buildJsonObject {
        put("passes", r.passes)
        put("applied", r.applied)
        put("offers", r.offers)
        put("broken", r.broken)
        put("recovered", r.recovered)
        r.refused?.let { e -> put("refused", buildJsonArray { e.take(20).forEach { add(JsonPrimitive(it)) } }) }
        put("harms", buildJsonArray { r.harms.take(50).forEach { add(JsonPrimitive(it)) } })
    }
}
