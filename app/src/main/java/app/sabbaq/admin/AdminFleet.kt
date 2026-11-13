package app.sabbaq.admin

import app.sabbaq.core.SharedLexicon
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.network.FleetParser
import app.sabbaq.network.SupabaseClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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
    )
    data class MakerRow(val maker: String, val devices: Long, val atRisk: Long, val systemKills: Long)
    data class ExitRow(val version: String, val reason: String, val count: Long)
    data class VersionReport(val versions: List<VersionRow>, val makers: List<MakerRow>, val exits: List<ExitRow>)

    data class Candidate(val word: String, val onButton: Boolean, val count: Long, val drivers: Long)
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
    )

    suspend fun proposals(): Result<List<Proposal>> = SupabaseClient.adminRpc("admin_lexicon_proposals").mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray ?: throw FeatureException(FeatureFailure.UNAVAILABLE)).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Proposal(o.l("id"), o.s("category"), o.s("word"), o.s("status"), o.l("drivers"), o.l("samples"), o.l("shadow_hits"), o.l("shadow_drivers"),
                (o["confirmed_by_manual"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true")
        }
    }

    /** approve / reject / revert one proposal. */
    /** One redacted screen a phone sent (0016): why, from which app version, and its texts in screen order. */
    data class ScreenSample(
        val id: Long, val receivedAt: String, val provider: String, val targetVersion: String, val appVersion: String,
        val reason: String, val status: String, val texts: List<String>, val sabbaqRead: String?,
    )

    /**
     * The screens the phones sent by themselves: offers that could not be read, taps Android did not
     * confirm, offers taken by hand after a miss, and one rejected offer a day with what Sabbaq read
     * (`check_price`/`check_time`, node SabbaqRead). Nothing here waits on a driver reporting it.
     */
    suspend fun samples(status: String?): Result<List<ScreenSample>> = SupabaseClient.adminRpc("admin_screen_samples", buildJsonObject {
        put("p_status", status)
        put("p_limit", 40)
    }).mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray ?: throw FeatureException(FeatureFailure.UNAVAILABLE)).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val nodes = o.rows("nodes")
            ScreenSample(o.l("id"), o.s("received_at"), o.s("provider"), o.s("target_app_version"), o.s("app_version"), o.s("reason"), o.s("status"),
                nodes.filter { it.s("c") != "SabbaqRead" }.map { it.s("t") }.filter { it.isNotBlank() },
                nodes.firstOrNull { it.s("c") == "SabbaqRead" }?.s("t"))
        }
    }

    suspend fun markSample(id: Long, status: String): Result<Unit> {
        if (status !in setOf("new", "reviewed", "ignored")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_mark_screen_sample", buildJsonObject { put("p_id", id); put("p_status", status) }).map { }
    }

    suspend fun decide(id: Long, decision: String): Result<Unit> {
        if (decision !in setOf("approve", "reject", "revert")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_decide_proposal", buildJsonObject { put("p_id", id); put("p_decision", decision) }).map { }
    }

    suspend fun runLearning(): Result<Unit> = SupabaseClient.adminRpc("admin_run_learning").map { }

    data class Adoption(val version: String, val drivers: Long)
    data class Release(val release: app.sabbaq.core.AppRelease, val adoption: List<Adoption>)

    /**
     * A build's version code from the stamp in its name («2.0.3-20261104.1518»): whole minutes since 2020-01-01 UTC, as
     * app/build.gradle.kts stamps it and the server's private.app_code_of reads it; null for a name without a stamp.
     */
    fun codeOfName(name: String): Long? {
        val m = Regex("-(\\d{4})(\\d{2})(\\d{2})\\.(\\d{2})(\\d{2})$").find(name.trim()) ?: return null
        val (y, mo, d, h, mi) = m.destructured
        return runCatching {
            val at = java.time.LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt()).toEpochSecond(java.time.ZoneOffset.UTC)
            (at - 1_577_836_800L) / 60L
        }.getOrNull()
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

    suspend fun versionReport(): Result<VersionReport> = SupabaseClient.adminRpc("admin_version_report").mapCatching { body ->
        val o = obj(body)
        VersionReport(
            versions = o.rows("versions").map {
                VersionRow(it.s("app_version"), it.l("devices"), it.l("drivers"), it.l("accepted"), it.l("confirmed"),
                    it.l("unconfirmed"), it.l("read_misses"), it.l("rejected_by_conditions"), it.l("crashes"), it.l("system_kills"),
                    it.lOrNull("tap_p50_ms"), it.lOrNull("other_screens") ?: 0L)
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

    suspend fun learningReport(): Result<LearningReport> = SupabaseClient.adminRpc("admin_learning_report").mapCatching { body ->
        val o = obj(body)
        LearningReport(
            lexicon = (o["lexicon"] as? JsonObject)?.let(FleetParser::lexicon) ?: SharedLexicon(),
            candidates = o.rows("candidate_words").map {
                Candidate(it.s("word"), (it["on_button"] as? JsonPrimitive)?.contentOrNull == "true", it.l("count"), it.l("drivers"))
            },
            signatures = o.rows("accept_signatures").map { Signature(it.s("provider"), it.s("target_app_version"), it.s("detail"), it.l("count")) },
            misses = o.rows("misses").map { Miss(it.s("provider"), it.s("target_app_version"), it.s("stage"), it.s("reason_code"), it.l("count")) },
            newSamples = ((o["samples"] as? JsonObject)?.l("new")) ?: 0,
        )
    }

    /** Publishes the lexicon; every list is validated here and again on the server. */
    suspend fun publishLexicon(accept: List<String>, time: List<String>, currency: List<String>, noise: List<String>): Result<SharedLexicon> {
        val lists = listOf(accept, time, currency, noise)
        if (lists.any { l -> l.size > 30 || l.any { !SharedLexicon.valid(it) } }) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_set_shared_lexicon", buildJsonObject {
            putJsonArray("p_accept") { accept.forEach { add(it) } }
            putJsonArray("p_time") { time.forEach { add(it) } }
            putJsonArray("p_currency") { currency.forEach { add(it) } }
            putJsonArray("p_noise") { noise.forEach { add(it) } }
        }).mapCatching { FleetParser.lexicon(obj(it)) ?: throw FeatureException(FeatureFailure.UNAVAILABLE) }
    }

    suspend fun release(): Result<Release> = SupabaseClient.adminRpc("admin_app_update").mapCatching { body ->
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
        return SupabaseClient.adminRpc("admin_publish_app_update", buildJsonObject {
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
