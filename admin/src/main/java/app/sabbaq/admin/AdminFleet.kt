package app.sabbaq.admin

import app.sabbaq.core.SharedLexicon
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.network.FleetParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add

/** The administration side of 0016: version report, learning report and lexicon, release publishing. */
object AdminFleet {
    private val json = Json { ignoreUnknownKeys = true }

    data class VersionRow(
        val version: String, val devices: Long, val drivers: Long, val accepted: Long, val confirmed: Long,
        val unconfirmed: Long, val readMisses: Long, val rejected: Long, val crashes: Long, val systemKills: Long, val tapP50Ms: Long?,
        /** Screens that were not offers (the ride app's waiting screen, a trip); 0052, absent before it. */
        val otherScreens: Long = 0L,
        /** Whether the forced update lets it run, its real offers and its taps, its last report (0093); null before it. */
        val running: Boolean? = null, val offers: Long? = null, val taps: Long? = null, val lastSeen: java.time.Instant? = null,
        /** The build's first report in the period (0093 sends it); its days out divide its kills. */
        val firstSeen: java.time.Instant? = null,
    )
    data class MakerRow(val maker: String, val devices: Long, val atRisk: Long, val systemKills: Long)
    data class ExitRow(val version: String, val reason: String, val count: Long)
    data class VersionReport(val versions: List<VersionRow>, val makers: List<MakerRow>, val exits: List<ExitRow>)

    /** [category] is accept, time or currency from 0087 (what the hourly learning would propose); empty before it. */
    data class Candidate(val word: String, val onButton: Boolean, val count: Long, val drivers: Long, val category: String = "")
    data class Signature(val provider: String, val targetVersion: String, val detail: String, val count: Long)
    data class Miss(val provider: String, val targetVersion: String, val stage: String, val reason: String, val count: Long)
    data class LearningReport(
        val lexicon: SharedLexicon, val candidates: List<Candidate>, val signatures: List<Signature>,
        val misses: List<Miss>, val newSamples: Long,
    )

    data class Proposal(
        val id: Long, val category: String, val word: String, val status: String,
        val drivers: Long, val samples: Long, val shadowHits: Long, val shadowDrivers: Long,
        /** Proposed from an offer a driver accepted by hand after Sabbaq missed it (0023). */
        val fromManualAccept: Boolean = false,
        /** Drivers whose phone read a trip or non-offer screen as an offer with the word (0161): never adopted alone. */
        val falseOffers: Long = 0,
    )

    suspend fun proposals(): Result<List<Proposal>> = AdminNetwork.adminRpc("admin_lexicon_proposals").mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray ?: throw FeatureException(FeatureFailure.UNAVAILABLE)).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Proposal(o.l("id"), o.s("category"), o.s("word"), o.s("status"), o.l("drivers"), o.l("samples"), o.l("shadow_hits"), o.l("shadow_drivers"),
                (o["confirmed_by_manual"] as? JsonPrimitive)?.booleanOrNull == true, o.l("shadow_fp"))
        }
    }

    /** approve / reject / revert one proposal. */
    /** One redacted screen a phone sent (0016): why, from which app version, and its texts in screen order. */
    data class ScreenSample(
        val id: Long, val receivedAt: String, val provider: String, val targetVersion: String, val appVersion: String,
        val reason: String, val status: String, val texts: List<String>, val sabbaqRead: String?,
        /** The sample's nodes as the phone sent them (c, v, b, k, e, t, d, p): its tree, and what a profile reads (§8.4). */
        val nodes: JsonArray = JsonArray(emptyList()),
    )

    /** One node's line in the tree view: indented by depth, its class, id, clickable mark and text. */
    fun treeLines(nodes: JsonArray, max: Int = 200): List<String> = nodes.mapNotNull { it as? JsonObject }.filter { it.s("c") != "SabbaqRead" }.take(max).map { n ->
        val depth = (n["d"] as? JsonPrimitive)?.intOrNull ?: 0
        "  ".repeat(depth.coerceAtMost(12)) + listOfNotNull(n.s("c").substringAfterLast('.').ifBlank { null }, n.s("v").ifBlank { null }?.let { "#$it" },
            if ((n["k"] as? JsonPrimitive)?.booleanOrNull == true) "●" else null, n.s("t").ifBlank { null }?.let { "«${it.take(40)}»" }).joinToString(" ")
    }

    /**
     * What the screen profiles in [profilesJson] read on this sample, and how the active policy reads it, off the phone and
     * with no request (§8.4); a refusal names the profile's first fault.
     */
    fun tryProfiles(sample: ScreenSample, profilesJson: String, active: app.sabbaq.core.engine.EnginePolicy): Result<Pair<app.sabbaq.core.engine.SampleReplay.Outcome, app.sabbaq.core.engine.SampleReplay.Outcome>> = runCatching {
        val root = AdminEngine.sampleTree(sample.nodes) ?: throw IllegalArgumentException("no tree")
        val profiles = json.parseToJsonElement(profilesJson.trim())
        val body = kotlinx.serialization.json.buildJsonObject { put("schema", JsonPrimitive(13)); put("profiles", profiles) }
        val policy = app.sabbaq.core.engine.EnginePolicy.parse(kotlinx.serialization.json.buildJsonObject { put("version", JsonPrimitive(1)); put("body", body) }).getOrThrow()
        val before = app.sabbaq.core.engine.SampleReplay.read(root, sample.provider, app.sabbaq.core.engine.EngineConfig(policy = active), sample.targetVersion)
        val after = app.sabbaq.core.engine.SampleReplay.read(root, sample.provider, app.sabbaq.core.engine.EngineConfig(policy = policy), sample.targetVersion)
        before to after
    }

    /**
     * The screens the phones sent by themselves: offers that could not be read, taps Android did not
     * confirm, offers taken by hand after a miss, and one rejected offer a day with what Sabbaq read
     * (`check_price`/`check_time`, node SabbaqRead). Nothing here waits on a driver reporting it.
     */
    const val SAMPLES_CAP = 40

    /** This sample kept as a golden one (Gemini 279 #141): what it must read as, confirmed by the administrator. */
    suspend fun goldenAdd(id: Long, offer: Boolean, price: Double?, minutes: Int?, trip: Boolean): Result<Boolean> =
        AdminNetwork.adminRpc("admin_golden_add", kotlinx.serialization.json.buildJsonObject {
            put("p_sample_id", id); put("p_offer", offer); put("p_price", price); put("p_minutes", minutes); put("p_trip", trip)
        }).mapCatching { body -> ((json.parseToJsonElement(body) as? JsonObject)?.get("ok") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" }

    suspend fun samples(status: String?): Result<List<ScreenSample>> = AdminNetwork.adminRpc("admin_screen_samples", buildJsonObject {
        put("p_status", status)
        put("p_limit", SAMPLES_CAP)
    }).mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray ?: throw FeatureException(FeatureFailure.UNAVAILABLE)).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val nodes = o.rows("nodes")
            ScreenSample(o.l("id"), o.s("received_at"), o.s("provider"), o.s("target_app_version"), o.s("app_version"), o.s("reason"), o.s("status"),
                nodes.filter { it.s("c") != "SabbaqRead" }.map { it.s("t") }.filter { it.isNotBlank() },
                nodes.firstOrNull { it.s("c") == "SabbaqRead" }?.s("t"), (o["nodes"] as? JsonArray) ?: JsonArray(emptyList()))
        }
    }

    suspend fun markSample(id: Long, status: String): Result<Unit> {
        if (status !in setOf("new", "reviewed", "ignored")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_mark_screen_sample", buildJsonObject { put("p_id", id); put("p_status", status) }).map { }
    }

    suspend fun decide(id: Long, decision: String): Result<Unit> {
        if (decision !in setOf("approve", "reject", "revert")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_decide_proposal", buildJsonObject { put("p_id", id); put("p_decision", decision) }).map { }
    }

    suspend fun runLearning(): Result<Unit> = AdminNetwork.adminRpc("admin_run_learning").map { }

    data class Adoption(val version: String, val drivers: Long)
    data class Release(val release: app.sabbaq.core.AppRelease, val adoption: List<Adoption>)

    /**
     * A build's version code from the stamp in its name («2.0.3-20261104.1518»): whole minutes since 2020-01-01 UTC, as
     * app/build.gradle.kts stamps it and the server's private.app_code_of reads it; null for a name without a stamp.
     */
    /**
     * What the server would refuse in a release (0111 and admin_publish_app_update), said before the confirmation:
     * an https link ending in .apk, a 64-hex hash, a size, a name whose stamp is its code within a minute, a code above
     * the published one and a minimum not above it. Null when it may be sent.
     */
    fun releaseProblem(code: String, name: String, url: String, sha: String, size: String, minCode: String, published: Long?, ar: Boolean): String? {
        fun t(a: String, e: String) = if (ar) a else e
        val c = code.toLongOrNull() ?: return t("رقم الإصدار مطلوب.", "The version code is required.")
        if (!url.startsWith("https://") || !url.endsWith(".apk") || url.any { it.isWhitespace() }) return t("الرابط https ينتهي بـ.apk.", "The link is https and ends in .apk.")
        if (!Regex("^[0-9a-f]{64}$").matches(sha)) return t("البصمة 64 خانة ست عشرية.", "The hash is 64 hex characters.")
        if ((size.toLongOrNull() ?: 0) <= 0) return t("حجم الملف بالبايت مطلوب.", "The file size in bytes is required.")
        if (name.isNotBlank()) codeOfName(name)?.let { stamped -> if (kotlin.math.abs(stamped - c) > 1) return t("ختم الاسم لا يطابق رقم الإصدار ($stamped).", "The name's stamp does not match the code ($stamped).") }
        if (published != null && c <= published) return t("الرقم يجب أن يكون أكبر من المنشور ($published).", "The code must be above the published one ($published).")
        minCode.toLongOrNull()?.let { if (it > c) return t("الحد الأدنى لا يتجاوز رقم الإصدار.", "The minimum may not be above the version code.") }
        return null
    }

    fun codeOfName(name: String): Long? {
        val m = Regex("-(\\d{4})(\\d{2})(\\d{2})\\.(\\d{2})(\\d{2})$").find(name.trim()) ?: return null
        val (y, mo, d, h, mi) = m.destructured
        return runCatching {
            val at = java.time.LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt()).toEpochSecond(java.time.ZoneOffset.UTC)
            (at - 1_577_836_800L) / 60L
        }.getOrNull()
    }

    /** The first published build that shows the administration's photos and voice notes (0033; handbook «مراسلة الدعم»). */
    const val SUPPORT_MEDIA_BUILD = "2.0.3-20261104.1518"

    /** Whether a driver's build cannot show the administration's photos and voice notes; false when its name tells no code. */
    fun lacksSupportMedia(version: String?): Boolean {
        val code = version?.let(::codeOfName) ?: return false
        return code < (codeOfName(SUPPORT_MEDIA_BUILD) ?: return false)
    }

    /** Drivers a new minimum stops: on a build below it ([blocked]), and on builds whose name tells no code ([unknown]). */
    data class ReleaseImpact(val blocked: Long, val unknown: Long)

    fun releaseImpact(adoption: List<Adoption>, minCode: Long?): ReleaseImpact {
        if (minCode == null || minCode <= 0L) return ReleaseImpact(0, 0)
        var blocked = 0L; var unknown = 0L
        for (a in adoption) when (val code = codeOfName(a.version)) {
            null -> unknown += a.drivers
            else -> if (code < minCode) blocked += a.drivers
        }
        return ReleaseImpact(blocked, unknown)
    }

    suspend fun versionReport(): Result<VersionReport> = AdminNetwork.adminRpc("admin_version_report").mapCatching { body ->
        val o = obj(body)
        VersionReport(
            versions = o.rows("versions").map {
                VersionRow(it.s("app_version"), it.l("devices"), it.l("drivers"), it.l("accepted"), it.l("confirmed"),
                    it.l("unconfirmed"), it.l("read_misses"), it.l("rejected_by_conditions"), it.l("crashes"), it.l("system_kills"),
                    it.lOrNull("tap_p50_ms"), it.lOrNull("other_screens") ?: 0L,
                    running = (it["running"] as? JsonPrimitive)?.booleanOrNull,
                    offers = it.lOrNull("offers"), taps = it.lOrNull("taps"),
                    lastSeen = it.s("last_seen").takeIf { s -> s.isNotEmpty() }?.let { s -> runCatching { java.time.OffsetDateTime.parse(s).toInstant() }.getOrNull() },
                    firstSeen = it.s("first_seen").takeIf { s -> s.isNotEmpty() }?.let { s -> runCatching { java.time.OffsetDateTime.parse(s).toInstant() }.getOrNull() })
            },
            makers = o.rows("manufacturers").map { MakerRow(it.s("manufacturer").ifEmpty { "?" }, it.l("devices"), it.l("at_risk"), it.l("system_kills")) },
            exits = o.rows("exit_reasons").map { ExitRow(it.s("app_version"), it.s("reason_code"), it.l("count")) },
        )
    }

    /** A ride app's name for the administration, in the in-force language. */
    fun appName(provider: String, ar: Boolean): String = when (provider) {
        "jeeny" -> if (ar) "جيني" else "Jeeny"
        "bolt" -> if (ar) "بولت" else "Bolt"
        "petra" -> if (ar) "بترا" else "Petra"
        else -> provider
    }

    /** The part of an offer the reader could not find, in words («no_minutes» → «الدقائق لم تُقرأ»); null when unknown. */
    fun missingPart(code: String, ar: Boolean): String? = when (code) {
        "no_minutes" -> if (ar) "الدقائق لم تُقرأ" else "minutes not read"
        "no_price" -> if (ar) "الأجرة لم تُقرأ" else "fare not read"
        "no_accept" -> if (ar) "زر القبول لم يُقرأ" else "accept button not read"
        "no_data" -> if (ar) "الأجرة والوقت لم يُقرآ" else "fare and time not read"
        else -> null
    }

    /**
     * A sample's texts for reading: a mask from a phone before verbatim samples (0087) — one letter repeated, «aaaa»,
     * «ااااا», «IIII» — shows as «…», and a text left with nothing else is dropped.
     */
    fun readableTexts(texts: List<String>): List<String> = texts.mapNotNull { t ->
        t.split(' ').map { w -> if (w.trimEnd(',', '.', '،').let { it.length >= 3 && it.all { c -> c == it[0] } && it[0].isLetter() }) "…" else w }
            .joinToString(" ").replace(Regex("…( …)+"), "…").trim().takeIf { it.isNotEmpty() && it != "…" }
    }

    /** One line of «how the accept control was found»: a ride-app version and how its confirmed accepts were tapped. */
    data class AcceptWay(val provider: String, val targetVersion: String, val word: Int, val viewId: String, val count: Long)

    /**
     * The confirmed accepts in [signatures], one row per ride-app version and way of finding the button. The report's
     * ACCEPT_LEARNED rows also hold screen-profile results, shadow reads and missing map buttons, and each confirmed
     * accept carries the nodes it read (n=…), so the raw rows were dozens of near-identical codes (owner, 2026-11-14).
     */
    fun acceptWays(signatures: List<Signature>): List<AcceptWay> = signatures.mapNotNull { s ->
        val fields = s.detail.split(',').mapNotNull { f -> f.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val word = fields["aw"]?.toIntOrNull() ?: return@mapNotNull null
        AcceptWay(s.provider, s.targetVersion, word, fields["vid"].orEmpty().ifEmpty { "none" }, s.count)
    }.groupBy { listOf(it.provider, it.targetVersion, it.word.toString(), it.viewId) }
        .map { (_, rows) -> rows.first().copy(count = rows.sumOf { it.count }) }
        .sortedByDescending { it.count }

    /** How [way] found the button, in words: the accept word itself, the learned button id, or the button's place. */
    fun acceptWayLabel(way: AcceptWay, ar: Boolean): String {
        val words = app.sabbaq.core.engine.JeenyLexicon.ACCEPT
        return when {
            way.word >= 0 && way.provider == "jeeny" && way.word < words.size ->
                if (ar) "بكلمة «${words[way.word]}»" else "by the word “${words[way.word]}”"
            way.word == app.sabbaq.core.engine.JeenyScreenReader.LEARNED_ACCEPT_ID ->
                if (ar) "بالزر المتعلَّم «${way.viewId}»" else "by the learned button “${way.viewId}”"
            way.viewId != "none" -> if (ar) "بمعرّف الزر «${way.viewId}»" else "by the button id “${way.viewId}”"
            else -> if (ar) "بموضع الزر في شاشة العرض" else "by the button's place on the offer screen"
        }
    }

    suspend fun learningReport(): Result<LearningReport> = AdminNetwork.adminRpc("admin_learning_report").mapCatching { body ->
        val o = obj(body)
        LearningReport(
            lexicon = (o["lexicon"] as? JsonObject)?.let(FleetParser::lexicon) ?: SharedLexicon(),
            candidates = o.rows("candidate_words").map {
                Candidate(it.s("word"), (it["on_button"] as? JsonPrimitive)?.contentOrNull == "true", it.l("count"), it.l("drivers"),
                    (it["category"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            },
            signatures = o.rows("accept_signatures").map { Signature(it.s("provider"), it.s("target_app_version"), it.s("detail"), it.l("count")) },
            misses = o.rows("misses").map { Miss(it.s("provider"), it.s("target_app_version"), it.s("stage"), it.s("reason_code"), it.l("count")) },
            newSamples = ((o["samples"] as? JsonObject)?.l("new")) ?: 0,
        )
    }

    /** What publishing [next] (accept, time, currency, noise) adds to and removes from each list of [old]. */
    data class LexiconChange(val list: String, val added: List<String>, val removed: List<String>)

    fun lexiconChanges(old: SharedLexicon, next: List<List<String>>): List<LexiconChange> {
        val before = listOf("accept" to old.accept, "time" to old.time, "currency" to old.currency, "noise" to old.noise)
        return before.mapIndexedNotNull { i, (name, was) ->
            val now = next.getOrElse(i) { emptyList() }
            val added = now.filter { it !in was }; val removed = was.filter { it !in now }
            if (added.isEmpty() && removed.isEmpty()) null else LexiconChange(name, added, removed)
        }
    }

    /** The changes in words for the publish confirmation; empty when nothing changes. */
    fun lexiconChangeText(changes: List<LexiconChange>, ar: Boolean): String = changes.joinToString("\n") { c ->
        val list = when (c.list) {
            "accept" -> if (ar) "القبول" else "Accept"; "time" -> if (ar) "الوقت" else "Time"
            "currency" -> if (ar) "العملة" else "Currency"; else -> if (ar) "الضجيج" else "Noise"
        }
        listOfNotNull(
            c.added.takeIf { it.isNotEmpty() }?.let { (if (ar) "يُضاف: " else "added: ") + it.joinToString("، ") { w -> "«$w»" } },
            c.removed.takeIf { it.isNotEmpty() }?.let { (if (ar) "يُحذف: " else "removed: ") + it.joinToString("، ") { w -> "«$w»" } },
        ).joinToString(" · ").let { "$list — $it" }
    }

    /** Publishes the lexicon; every list is validated here and again on the server. */
    suspend fun publishLexicon(accept: List<String>, time: List<String>, currency: List<String>, noise: List<String>): Result<SharedLexicon> {
        val lists = listOf(accept, time, currency, noise)
        if (lists.any { l -> l.size > 30 || l.any { !SharedLexicon.valid(it) } }) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_set_shared_lexicon", buildJsonObject {
            putJsonArray("p_accept") { accept.forEach { add(it) } }
            putJsonArray("p_time") { time.forEach { add(it) } }
            putJsonArray("p_currency") { currency.forEach { add(it) } }
            putJsonArray("p_noise") { noise.forEach { add(it) } }
        }).mapCatching { FleetParser.lexicon(obj(it)) ?: throw FeatureException(FeatureFailure.UNAVAILABLE) }
    }

    suspend fun release(): Result<Release> = AdminNetwork.adminRpc("admin_app_update").mapCatching { body ->
        val o = obj(body)
        Release(FleetParser.release(o) ?: throw FeatureException(FeatureFailure.UNAVAILABLE),
            o.rows("adoption").map { Adoption(it.s("app_version"), it.l("drivers")) })
    }

    suspend fun publishRelease(
        code: Long, name: String, url: String, sha256: String, size: Long, notesAr: String, notesEn: String, minCode: Long?,
    ): Result<app.sabbaq.core.AppRelease> {
        val candidate = app.sabbaq.core.AppRelease(code, name, url, sha256.lowercase(), size, notesAr, notesEn, minCode ?: 0)
        if (code <= 0 || !Regex("^[A-Za-z0-9._-]{1,32}$").matches(name) || !candidate.downloadable ||
            notesAr.length > 1000 || notesEn.length > 1000 || (minCode != null && minCode !in 1..code)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        return AdminNetwork.adminRpc("admin_publish_app_update", buildJsonObject {
            put("p_latest_code", code); put("p_latest_name", name); put("p_apk_url", url); put("p_apk_sha256", sha256.lowercase())
            put("p_apk_size", size); put("p_notes_ar", notesAr); put("p_notes_en", notesEn)
            if (minCode != null) put("p_min_code", minCode)
        }).mapCatching { FleetParser.release(obj(it)) ?: throw FeatureException(FeatureFailure.UNAVAILABLE) }
    }

    private fun obj(body: String): JsonObject = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
    private fun JsonObject.rows(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    private fun JsonObject.s(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.lOrNull(key: String): Long? = (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }
    private fun JsonObject.l(key: String): Long = lOrNull(key) ?: 0
}
