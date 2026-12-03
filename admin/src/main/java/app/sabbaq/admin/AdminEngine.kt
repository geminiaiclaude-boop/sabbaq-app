package app.sabbaq.admin

import app.sabbaq.LocaleManager
import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.SampleReplay
import app.sabbaq.core.engine.GoldenGate
import kotlinx.serialization.json.doubleOrNull
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One published or drafted engine policy (admin_engine_policies, 0031). */
data class EnginePolicyRow(
    val version: Int, val status: String, val note: String?, val body: JsonObject, val rolloutPct: Int,
    val pilot: List<String>, val minAppCode: Int?, val createdAt: Instant?, val createdBy: String?,
    val promotedAt: Instant?, val endedAt: Instant?, val endReason: String?,
    /** When its rollout began, and whether dropping parts of the active one was confirmed (0098, 0146; NAIVE-02). */
    val rolloutAt: Instant? = null, val dropsAck: Boolean = false,
) {
    /** When the guard judges a rollout at 100 %: at once for an upgrade, a day after the rollout when it drops (0103). */
    fun judgedAt(): Instant? = rolloutAt?.takeIf { status == "rollout" && rolloutPct >= 100 }?.let { if (dropsAck) it.plusSeconds(24 * 3600L) else it }

    val tag: String get() = "ep$version"
    val candidate: Boolean get() = status == "pilot" || status == "rollout"

    /** One screen profile a policy carries, as the panel names it. */
    data class Profile(val id: String, val app: String, val versions: String, val mode: String)

    /** The code package (schema 10) the policy sends, its version and mode, or null. */
    val code: Pair<String, String>? get() = (body["code"] as? JsonObject)?.let { c ->
        ((c["version"] as? JsonPrimitive)?.content ?: "?") to ((c["mode"] as? JsonPrimitive)?.content ?: "shadow")
    }

    val profiles: List<Profile> get() = (body["profiles"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { p ->
        val v = p["versions"] as? JsonObject
        fun s(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.content
        Profile(s(p, "id") ?: "?", s(p, "app") ?: "jeeny", listOfNotNull(s(v, "from"), s(v, "to")).distinct().joinToString("–").ifEmpty { "*" },
            s(p, "mode") ?: "shadow")
    }

    /** An active policy the guard still watches: until 48 hours after it became active (0103, 0112). */
    fun guardedUntil(now: Instant = Instant.now()): Instant? =
        promotedAt?.plusSeconds(48 * 3600L)?.takeIf { status == "active" && it.isAfter(now) }
}

/** How phones on one policy read and confirmed (admin_engine_policy_stats). */
data class EngineStats(val tag: String, val devices: Long, val offers: Long, val misses: Long, val confirmed: Long, val unconfirmed: Long) {
    /** Share of offer screens read in full, null without traffic. */
    val readRate: Double? get() = (offers + misses).takeIf { it > 0 }?.let { offers.toDouble() / it }
    val confirmRate: Double? get() = (confirmed + unconfirmed).takeIf { it > 0 }?.let { confirmed.toDouble() / it }
}

/** The server refused a rollout or promotion: its reason and, for «drops_live», what would leave the active policy. */
data class EngineRefusal(val error: String, val dropped: List<String> = emptyList())

/**
 * A draft as the administrator edits it: comma-separated additions and removals per list, the
 * timings as typed and the switches; [body] turns it into the policy JSON the server and phones check.
 * Serializable so the panel keeps an unsaved draft across leaving the page, rotation and the idle lock.
 */
@kotlinx.serialization.Serializable
data class EngineDraft(
    val adds: Map<String, String> = emptyMap(),
    val removes: Map<String, String> = emptyMap(),
    val timing: Map<String, String> = emptyMap(),
    val rereads: String = "",
    val switches: Map<String, Boolean> = emptyMap(),
    val note: String = "",
    /** Jeeny offer without a minutes number: "" built-in, "skip", "unknown", or a number of minutes. */
    val missingMinutes: String = "",
    /** Unknown minutes and a time condition: "" built-in, "pass" or "fail". */
    val unknownTime: String = "",
    /** One time phrase per line, «text = minutes». */
    val phrases: String = "",
    /** Tap rules (schema 5): parents the accept label may climb, the tallest share of the screen a target may take, and the method order. */
    val tapClimb: String = "",
    val tapShare: String = "",
    val tapMethods: String = "",
    /** How a rooted phone writes its touch (schema 14, RootTap.WRITES); "" the built-in sendevent lines. */
    val tapRootWrite: String = "",
    /** Which code runs the accept cycle (schema 14, TapRules.CYCLES); "" the phone's own. */
    val tapCycle: String = "",
    /** The source policy's code package is left out of this draft (audit 21 HIGH-02): it alone is taken back. */
    val dropCode: Boolean = false,
    /** A signed code package pasted from publish_engine.py (§8.2): checked by the phones' own rules and sent as «code». */
    val codeJson: String = "",
    /** Screen profiles as a JSON array (schema 5, docs/REMOTE_ENGINE_V5.md); "" none. */
    val profiles: String = "",
    /** Zone and place rules (schema 5), by key of EnginePolicy.ZONE_KEYS as typed; "" built-in. */
    val zones: Map<String, String> = emptyMap(),
    /** Decision rules (schema 6): the destination hold as typed ("" built-in), each flag, one place group per line. */
    val destinationHold: String = "",
    val decisionFlags: Map<String, Boolean> = emptyMap(),
    val placeTerms: String = "",
    /** How many times an offer waits for its fare or destination, and the clock limit in hours, as typed; "" built-in. */
    val maxHolds: String = "",
    val clockTamperHours: String = "",
    /** Schema 8: how long and how many times an offer waits for its destination's place, as typed; "" built-in. */
    val zoneHold: String = "",
    val zoneHolds: String = "",
    /**
     * What the source policy carries that this editor has no field for (a top-level section such as the schema-10
     * engine package "code", or a key inside a known section, e.g. a newer decision rule), kept as it was and written
     * back by [body]: «start from the active one» must not lose it. Shape: {top: value} or {section: {key: value}}.
     */
    val passthrough: JsonObject = JsonObject(emptyMap()),
    /** The source policy's declared schema when [passthrough] is not empty: what is kept needs at least that schema. */
    val passthroughSchema: Int = 0,
) {
    /** The «decision» section, or null when every rule keeps the built-in value. */
    private fun decision(): JsonObject? {
        val off = EnginePolicy.DecisionRules.FLAGS.keys.filter { decisionFlags[it] == false }
        val groups = placeTerms.lines().map { split(it) }.filter { it.isNotEmpty() }
        if (destinationHold.isBlank() && off.isEmpty() && groups.isEmpty() && maxHolds.isBlank() && clockTamperHours.isBlank() &&
            zoneHold.isBlank() && zoneHolds.isBlank()) return null
        return buildJsonObject {
            // A number stays a number; anything else is sent as typed so the check names the field.
            destinationHold.trim().takeIf { it.isNotEmpty() }?.let { v -> val n = v.toLongOrNull(); if (n != null) put("destination_hold_ms", n) else put("destination_hold_ms", v) }
            off.forEach { put(it, false) }
            zoneHold.trim().takeIf { it.isNotEmpty() }?.let { v -> val n = v.toLongOrNull(); if (n != null) put("zone_hold_ms", n) else put("zone_hold_ms", v) }
            for ((key, text) in listOf("max_holds" to maxHolds, "clock_tamper_hours" to clockTamperHours, "zone_holds" to zoneHolds)) {
                val v = text.trim(); if (v.isEmpty()) continue
                val n = v.toIntOrNull(); if (n != null) put(key, n) else put(key, v)
            }
            if (groups.isNotEmpty()) put("place_terms", buildJsonArray { groups.forEach { g -> add(buildJsonArray { g.forEach { add(JsonPrimitive(it)) } }) } })
        }
    }

    /** The «zones» section, or null when every field keeps the built-in value. */
    private fun zonesJson(): JsonObject? {
        val typed = zones.filterValues { it.isNotBlank() }
        if (typed.isEmpty()) return null
        return buildJsonObject {
            for ((k, v) in typed) {
                val t = v.trim()
                if (k == "geocode_order") putJsonArray(k) { split(t).forEach { add(JsonPrimitive(it)) } }
                else {
                    // A number stays a number; anything else is sent as typed so the check names the field.
                    val whole = t.toLongOrNull(); val real = t.toDoubleOrNull()
                    when { whole != null -> put(k, whole); real != null -> put(k, real); else -> put(k, t) }
                }
            }
        }
    }

    /** The «tap» section, or null when every field keeps the built-in value. */
    private fun tap(): JsonObject? {
        if (tapClimb.isBlank() && tapShare.isBlank() && tapMethods.isBlank() && tapRootWrite.isBlank() && tapCycle.isBlank()) return null
        return buildJsonObject {
            tapClimb.trim().takeIf { it.isNotEmpty() }?.let { v -> val n = v.toIntOrNull(); if (n != null) put("climb_hops", n) else put("climb_hops", v) }
            tapShare.trim().takeIf { it.isNotEmpty() }?.let { v -> val d = v.toDoubleOrNull(); if (d != null) put("max_target_share", d) else put("max_target_share", v) }
            if (tapMethods.isNotBlank()) putJsonArray("methods") { split(tapMethods).forEach { add(JsonPrimitive(it)) } }
            tapRootWrite.trim().takeIf { it.isNotEmpty() }?.let { put("root_write", it) }
            tapCycle.trim().takeIf { it.isNotEmpty() }?.let { put("cycle", it) }
        }
    }

    /** The profiles as JSON; text that is not JSON is sent as a string so the check names the field. */
    private fun profilesJson(): JsonElement? {
        if (profiles.isBlank()) return null
        return runCatching { Json.parseToJsonElement(profiles.trim()) }.getOrElse { JsonPrimitive(profiles) }
    }

    /** The «reading» section, or null when every field keeps the built-in value. */
    private fun reading(): JsonObject? {
        if (missingMinutes.isBlank() && unknownTime.isBlank() && phrases.isBlank()) return null
        return buildJsonObject {
            val m = missingMinutes.trim()
            if (m.isNotEmpty()) { val n = m.toIntOrNull(); if (n != null) put("jeeny_missing_minutes", n) else put("jeeny_missing_minutes", m) }
            if (unknownTime.isNotBlank()) put("unknown_time", unknownTime.trim())
            val lines = phraseLines(phrases)
            if (lines.isNotEmpty()) put("jeeny_time_phrases", buildJsonArray {
                lines.forEach { (text, minutes) -> add(buildJsonObject {
                    put("text", text)
                    // A number stays a number; anything else is sent as typed so the check names the field.
                    val n = minutes.toIntOrNull(); if (n != null) put("minutes", n) else put("minutes", minutes)
                }) }
            })
        }
    }

    /** The policy JSON, its schema the lowest the phone's own check accepts (EnginePolicy.requiredSchema, NAIVE-02). */
    fun body(): JsonObject = withPassthrough(editedBody()).let { built ->
        // A pasted package replaces the kept one; text that is not JSON goes as text so the check names «code».
        val b = if (codeJson.isBlank()) built
            else JsonObject(built + ("code" to (runCatching { Json.parseToJsonElement(codeJson.trim()) }.getOrNull() ?: JsonPrimitive(codeJson))))
        val kept = if (passthrough.isEmpty()) 1 else passthroughSchema
        JsonObject(b + ("schema" to JsonPrimitive(maxOf(EnginePolicy.requiredSchema(b), kept, (b["schema"] as? JsonPrimitive)?.intOrNull ?: 1))))
    }

    /** [built] with every kept key of the source policy put back, and the schema those keys need. */
    private fun withPassthrough(built: JsonObject): JsonObject {
        if (passthrough.isEmpty()) return built
        val out = built.toMutableMap()
        for ((key, kept) in passthrough) {
            if (key == "code" && (dropCode || codeJson.isNotBlank())) continue
            val section = out[key] as? JsonObject
            if (key in EDITED_SECTIONS && kept is JsonObject) {
                // Keys the editor wrote win; the kept ones only fill what it has no field for.
                val merged = kept.toMutableMap(); section?.let { merged.putAll(it) }
                out[key] = JsonObject(merged)
            } else if (key !in out) out[key] = kept
        }
        val computed = (out["schema"] as? JsonPrimitive)?.intOrNull ?: 1
        val needed = maxOf(computed, passthroughSchema, if ("code" in out) 10 else 1)
        out["schema"] = JsonPrimitive(needed)
        return JsonObject(out)
    }

    private fun editedBody(): JsonObject = buildJsonObject {
        val reading = reading()
        val tap = tap()
        val profilesJson = profilesJson()
        val zonesJson = zonesJson()
        val decision = decision()
        // The schema is the phone's own check's (body() and EnginePolicy.requiredSchema, audit 21 NAIVE-02): a chain of
        // conditions here had to be extended by hand with every new schema.
        put("schema", 1)
        put("lists", buildJsonObject {
            for (key in EnginePolicy.LISTS.keys) {
                val add = split(adds[key]); val remove = split(removes[key])
                if (add.isEmpty() && remove.isEmpty()) continue
                put(key, buildJsonObject {
                    if (add.isNotEmpty()) putJsonArray("add") { add.forEach { add(JsonPrimitive(it)) } }
                    if (remove.isNotEmpty()) putJsonArray("remove") { remove.forEach { add(JsonPrimitive(it)) } }
                })
            }
        })
        put("timing", buildJsonObject {
            for ((key, text) in timing) {
                val t = text.trim()
                if (t.isEmpty()) continue
                // A number stays a number; anything else is sent as typed so the check names the field.
                val n = t.toLongOrNull()
                if (n != null) put(key, n) else put(key, t)
            }
            if (rereads.isNotBlank()) put("reread_delays_ms", buildJsonArray {
                split(rereads).forEach { v -> val n = v.toLongOrNull(); add(if (n != null) JsonPrimitive(n) else JsonPrimitive(v)) }
            })
        })
        // Only what differs from the phone's own default (a switch off by default is written when on).
        put("switches", buildJsonObject { switches.forEach { (k, v) -> if (v != EnginePolicy.switchDefault(k)) put(k, v) } })
        reading?.let { put("reading", it) }
        tap?.let { put("tap", it) }
        profilesJson?.let { put("profiles", it) }
        zonesJson?.let { put("zones", it) }
        decision?.let { put("decision", it) }
    }

    /** The draft as the phones would read it, or every reason it would be refused. */
    fun check(): Result<EnginePolicy> = EnginePolicy.parse(buildJsonObject { put("version", 1); put("body", body()) })

    companion object {
        private val prettyJson = Json { prettyPrint = true }

        /** «Start empty»: every list and timing built-in, every switch on. */
        fun blank(): EngineDraft = EngineDraft(switches = EnginePolicy.SWITCHES.associateWith(EnginePolicy::switchDefault))

        private val saveJson = Json { ignoreUnknownKeys = true }

        /** The draft as text for a saved instance state, and back; text from an older layout gives null, not a crash. */
        fun encode(d: EngineDraft): String = saveJson.encodeToString(serializer(), d)
        fun decode(text: String): EngineDraft? = runCatching { saveJson.decodeFromString(serializer(), text) }.getOrNull()

        /** The body sections this editor writes; their unknown keys are kept, everything else at the top is kept whole. */
        private val EDITED_SECTIONS = setOf("lists", "timing", "switches", "reading", "tap", "zones", "decision")
        private val DECISION_FIELDS = setOf("destination_hold_ms", "max_holds", "clock_tamper_hours", "zone_hold_ms", "zone_holds", "place_terms")
        private val READING_FIELDS = setOf("jeeny_missing_minutes", "unknown_time", "jeeny_time_phrases")
        private val TAP_FIELDS = setOf("climb_hops", "max_target_share", "methods", "root_write", "cycle")

        /** What [of] cannot turn into fields: kept for [body] (see [passthrough]). */
        internal fun passthroughOf(body: JsonObject): JsonObject {
            val out = LinkedHashMap<String, JsonElement>()
            fun section(name: String, known: Set<String>) {
                val o = body[name] as? JsonObject ?: return
                val rest = o.filterKeys { it !in known }
                if (rest.isNotEmpty()) out[name] = JsonObject(rest)
            }
            for ((k, v) in body) if (k != "schema" && k != "profiles" && k !in EDITED_SECTIONS) out[k] = v
            section("lists", EnginePolicy.LISTS.keys)
            section("timing", EnginePolicy.TIMING_BOUNDS.keys + "reread_delays_ms")
            section("switches", EnginePolicy.SWITCHES.toSet())
            section("reading", READING_FIELDS)
            section("tap", TAP_FIELDS)
            section("zones", EnginePolicy.ZONE_KEYS)
            section("decision", DECISION_FIELDS + EnginePolicy.DecisionRules.FLAGS.keys)
            return JsonObject(out)
        }

        fun split(text: String?): List<String> = text.orEmpty().split(',', '،', '\n').map { it.trim() }.filter { it.isNotEmpty() }

        /** «text = minutes» lines (also «text: minutes»); a line without a separator keeps an empty minutes field. */
        fun phraseLines(text: String): List<Pair<String, String>> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            // «=» when there is one: a phrase with «:» in it is not cut there (audit A6-07); «:» only without «=».
            val cut = line.lastIndexOf('=').takeIf { it >= 0 } ?: line.lastIndexOf(':')
            if (cut < 0) line to "" else line.substring(0, cut).trim() to line.substring(cut + 1).trim()
        }

        /** A draft that starts from a published policy's body. */
        fun of(body: JsonObject): EngineDraft {
            val lists = body["lists"] as? JsonObject
            fun words(key: String, part: String) = ((lists?.get(key) as? JsonObject)?.get(part) as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.content }.joinToString("، ")
            val timing = body["timing"] as? JsonObject
            val switches = body["switches"] as? JsonObject
            val reading = body["reading"] as? JsonObject
            val tap = body["tap"] as? JsonObject
            val zones = body["zones"] as? JsonObject
            val decision = body["decision"] as? JsonObject
            val kept = passthroughOf(body)
            return EngineDraft(
                passthrough = kept,
                passthroughSchema = if (kept.isEmpty()) 0 else (body["schema"] as? JsonPrimitive)?.intOrNull ?: 0,
                destinationHold = (decision?.get("destination_hold_ms") as? JsonPrimitive)?.content.orEmpty(),
                maxHolds = (decision?.get("max_holds") as? JsonPrimitive)?.content.orEmpty(),
                clockTamperHours = (decision?.get("clock_tamper_hours") as? JsonPrimitive)?.content.orEmpty(),
                zoneHold = (decision?.get("zone_hold_ms") as? JsonPrimitive)?.content.orEmpty(),
                zoneHolds = (decision?.get("zone_holds") as? JsonPrimitive)?.content.orEmpty(),
                decisionFlags = EnginePolicy.DecisionRules.FLAGS.keys.associateWith { (decision?.get(it) as? JsonPrimitive)?.booleanOrNull ?: true },
                placeTerms = (decision?.get("place_terms") as? JsonArray).orEmpty().mapNotNull { g ->
                    (g as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.joinToString(", ")
                }.joinToString("\n"),
                zones = EnginePolicy.ZONE_KEYS.mapNotNull { k ->
                    when (val v = zones?.get(k)) {
                        is JsonArray -> k to v.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(", ")
                        is JsonPrimitive -> k to v.content
                        else -> null
                    }
                }.toMap(),
                tapClimb = (tap?.get("climb_hops") as? JsonPrimitive)?.content.orEmpty(),
                tapShare = (tap?.get("max_target_share") as? JsonPrimitive)?.content.orEmpty(),
                tapMethods = (tap?.get("methods") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(", "),
                tapRootWrite = (tap?.get("root_write") as? JsonPrimitive)?.content.orEmpty(),
                tapCycle = (tap?.get("cycle") as? JsonPrimitive)?.content.orEmpty(),
                profiles = body["profiles"]?.let { prettyJson.encodeToString(JsonElement.serializer(), it) }.orEmpty(),
                missingMinutes = (reading?.get("jeeny_missing_minutes") as? JsonPrimitive)?.content.orEmpty(),
                unknownTime = (reading?.get("unknown_time") as? JsonPrimitive)?.content.orEmpty(),
                phrases = (reading?.get("jeeny_time_phrases") as? JsonArray).orEmpty().mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    "${(o["text"] as? JsonPrimitive)?.content.orEmpty()} = ${(o["minutes"] as? JsonPrimitive)?.content.orEmpty()}"
                }.joinToString("\n"),
                adds = EnginePolicy.LISTS.keys.associateWith { words(it, "add") }.filterValues { it.isNotEmpty() },
                removes = EnginePolicy.LISTS.keys.associateWith { words(it, "remove") }.filterValues { it.isNotEmpty() },
                timing = EnginePolicy.TIMING_BOUNDS.keys.mapNotNull { k -> (timing?.get(k) as? JsonPrimitive)?.content?.let { k to it } }.toMap(),
                rereads = (timing?.get("reread_delays_ms") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(", "),
                switches = EnginePolicy.SWITCHES.associateWith { (switches?.get(it) as? JsonPrimitive)?.booleanOrNull ?: EnginePolicy.switchDefault(it) },
            )
        }
    }
}

/** A field sample replayed with two policies. */
data class ReplayDiff(val id: Long, val provider: String, val reason: String, val before: SampleReplay.Outcome, val after: SampleReplay.Outcome) {
    val changed: Boolean get() = before != after
}

/** The administration's engine-policy calls and their wording; parsing is tolerant row by row. */
object AdminEngine {
    /**
     * The value of the timing [key] (TIMING_BOUNDS) for the policy editor's «built-in» hint (audit 23 A-15: the
     * engine reads its fields by name, so this lookup is the administration's alone).
     */
    fun timingValue(t: EnginePolicy.Timing, key: String): Long = when (key) {
        "post_accept_timeout_ms" -> t.postAcceptTimeoutMs; "same_ride_cooldown_ms" -> t.sameRideCooldownMs
        "post_click_suppress_ms" -> t.postClickSuppressMs; "global_click_cooldown_ms" -> t.globalClickCooldownMs
        "late_capture_delay_ms" -> t.lateCaptureDelayMs; "turbo_same_offer_ms" -> t.turboSameOfferMs
        "price_hold_ms" -> t.priceHoldMs
        "probe_interval_ms" -> t.probeIntervalMs
        "bolt_price_hold_ms" -> t.boltPriceHoldMs
        "click_retry_gap_ms" -> t.clickRetryGapMs
        "click_retry_window_ms" -> t.clickRetryWindowMs
        "bolt_click_retry_window_ms" -> t.boltClickRetryWindowMs
        "subtree_parse_budget_ms" -> t.subtreeParseBudgetMs
        "probe_budget_ms" -> t.probeBudgetMs
        "booked_read_idle_budget_ms" -> t.bookedReadIdleBudgetMs
        "late_capture_budget_ms" -> t.lateCaptureBudgetMs
        "min_tap_hold_ms" -> t.minTapHoldMs
        "semantic_cap_ms" -> t.semanticCapMs
        "notif_grace_ms" -> t.notifGraceMs
        "retake_after_ms" -> t.retakeAfterMs
        "retakes" -> t.retakes
        "rewarm_idle_ms" -> t.rewarmIdleMs
        "aim_memo_ms" -> t.aimMemoMs
        // Every TIMING_BOUNDS key has its field (AuditReport23Test): a key without one is a code error, not 0 ms.
        else -> error("unknown timing $key")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val ar: Boolean get() = LocaleManager.isArabic()

    suspend fun policies(): Result<List<EnginePolicyRow>> = AdminNetwork.adminRpc("admin_engine_policies").mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e -> row(e as? JsonObject ?: return@mapNotNull null) }
    }

    internal fun row(o: JsonObject): EnginePolicyRow? {
        return EnginePolicyRow(
        version = o.int("version") ?: return null, status = o.str("status") ?: return null, note = o.str("note"),
        body = o["body"] as? JsonObject ?: return null, rolloutPct = o.int("rollout_pct") ?: 0,
        pilot = (o["pilot_drivers"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content },
        minAppCode = o.int("min_app_code"), createdAt = o.instant("created_at"), createdBy = o.str("created_by"),
        promotedAt = o.instant("promoted_at"), endedAt = o.instant("ended_at"), endReason = o.str("end_reason"),
        rolloutAt = o.instant("rollout_at"), dropsAck = o.bool("drops_ack") == true,
        )
    }

    /**
     * What a draft changes against the active policy, key by key (§8.1): «+ section.key», «− section.key», «~ section.key»,
     * seen while editing instead of at the server's refusal.
     */
    fun bodyDiff(active: JsonObject?, draft: JsonObject): List<String> {
        val a = active ?: JsonObject(emptyMap())
        val out = ArrayList<String>()
        for (section in (a.keys + draft.keys).filter { it != "schema" }.sorted()) {
            val x = a[section]; val y = draft[section]
            if (x is JsonObject && y is JsonObject) {
                for (k in (x.keys + y.keys).sorted()) when {
                    k !in x -> out += "+ $section.$k"
                    k !in y -> out += "− $section.$k"
                    x[k] != y[k] -> out += "~ $section.$k"
                }
            } else when {
                x == null -> out += "+ $section"
                y == null -> out += "− $section"
                x != y -> out += "~ $section"
            }
        }
        return out
    }

    /** The code engine's outcomes per policy on the phones (admin_code_engine_stats, 0146; §8.2). */
    data class CodeOutcome(val tag: String, val outcome: String, val n: Long, val devices: Long)

    suspend fun codeStats(hours: Int = 24): Result<List<CodeOutcome>> =
        AdminNetwork.adminRpc("admin_code_engine_stats", buildJsonObject { put("p_hours", hours) }).mapCatching { body ->
            (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
                CodeOutcome(o.str("tag") ?: return@mapNotNull null, o.str("outcome") ?: return@mapNotNull null,
                    (o["n"] as? JsonPrimitive)?.longOrNull ?: 0, (o["devices"] as? JsonPrimitive)?.longOrNull ?: 0)
            }
        }

    /** One policy's shadow comparison (admin_code_shadow_report, 0189): agreements, differences by field, read time. */
    data class ShadowRow(val tag: String, val agree: Long, val differ: Long, val devices: Long, val msP50: Long?, val fields: Map<String, Long>) {
        val compared: Long get() = agree + differ
        /** Agreements of all comparisons, 0–100; null with none. */
        val agreePct: Int? get() = if (compared > 0) ((agree * 100 + compared / 2) / compared).toInt() else null
    }

    suspend fun shadowReport(hours: Int = 24): Result<List<ShadowRow>> =
        AdminNetwork.adminRpc("admin_code_shadow_report", buildJsonObject { put("p_hours", hours) }).mapCatching { body -> shadowRows(body) }

    internal fun shadowRows(body: String): List<ShadowRow> =
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
            fun n(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: (o[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toLong()
            ShadowRow(o.str("tag") ?: return@mapNotNull null, n("agree") ?: 0, n("differ") ?: 0, n("devices") ?: 0, n("ms_p50"),
                (o["fields"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.longOrNull?.let { k to it } }.toMap())
        }

    /** A differing field in words. */
    fun shadowField(field: String, ar: Boolean): String = when (field) {
        "offer" -> if (ar) "رأى عرضًا والآخر لا" else "an offer one saw and the other not"
        "accept_target" -> if (ar) "زر القبول" else "the accept button"
        "price" -> if (ar) "الأجرة" else "the fare"
        "minutes" -> if (ar) "الدقائق" else "the minutes"
        "destination" -> if (ar) "الوجهة" else "the destination"
        "trip" -> if (ar) "شاشة الرحلة" else "the trip screen"
        "payment" -> if (ar) "طريقة الدفع" else "the payment"
        "meta" -> if (ar) "التقييم أو «انتظر ووفّر»" else "the rating or «wait and save»"
        "decision" -> if (ar) "القرار (قبول أو رفض)" else "the decision (accept or reject)"
        else -> field
    }

    /** One policy's two lines: how often they agree, on how many devices and how fast; then what differed, most first. */
    fun shadowLines(r: ShadowRow, ar: Boolean): Pair<String, String?> {
        val pct = r.agreePct?.let { "$it%" } ?: "—"
        val speed = r.msP50?.let { if (ar) " · زمن قراءة الحزمة الوسيط $it م.ث" else " · package read time median $it ms" }.orEmpty()
        val first = if (ar) "${r.tag}: تتفق في $pct (${r.agree} من ${r.compared} مقارنة) على ${r.devices} جهاز$speed"
            else "${r.tag}: agrees in $pct (${r.agree} of ${r.compared} comparisons) on ${r.devices} devices$speed"
        val second = r.fields.entries.sortedByDescending { it.value }.takeIf { it.isNotEmpty() }?.joinToString(" · ") { "${shadowField(it.key, ar)} ${it.value}" }
            ?.let { if (ar) "اختلفت في: $it" else "Differed in: $it" }
        return first to second
    }

    /** A ride-app version stopped at once (audit 21 HIGH-02): no tap on any of its screens, by a «block» profile. */
    val BLOCK_APPS = listOf("jeeny", "bolt", "petra")
    private val BLOCK_VERSION = Regex("^[0-9]{1,4}(\\.[0-9]{1,5}){0,3}$")

    /**
     * The active policy (or the built-in one) with a «block» profile for [app] [version] added: every screen of that
     * version, so nothing is tapped there until the profile is taken out. Null for an app or version the phones refuse.
     */
    fun emergencyBlock(active: EnginePolicyRow?, app: String, version: String, ar: Boolean): EngineDraft? {
        val v = version.trim()
        if (app !in BLOCK_APPS || !BLOCK_VERSION.matches(v)) return null
        val id = ("block_${app}_" + v.replace('.', '_')).take(32)
        val base = active?.body ?: JsonObject(emptyMap())
        val profile = buildJsonObject {
            put("id", id); put("app", app); put("mode", "block")
            put("versions", buildJsonObject { put("from", v); put("to", v) })
            put("when", buildJsonArray { add(buildJsonObject { put("region", buildJsonArray { add(JsonPrimitive(0.0)); add(JsonPrimitive(1.0)) }) }) })
        }
        val others = (base["profiles"] as? JsonArray).orEmpty().filterNot { (it as? JsonObject)?.get("id")?.let { e -> (e as? JsonPrimitive)?.content } == id }
        val body = JsonObject(base + ("profiles" to JsonArray(others + profile)) +
            ("schema" to JsonPrimitive(maxOf((base["schema"] as? JsonPrimitive)?.intOrNull ?: 1, 5))))
        return EngineDraft.of(body).copy(note = if (ar) "حظر طارئ: $app $v" else "Emergency block: $app $v")
    }

    /** A save: the new version, or the reasons it was refused, and what it would drop from the active one (0098). */
    data class Saved(val version: Int?, val errors: List<String>, val dropped: List<String> = emptyList())

    /** The new draft's version, or the reasons it was refused (checked here first, then by the server). */
    suspend fun save(draft: EngineDraft): Result<Pair<Int?, List<String>>> {
        draft.check().exceptionOrNull()?.let { return Result.success(null to ((it as? EnginePolicy.Invalid)?.errors ?: listOf("body"))) }
        return AdminNetwork.adminRpc("admin_save_engine_policy", buildJsonObject {
            put("p_body", draft.body()); put("p_note", draft.note.trim().take(300).ifBlank { null })
        }).mapCatching { body ->
            val o = json.parseToJsonElement(body) as JsonObject
            if (o.bool("ok") == true) (o.int("version") to emptyList())
            // A refusal without its reasons is said, never silence (audit 21 HIGH-03).
            else null to (o["errors"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.ifEmpty { listOf(o.str("error") ?: "refused") }
        }
    }

    /** The golden samples (Gemini 279 #141, 0203): screens whose right reading an administrator confirmed. */
    suspend fun goldens(): Result<List<GoldenGate.Golden>> = AdminNetwork.adminRpc("admin_golden_list", buildJsonObject { }).mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val root = sampleTree(o["nodes"] as? JsonArray) ?: return@mapNotNull null
            GoldenGate.Golden((o["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null, o.str("provider") ?: "jeeny",
                o.str("target_app_version"), root, o.bool("offer") == true, (o["price"] as? JsonPrimitive)?.doubleOrNull,
                o.int("minutes"), o.bool("trip") == true)
        }
    }

    /** A draft read over every golden sample; null when there are none to read. */
    suspend fun goldenCheck(policy: EnginePolicy): Result<GoldenGate.Report?> = goldens().map { list ->
        if (list.isEmpty()) null else GoldenGate.evaluate(list, EngineConfig(policy = policy)) { System.nanoTime() }
    }

    /** [save] with the server's «dropped» list read too (audit 21 HIGH-03: it warned before the rollout, and was ignored). */
    suspend fun saveWithDrops(draft: EngineDraft): Result<Saved> {
        draft.check().exceptionOrNull()?.let { return Result.success(Saved(null, (it as? EnginePolicy.Invalid)?.errors ?: listOf("body"))) }
        // No draft that reads a golden sample otherwise is saved (Gemini 279 #141); a list that cannot be read is said.
        val parsed = draft.check().getOrNull()
        if (parsed != null) {
            val report = goldenCheck(parsed).getOrElse { return Result.failure(it) }
            if (report != null && !report.passes) {
                return Result.success(Saved(null, report.misses.take(3).map { "golden:${it.what}:${it.id}" }))
            }
        }
        return AdminNetwork.adminRpc("admin_save_engine_policy", buildJsonObject {
            put("p_body", draft.body()); put("p_note", draft.note.trim().take(300).ifBlank { null })
        }).mapCatching { body ->
            val o = json.parseToJsonElement(body) as JsonObject
            val dropped = (o["dropped"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            if (o.bool("ok") == true) Saved(o.int("version"), emptyList(), dropped)
            else Saved(null, (o["errors"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.ifEmpty { listOf(o.str("error") ?: "refused") }, dropped)
        }
    }

    /**
     * null on success, otherwise the server's refusal. «drops_live» (0098) carries what the policy would take away from
     * the active one; [allowDrop] sends it anyway, on the administrator's explicit confirmation.
     */
    suspend fun rollout(version: Int, pilot: List<String>, pct: Int, minAppCode: Int?, allowDrop: Boolean = false): Result<EngineRefusal?> {
        if (pct !in 0..100 || pilot.size > 200) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_engine_policy_rollout", buildJsonObject {
            put("p_version", version); putJsonArray("p_pilot") { pilot.forEach { add(JsonPrimitive(it)) } }
            put("p_pct", pct); put("p_min_app_code", minAppCode)
            if (allowDrop) put("p_allow_drop", true)
        }).mapCatching(::refusal)
    }

    suspend fun promote(version: Int, allowDrop: Boolean = false): Result<EngineRefusal?> =
        AdminNetwork.adminRpc("admin_engine_policy_promote", buildJsonObject {
            put("p_version", version); if (allowDrop) put("p_allow_drop", true)
        }).mapCatching(::refusal)

    suspend fun rollback(version: Int, reason: String): Result<String?> =
        AdminNetwork.adminRpc("admin_engine_policy_rollback", buildJsonObject {
            put("p_version", version); put("p_reason", reason.trim().take(200).ifBlank { null })
        }).mapCatching(::okOrError)

    suspend fun stats(hours: Int): Result<List<EngineStats>> =
        AdminNetwork.adminRpc("admin_engine_policy_stats", buildJsonObject { put("p_hours", hours.coerceIn(1, 720)) }).mapCatching { body ->
            (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun l(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: 0L
                EngineStats(o.str("tag") ?: return@mapNotNull null, l("devices"), l("offers"), l("misses"), l("confirmed"), l("unconfirmed"))
            }
        }

    /** The latest field samples (any status), each read with [current] and with [draft]. */
    suspend fun replay(current: EnginePolicy, draft: EnginePolicy, limit: Int = 50): Result<List<ReplayDiff>> =
        AdminNetwork.adminRpc("admin_screen_samples", buildJsonObject { put("p_status", null as String?); put("p_limit", limit.coerceIn(1, 100)) })
            .mapCatching { body ->
                (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                    val reason = o.str("reason").orEmpty()
                    // A notification sample is lines, not a screen: read as the notification path reads it (SampleReplay).
                    if (reason.startsWith("notif_")) {
                        val lines = (o["nodes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("t") }
                        return@mapNotNull ReplayDiff(id, o.str("provider") ?: "jeeny", reason,
                            SampleReplay.readNotification(lines, EngineConfig(policy = current)),
                            SampleReplay.readNotification(lines, EngineConfig(policy = draft)))
                    }
                    val root = sampleTree(o["nodes"] as? JsonArray) ?: return@mapNotNull null
                    val provider = o.str("provider") ?: "jeeny"
                    ReplayDiff(id, provider, reason,
                        SampleReplay.read(root, provider, EngineConfig(policy = current), o.str("target_app_version")),
                        SampleReplay.read(root, provider, EngineConfig(policy = draft), o.str("target_app_version")))
                }
            }

    /** The sample's nodes (c, v, b, k, e, t, d) as a tree; the reader's own «SabbaqRead» node is left out. */
    internal fun sampleTree(nodes: JsonArray?): SampleReplay.Node? = SampleReplay.tree(nodes.orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        if (o.str("c") == "SabbaqRead") return@mapNotNull null
        val b = (o["b"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }?.takeIf { it.size == 4 } ?: return@mapNotNull null
        SampleReplay.Node(o.str("t"), o.str("c"), o.str("v"), o.bool("k") == true, o.bool("e") != false, Bounds(b[0], b[1], b[2], b[3]), o.int("d") ?: return@mapNotNull null,
            description = o.str("cd"), parentIndex = o.int("p") ?: -1)
    })

    private fun okOrError(body: String): String? {
        val o = json.parseToJsonElement(body) as JsonObject
        return if (o.bool("ok") == true) null else o.str("error") ?: "failed"
    }

    internal fun refusal(body: String): EngineRefusal? {
        val o = json.parseToJsonElement(body) as JsonObject
        if (o.bool("ok") == true) return null
        return EngineRefusal(o.str("error") ?: "failed", (o["dropped"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content })
    }

    /** One item the server says a policy would drop from the active one («lists:<list>:+word», «timing:<key>», …), in words. */
    fun droppedLabel(item: String): String {
        val parts = item.split(':', limit = 3)
        return when (parts[0]) {
            "lists" -> {
                val word = parts.getOrNull(2).orEmpty()
                val removal = word.startsWith("-")
                listLabel(parts.getOrNull(1).orEmpty()) + " — " + (if (removal) (if (ar) "حذف " else "removal of ") else "") + "«" + word.drop(1) + "»"
            }
            "timing" -> timingLabel(parts.getOrNull(1).orEmpty())
            "switches" -> switchLabel(parts.getOrNull(1).orEmpty()) + (if (ar) " (مطفأ الآن)" else " (off now)")
            "profile" -> (if (ar) "ملف الشاشة " else "Screen profile ") + parts.getOrNull(1).orEmpty()
            "code" -> if (ar) "حزمة المحرك بالكود" else "The engine code package"
            else -> item
        }
    }

    fun listLabel(key: String): String = (if (ar) LIST_AR else LIST_EN)[key] ?: key

    /** Jeeny 24.1.0's offer screen (2026-11-08), the example the administration starts a profile from. */
    val PROFILE_EXAMPLE = """[
  {
    "id": "jeeny_24_1_offer",
    "app": "jeeny",
    "versions": {"from": "24.1.0"},
    "mode": "shadow",
    "kind": "offer",
    "when": [{"starts": "قبول العرض"}],
    "accept": {"find": [{"starts": "قبول العرض"}], "climb": 3, "max_share": 0.25, "point": "label"},
    "price": {"find": [{"in": "accept"}, {"contains": "ر.س", "region": [0.3, 1.0]}], "take": "currency_number", "range": [1, 800]},
    "minutes": {"find": [{"contains": "يبعد"}, {"contains": "دقيقة"}], "take": "number", "range": [0, 120]}
  }
]"""

    private val PROFILE_INDEX = Regex("profiles\\[(\\d+)]")

    /** The profiles text formatted one key per line, with the phone's own check of it (audit 21 HIGH-03.1). */
    fun formatProfiles(text: String): Result<Pair<String, List<String>>> = runCatching {
        val el = Json.parseToJsonElement(text.trim())
        val pretty = Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), el)
        val errors = ArrayList<String>()
        app.sabbaq.core.engine.ScreenProfile.parseAll(el, errors)
        pretty to errors
    }

    /** The engine package's refusals (schema 10, audit 21 HIGH-03.3). */
    private fun codeLabel(code: String): String = if (ar) when (code) {
        "code" -> "حزمة الكود: يجب أن تكون كائن JSON."
        "code:keys" -> "حزمة الكود: مفاتيحها الست بالضبط (version وapi وurl وsha256 وsig وmode)."
        "code:version" -> "حزمة الكود: رقم الإصدار خارج حدوده."
        "code:api" -> "حزمة الكود: رقم واجهة الجسر لا يعرفه الجوال."
        "code:url" -> "حزمة الكود: رابط https ينتهي بـ.js بلا مسافات."
        "code:sha256" -> "حزمة الكود: البصمة 64 خانة ست عشرية."
        "code:sig" -> "حزمة الكود: التوقيع base64 ضمن حده."
        "code:mode" -> "حزمة الكود: الوضع shadow أو live."
        else -> "حزمة الكود: «${code.substringAfter(':')}» غير صالح."
    } else when (code) {
        "code" -> "Code package: must be a JSON object."
        "code:keys" -> "Code package: exactly its six keys (version, api, url, sha256, sig, mode)."
        "code:version" -> "Code package: the version is out of bounds."
        "code:api" -> "Code package: the bridge API is not one the phone knows."
        "code:url" -> "Code package: an https link ending in .js, no spaces."
        "code:sha256" -> "Code package: the digest is 64 hex characters."
        "code:sig" -> "Code package: the signature is base64 within its limit."
        "code:mode" -> "Code package: the mode is shadow or live."
        else -> "Code package: «${code.substringAfter(':')}» is invalid."
    }

    /** One refusal reason in words. */
    fun errorLabel(code: String): String {
        if (code == "code" || code.startsWith("code:")) return codeLabel(code)
        // A golden sample this draft reads otherwise (Gemini 279 #141): which one and how.
        Regex("^golden:([a-z_]+):(\\d+)$").matchEntire(code)?.let { m ->
            val id = m.groupValues[2]
            val what = when (m.groupValues[1]) {
                "offer" -> if (ar) "لم تعد عرضًا" else "is no longer an offer"
                "false_offer" -> if (ar) "صارت عرضًا وهي ليست عرضًا" else "became an offer, and it is none"
                "price" -> if (ar) "تغيّرت أجرتها" else "its fare changed"
                "minutes" -> if (ar) "تغيّرت دقائقها" else "its minutes changed"
                "trip" -> if (ar) "لم تعد شاشة رحلة" else "is no longer a trip screen"
                else -> if (ar) "صارت شاشة رحلة" else "became a trip screen"
            }
            return if (ar) "العيّنة الذهبية $id $what بهذه المسودة، فلم تُحفظ." else "Golden sample $id $what with this draft, so it was not saved."
        }
        // Every «the policy needs a newer schema», by number (audit 21 HIGH-03.3: 3, 4 and 10 were unnamed).
        Regex("^schema_needs_(\\d+)$").matchEntire(code)?.let { m ->
            val n = m.groupValues[1]
            return if (ar) "هذه الإعدادات تحتاج الصيغة $n؛ أعد إنشاء المسودة لتُحسب الصيغة." else "These settings need schema $n; recreate the draft so the schema is worked out."
        }
        if (code.startsWith("profiles")) {
            // A code without an index is about the whole list, never «profile null» (audit 21 HIGH-03.2).
            val n = PROFILE_INDEX.find(code)?.groupValues?.get(1)?.toIntOrNull()?.plus(1)
            if (n == null && code != "profiles" && code != "profiles:too_many") {
                return if (ar) "ملفات الشاشات: «${code.substringAfter(':', code)}» غير صالح." else "Screen profiles: «${code.substringAfter(':', code)}» is invalid."
            }
            val field = code.substringAfter(':', "").ifEmpty { code }
            return when {
                code == "profiles" -> if (ar) "ملفات الشاشات: يجب أن تكون مصفوفة JSON صحيحة." else "Screen profiles: must be a valid JSON array."
                code == "profiles:too_many" -> if (ar) "ملفات الشاشات: 20 ملفًا على الأكثر." else "Screen profiles: at most 20."
                field == "duplicate_id" -> if (ar) "ملف الشاشة $n: المعرّف مكرر." else "Screen profile $n: duplicate id."
                field == "accept_required" -> if (ar) "ملف الشاشة $n: ملف العرض يحتاج «accept» إلا في وضع block." else "Screen profile $n: an offer profile needs «accept» unless it is block."
                else -> if (ar) "ملف الشاشة $n: الحقل «$field» غير صالح (انظر docs/REMOTE_ENGINE_V5.md)." else "Screen profile $n: field «$field» is invalid (see docs/REMOTE_ENGINE_V5.md)."
            }
        }
        if (code.startsWith("tap:") || code.startsWith("unknown_tap:")) return if (ar) when (code.substringAfter(':')) {
            "climb_hops" -> "النقر: الصعود من 0 إلى 6."
            "max_target_share" -> "النقر: أطول هدف بين 0.05 و1.0."
            "methods" -> "النقر: الطرق من semantic وparent وgesture، بلا تكرار."
            "root_write" -> "النقر: كتابة لمسة root إما sendevent أو binary."
            "cycle" -> "النقر: دورة القبول إما phone أو machine."
            else -> "النقر: حقل غير معروف."
        } else "Tapping: climb 0–6, tallest target 0.05–1.0, methods from semantic, parent, gesture without repeats, root write sendevent or binary, cycle phone or machine."
        if (code.startsWith("zones:") || code.startsWith("unknown_zones:")) return if (ar)
            "المناطق والأماكن: «${code.substringAfter(':')}» خارج حدوده (البُعد 1–50 كم، الحفظ 0–3600000، النطاق 0.2–3 درجة، الطريق 30000–600000، والمصادر من server وphone وphoton وnominatim بلا تكرار)."
            else "Zones and places: «${code.substringAfter(':')}» is out of bounds (distance 1–50 km, keep 0–3600000, region 0.2–3°, corridor 30000–600000, sources from server, phone, photon, nominatim without repeats)."
        if (code.startsWith("decision") || code.startsWith("unknown_decision:")) return if (ar)
            "منطق القرار: «${code.substringAfter(':', code)}» غير صالح (الانتظار 0–600 مللي ثانية، والمفاتيح تشغيل أو إيقاف، وكل سطر في أسماء الأماكن من 2 إلى 6 كلمات بين 2 و40 حرفًا، و40 سطرًا على الأكثر)."
            else "Decision rules: «${code.substringAfter(':', code)}» is invalid (hold 0–600 ms, switches on or off, each place line 2–6 words of 2–40 characters, at most 40 lines)."
        if (code == "schema_needs_7" || code == "schema_needs_8" || code == "schema_needs_9" || code == "schema_needs_11" || code == "schema_needs_12") return if (ar) "هذه الإعدادات تحتاج صيغة أحدث؛ أعد إنشاء المسودة."
            else "These settings need a newer schema; recreate the draft."
        if (code == "schema_needs_6") return if (ar) "منطق القرار يحتاج الصيغة 6؛ أعد إنشاء المسودة." else "Decision rules need schema 6; recreate the draft."
        if (code == "schema_needs_5") return if (ar) "النقر وملفات الشاشات تحتاج الصيغة 5؛ أعد إنشاء المسودة." else "Taps and screen profiles need schema 5; recreate the draft."
        val (kind, key) = code.substringBefore(':') to code.substringAfter(':', "")
        val what = if (key.isEmpty()) "" else if (key in EnginePolicy.LISTS) listLabel(key) else key
        return if (ar) when (kind) {
            "entry" -> "$what: كلمة أو معرّف غير صالح (الكلمة حتى 40 حرفًا، والمعرّف حروف إنجليزية وأرقام و_ فقط)."
            "list" -> "$what: حتى 60 إضافة و60 حذفًا."
            "empty" -> "$what: لا يجوز حذف كل ما في القائمة."
            "timing" -> "$what: خارج الحدود المسموحة."
            "switch" -> "$what: يجب أن يكون تشغيلًا أو إيقافًا."
            "reading" -> when (key) {
                "jeeny_missing_minutes" -> "العرض قبل أن تكتب جيني رقم الدقائق: اختر «كالمرجع» أو «مجهولة» أو عددًا من 0 إلى 60."
                "unknown_time" -> "الدقائق المجهولة: «تمر» أو «ترفض» فقط."
                "jeeny_time_phrases" -> "عبارات الوقت: حتى 20 سطرًا، كل سطر «نص = دقائق»، والنص حتى 40 حرفًا والدقائق 0–120."
                else -> "قسم القراءة غير صالح."
            }
            "schema", "schema_needs_2" -> "إصدار صيغة السياسة غير صحيح؛ أعد إنشاء المسودة."
            "too_many_drafts" -> "يوجد 20 مسودة؛ احذف أو انشر بعضها أولًا."
            else -> "حقل غير معروف: $code"
        } else when (kind) {
            "entry" -> "$what: invalid word or id (words up to 40 characters; ids letters, digits and _ only)."
            "list" -> "$what: up to 60 additions and 60 removals."
            "empty" -> "$what: the list cannot be emptied."
            "timing" -> "$what: outside the allowed bounds."
            "switch" -> "$what: must be on or off."
            "reading" -> when (key) {
                "jeeny_missing_minutes" -> "Offer without a minutes number: choose «reference», «unknown» or 0–60 minutes."
                "unknown_time" -> "Unknown minutes: «pass» or «fail» only."
                "jeeny_time_phrases" -> "Time phrases: up to 20 lines «text = minutes», text up to 40 characters, minutes 0–120."
                else -> "The reading section is invalid."
            }
            "schema", "schema_needs_2" -> "Wrong policy schema; recreate the draft."
            "too_many_drafts" -> "There are 20 drafts; publish or remove some first."
            else -> "Unknown field: $code"
        }
    }

    fun statusLabel(s: String): String = if (ar) when (s) {
        "draft" -> "مسودة"; "pilot" -> "تجربة على سائقين"; "rollout" -> "طرح تدريجي"; "active" -> "المعتمدة"
        "retired" -> "سابقة"; "rolled_back" -> "متراجع عنها"; else -> s
    } else when (s) {
        "draft" -> "Draft"; "pilot" -> "Pilot"; "rollout" -> "Rolling out"; "active" -> "Active"
        "retired" -> "Retired"; "rolled_back" -> "Rolled back"; else -> s
    }

    fun rolloutErrorLabel(code: String): String = if (ar) when (code) {
        "nobody" -> "اختر سائقًا للتجربة أو نسبة أكبر من صفر."
        "unknown_driver" -> "أحد سائقي التجربة غير موجود."
        "other_candidate" -> "توجد سياسة أخرى قيد التجربة؛ اعتمدها أو أوقفها أولًا."
        "not_rollable", "not_candidate", "not_live" -> "حالة السياسة لا تسمح بهذا الإجراء الآن؛ حدّث الصفحة."
        "drops_live" -> "هذه السياسة تُسقط شيئًا مما يعمل الآن؛ ابدأ من المعتمدة."
        else -> "رفض الخادم الإجراء."
    } else when (code) {
        "nobody" -> "Choose a pilot driver or a share above zero."
        "unknown_driver" -> "A pilot driver does not exist."
        "other_candidate" -> "Another policy is being tried; promote or stop it first."
        "not_rollable", "not_candidate", "not_live" -> "The policy's state does not allow this now; refresh."
        "drops_live" -> "This policy drops something that works now; start from the active one."
        else -> "The server refused it."
    }

    fun timingLabel(key: String): String = if (ar) when (key) {
        "post_accept_timeout_ms" -> "مهلة تأكيد القبول"; "same_ride_cooldown_ms" -> "مهلة الطلب نفسه بعد النقر"
        "post_click_suppress_ms" -> "تجاهل الطلب نفسه بعد النقر"; "global_click_cooldown_ms" -> "أقل فاصل بين نقرتين"
        "late_capture_delay_ms" -> "انتظار القراءة بعد التيربو"; "turbo_same_offer_ms" -> "نافذة الطلب نفسه في التيربو"
        "price_hold_ms" -> "انتظار سعر متأخر"
        "bolt_price_hold_ms" -> "انتظار سعر متأخر في بولت"
        "click_retry_gap_ms" -> "الفاصل بين إعادات النقر"
        "click_retry_window_ms" -> "مدة إعادة النقر"
        "bolt_click_retry_window_ms" -> "مدة إعادة النقر في بولت"
        "subtree_parse_budget_ms" -> "مهلة قراءة جزء الشاشة"
        "probe_budget_ms" -> "مهلة الفحص السريع للعرض"
        "booked_read_idle_budget_ms" -> "مهلة القراءة الكاملة"
        "late_capture_budget_ms" -> "مهلة القراءة بعد التيربو"
        "min_tap_hold_ms" -> "مدة الضغطة العادية"
        "semantic_cap_ms" -> "أقصى انتظار لاستجابة الضغط المباشر"
        "notif_grace_ms" -> "انتظار نافذة جيني قبل القبول من الإشعار"
        "retake_after_ms" -> "إعادة النقر إن بقيت بطاقة العرض ظاهرة بعد (0 = لا إعادة)"
        "retakes" -> "أقصى مرات إعادة النقر على العرض نفسه"
        "rewarm_idle_ms" -> "إعادة تسخين النقر والقراءة بعد خمول (0 = عند الاتصال فقط)"
        "aim_memo_ms" -> "مدة صلاحية تصويب اللمسة للعرض نفسه (0 = قراءة كل مرة)"
        else -> key
    } else key.removeSuffix("_ms").replace('_', ' ')

    /** The decision rules' switches (schema 6). */
    fun decisionLabel(key: String): String = if (ar) when (key) {
        "keep_condition_reason" -> "رفض السعر أو الوقت يبقى سببه (لا يُنسب إلى المنطقة)"
        "other_language" -> "الكلمات وأسماء المناطق تطابق مقابلها في اللغة الأخرى"
        "other_language_whole_word" -> "المقابل في اللغة الأخرى كلمة كاملة فقط"
        "alias_without_location" -> "اسم المنطقة المتجنَّبة يرفض بلا موقع السائق"
        "bypass_needs_price" -> "تجاوز الوقت بالسعر يحتاج سعرًا أكبر من صفر"
        "unread_price_passes" -> "الأجرة التي لم يقرأها سبّاق لا ترفض العرض"
        "weak_accept_not_offer" -> "كلمة قبول ضعيفة بجانب مبلغ ليست عرضًا فائتًا (الرئيسية والأرباح)"
        "turbo_waits_for_every_condition" -> "نقرة التيربو الفورية تنتظر كل شرط مفعّل (الإطفاء = قائمة المرجع)"
        "skip_needless_holds" -> "لا انتظار للأجرة أو الوجهة إن لم تغيّر القرار (الإطفاء = الانتظار كما كان)"
        "three_valued_or" -> "في «أو»: ما لم يُقرأ (الأجرة، الوجهة) لا يكفي وحده للقبول؛ يجب أن ينجح شرط مقروء (الإطفاء = قاعدة 1.5 كما هي)"
        else -> key
    } else when (key) {
        "keep_condition_reason" -> "A price or time rejection keeps its reason (not blamed on a zone)"
        "other_language" -> "Keywords and zone names match their other-language form"
        "other_language_whole_word" -> "The other-language form matches whole words only"
        "alias_without_location" -> "An avoided zone's name rejects without the driver's position"
        "bypass_needs_price" -> "The time bypass needs a price above zero"
        "unread_price_passes" -> "A fare Sabbaq could not read never rejects the offer"
        "weak_accept_not_offer" -> "A weak accept word beside an amount is no missed offer (home, earnings)"
        "turbo_waits_for_every_condition" -> "Turbo's instant tap waits for every condition that is on (off = the reference list)"
        "skip_needless_holds" -> "No wait for a fare or destination that cannot change the decision (off = wait as before)"
        "three_valued_or" -> "Under «or», what was not read (fare, destination) never accepts alone; a read condition must pass (off = rule 1.5 as it is)"
        else -> key
    }

    fun switchLabel(key: String): String = if (ar) when (key) {
        "root_tap" -> "النقر بصلاحية root"; "turbo" -> "التيربو"; "partial_reread" -> "إعادة قراءة العرض الناقص"
        "learned_id_fallback" -> "زر القبول بمعرّفه المتعلَّم"; "beside_reject_fallback" -> "زر القبول بجانب الرفض"
        "missed_offer_watch" -> "رصد الطلبات الفائتة"; "paused_reminder" -> "تنبيه «سبّاق متوقف»"
        "post_click_retry" -> "إعادة النقر والعرض ظاهر"
        "split_fare" -> "السعر المنفصل عن عملته"
        "trip_mode" -> "وضع الرحلة"
        "setup_moves" -> "التنقل في إعدادات الجوال"
        "notification_accept" -> "القبول من إشعار العرض (الشاشة مطفأة أو مقفلة)"
        "adaptive_tap_order" -> "ترتيب طرق النقر يتعلّمه الجوال من تأكيداته"
        "direct_id_path" -> "قراءة عرض بولت وبترا بمعرّفاته قبل الشاشة كاملة (مطفأ حتى تثبته العيّنات)"
        else -> key
    } else key.replace('_', ' ')

    private val LIST_AR = mapOf(
        "jeeny.accept" to "جيني: كلمات زر القبول", "jeeny.strong_accept" to "جيني: كلمات القبول الصريحة", "jeeny.reject" to "جيني: كلمات الرفض",
        "jeeny.rule" to "جيني: نصوص القواعد", "jeeny.online" to "جيني: شاشة «متصل»", "jeeny.active_ride" to "جيني: عبارات الرحلة الجارية",
        "jeeny.time_words" to "جيني: وحدات الوقت", "jeeny.time_hints" to "جيني: تلميحات الوقت", "jeeny.currency" to "جيني: العملة",
        "jeeny.noise" to "جيني: نصوص ليست عناوين", "jeeny.unit" to "جيني: وحدات المسافة", "jeeny.card" to "جيني: الدفع بالبطاقة",
        "jeeny.cash" to "جيني: الدفع نقدًا", "jeeny.network" to "جيني: رسائل انقطاع الشبكة",
        "bolt.noise" to "بولت: نصوص ليست عناوين", "bolt.card" to "بولت: الدفع بالبطاقة", "bolt.cash" to "بولت: الدفع نقدًا",
        "bolt.active_words" to "بولت: عبارات الرحلة الجارية", "bolt.accept_words" to "بولت: كلمات زر القبول", "bolt.active_ids" to "بولت: معرّفات الرحلة الجارية",
        "bolt.ignored_ids" to "بولت: معرّفات تُتجاهل", "bolt.accept_ids" to "بولت: معرّفات زر القبول", "bolt.price_ids" to "بولت: معرّفات السعر",
        "petra.noise" to "بترا: نصوص ليست عناوين", "petra.trip_words" to "بترا: عبارات الرحلة الجارية", "petra.accept_words" to "بترا: كلمات زر القبول", "petra.trip_ids" to "بترا: معرّفات الرحلة الجارية",
        "petra.cancel_ids" to "بترا: معرّفات شاشة الإلغاء", "petra.ignored_ids" to "بترا: معرّفات تُتجاهل", "petra.accept_ids" to "بترا: معرّفات زر القبول",
        "petra.reject_ids" to "بترا: معرّفات زر الرفض", "petra.price_ids" to "بترا: معرّفات السعر", "petra.time_ids" to "بترا: معرّفات الوقت",
        "verify.still_offer" to "التأكيد بعد النقر: نصوص «العرض ما زال ظاهرًا»", "verify.active_ride" to "التأكيد بعد النقر: نصوص «بدأت الرحلة»",
        "host.offer_signal" to "كلمات تجعل الشاشة تستحق القراءة (عملة، وقت، قبول، رفض)",
        "setup.no_restrictions" to "إعدادات الجوال: «بدون قيود»",
        "setup.background" to "إعدادات الجوال: النشاط في الخلفية",
        "setup.background_text" to "إعدادات الجوال: نص «الخلفية مسموحة»",
        "setup.auto_launch" to "إعدادات الجوال: السماح بالتشغيل التلقائي",
        "setup.autostart" to "إعدادات الجوال: شاشة التشغيل التلقائي",
        "setup.vivo_power" to "إعدادات الجوال: طاقة الخلفية (فيفو)",
        "setup.quick_freeze" to "إعدادات الجوال: التجميد السريع",
        "setup.cleanup" to "إعدادات الجوال: التنظيف عند القفل",
        "setup.never_sleeping" to "إعدادات الجوال: تطبيقات لا تنام (سامسونج)",
        "setup.memory_excluded" to "إعدادات الجوال: المستثناة من التنظيف",
        "setup.app_launch" to "إعدادات الجوال: إدارة تشغيل التطبيق",
        "setup.manual_sheet" to "إعدادات الجوال: نافذة الإدارة اليدوية",
        "setup.battery_entry" to "إعدادات الجوال: بند استخدام البطارية",
        "setup.battery_menu" to "إعدادات الجوال: قائمة البطارية",
        "setup.apps_menu" to "إعدادات الجوال: قائمة التطبيقات",
        "setup.picker" to "إعدادات الجوال: شاشة اختيار التطبيقات",
        "setup.vivo_battery_menu" to "إعدادات الجوال: قائمة البطارية (فيفو)",
        "setup.special_access" to "إعدادات الجوال: الوصول الخاص",
        "setup.toolbox" to "إعدادات الجوال: صندوق الأدوات",
        "setup.main_menu" to "إعدادات الجوال: القائمة الرئيسية",
        "setup.memory_menu" to "إعدادات الجوال: الذاكرة",
        "trip.petra_go_offline" to "وضع الرحلة: بترا «عدم الإتاحة»",
        "trip.petra_confirm" to "وضع الرحلة: بترا «تأكيد»",
        "trip.petra_offline" to "وضع الرحلة: بترا أصبح غير متاح",
        "trip.petra_prompt" to "وضع الرحلة: بترا سؤال التأكيد",
        "trip.jeeny_available" to "وضع الرحلة: جيني «متاح الآن»",
        "trip.jeeny_busy" to "وضع الرحلة: جيني «مشغول»",
        "trip.jeeny_end" to "وضع الرحلة: جيني «إنهاء الاتصال»",
        "trip.jeeny_offline" to "وضع الرحلة: جيني أصبح غير متاح",
        "trip.jeeny_menu" to "وضع الرحلة: جيني زر القائمة",
        "trip.petra_go_online" to "بعد الرحلة: بترا زر العودة متاحًا",
        "trip.jeeny_go_online" to "بعد الرحلة: جيني زر العودة متاحًا",
        "maps.jeeny" to "الخريطة: زر الاتجاهات في جيني",
        "maps.petra" to "الخريطة: زر التنقل في بترا",
        "maps.google" to "الخريطة: كلمة «جوجل» في بترا",
        "maps.bolt_ids" to "الخريطة: معرّف زر التنقل في بولت",
        "jeeny.earn_words" to "جيني: عبارات الربح («ستربح»)",
        "jeeny.spoken_minutes" to "جيني: دقائق مكتوبة بالكلمات (= دقيقة)",
        "bolt.net_words" to "بولت: كلمة «صافي»",
        "bolt.trip_length" to "بولت: مدة الرحلة (ليست وقت الوصول)",
        "bolt.offer_evidence" to "بولت: قرائن العرض للزر بلا نص",
        "petra.card_ids" to "بترا: معرّفات بطاقة العرض",
        "petra.point_label_ids" to "بترا: معرّفات عنوان النقطة",
        "petra.point_subtitle_ids" to "بترا: معرّفات نص النقطة",
        "petra.pickup_labels" to "بترا: «نقطة الانطلاق»",
        "petra.dropoff_labels" to "بترا: «نقطة الوصول»",
        "apps.jeeny_packages" to "جيني: أسماء حزم إضافية (إن غيّرت جيني اسم تطبيقها)",
        "apps.bolt_packages" to "بولت: أسماء حزم إضافية",
        "apps.petra_packages" to "بترا: أسماء حزم إضافية",
        "zones.street_words" to "أسماء الأماكن: كلمات تُحذف من اسم الشارع اللاتيني (Rd، St…)",
        "zones.son_words" to "أسماء الأماكن: كلمات «ابن» اللاتينية (Ibn، Bin…)",
    )
    private val LIST_EN = EnginePolicy.LISTS.keys.associateWith { k -> k.replace('.', ' ').replace('_', ' ') }

    /** Every list label exists in both languages (AdminEngineTest). */
    internal val arabicLabels: Map<String, String> get() = LIST_AR

}
