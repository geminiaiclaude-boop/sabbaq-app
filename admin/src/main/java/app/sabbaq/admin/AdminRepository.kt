package app.sabbaq.admin

import app.sabbaq.LocaleManager

import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.support.SupportConversation
import app.sabbaq.support.SupportMessage
import app.sabbaq.support.SupportThread
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class AdminPageOf<T>(val items: List<T>, val offset: Int, val hasMore: Boolean)

data class AdminCode(val code: String, val days: Int?, val batch: String?, val redeemedBy: String?, val revoked: Boolean, val createdAt: Instant?,
                     val redeemedAt: Instant? = null, val redeemedName: String? = null) {
    /** A redemption date stays after the driver's account is deleted: such a code is used, never for sale again. */
    val redeemed: Boolean get() = redeemedBy != null || redeemedAt != null
    val available: Boolean get() = !redeemed && !revoked
}

data class AdminExportCode(val code: String, val days: Int?, val batch: String?)

data class AdminPolicy(
    val trialEnabled: Boolean,
    val trialDays: Int,
    val priceMinor: Long,
    val subscriptionDays: Int,
    val contactUrl: String?,
    val whatsapp: String?,
    val updatedAt: Instant,
)

data class AdminNotification(
    val id: String,
    val toAll: Boolean,
    val driverName: String?,
    val title: String,
    val kind: String,
    val readCount: Int,
    val createdAt: Instant?,
)

data class AdminThread(
    val driverId: String,
    val name: String,
    val phone: String,
    val closed: Boolean,
    val unread: Int,
    val lastAt: Instant?,
    val preview: String?,
    val previewFromAdmin: Boolean,
)

data class AdminProfile(val id: String, val version: Int, val enabled: Boolean, val updatedAt: Instant?, val body: String)

data class AdminDevice(val correlationId: String?, val lastSeen: Instant?, val appVersion: String?, val lastHeartbeat: String?,
    /** private.live_state of the device's newest device heartbeat by arrival (0115); null from an older server. */
    val liveState: String? = null)

data class AdminOverview(val p50Ms: Long?, val p90Ms: Long?, val samples: Int, val funnel: List<AdminFunnelRow>, val devices: List<AdminDevice>,
                         val byVersion: List<AdminBuildResponse> = emptyList(),
                         /** Every device's state, the offers' way and why offers stop (0093); null and empty from a server before it. */
                         val states: OverviewStates? = null, val pipeline: OverviewPipeline? = null,
                         val reasons: List<AdminFunnelRow> = emptyList(),
                         /** The way of the offers per ride app (0146, audit 21 HIGH-05.5). */
                         val byApp: List<AdminRepository.AppWay> = emptyList())

/** One Sabbaq build's tap time in the fleet overview (0081); [running] = at or above the forced minimum. */
data class AdminBuildResponse(val appVersion: String, val running: Boolean, val devices: Int, val p50Ms: Long?, val p90Ms: Long?, val samples: Int)

data class AdminConversation(
    val name: String,
    val phone: String,
    val closed: Boolean,
    val appVersion: String?,
    val correlationId: String?,
    /** The messages with their files, reactions and read times, parsed as the driver's app does. */
    val thread: SupportThread,
    /** How many rows the server sent before parsing (audit 19 H-05: a dropped row hid «older messages» at 199). */
    val rowsSent: Int = thread.messages.size,
    /** When the driver last opened the conversation (audit 23 C-04: the administration's read mark, not the shared code's). */
    val driverReadAtEpochMs: Long? = null,
) {
    val messages: List<SupportMessage> get() = thread.messages
}

/** One verdict a support person can act on: what stops this driver and what to tell them. */
data class AdminDiagnosis(
    val hasTelemetry: Boolean,
    val cause: String,
    val action: AdminAction,
    val advice: String,
    val correlationId: String?,
    val funnel: List<AdminFunnelRow>,
    val events: List<AdminEvent>,
    val eventCount: Int,
    /** Who the driver is and where they stopped (0093); null from a server before it or for a device never seen. */
    val driver: DiagnosedDriver? = null,
    /** The device's last report and its Sabbaq build, whatever the period (0093). */
    val deviceSeen: java.time.Instant? = null,
    val deviceBuild: String? = null,
)

/** The driver a diagnosis is about (0093): the account, its plan and where they stopped (0092's journey). */
data class DiagnosedDriver(
    val id: String, val name: String, val phone: String?, val status: String, val plan: String,
    val trialUntil: java.time.Instant?, val proUntil: java.time.Instant?, val journey: DriverJourney?,
)

/**
 * Native administration: every call goes through SupabaseClient with the signed-in admin's
 * session, and the server's require_admin() decides access. Parsing is tolerant: one malformed
 * row is skipped, never the whole list. Inputs are checked with the same rules as the server and
 * the server, so a refused value never leaves the phone.
 */
object AdminRepository {
    const val PAGE_SIZE = 100
    /** Every available code in one file, as the drivers' export (20 000 rows), read in pages from admin_export_codes (0115). */
    const val MAX_EXPORT_ROWS = 20_000

    /** Allowed durations, as the server enforces them. */
    val CODE_DAYS = listOf(7, 30, 90, 365)

    private val json = Json { ignoreUnknownKeys = true }
    private val prettyJson = Json { prettyPrint = true }
    private val UUID_PATTERN = AdminInputs.UUID
    private val VERSION_NAME = Regex("^[A-Za-z0-9._-]{1,32}$")
    private val PROFILE_ID = Regex("^[a-z0-9_]{2,32}$")

    private fun rejected(): Result<Nothing> = Result.failure(FeatureException(FeatureFailure.REJECTED))
    private fun rejected(code: String): Result<Nothing> = Result.failure(FeatureException(FeatureFailure.REJECTED, code))

    /** A reason the server keeps for an action that takes access away: 3 to 200 characters (0141, audit 19 H-04). */
    fun reasonOk(reason: String?): Boolean = reason?.trim()?.length in 3..200

    // ---- Drivers

    /** The drivers table: plan and live state per account, searched and filtered on the server (0020). */
    suspend fun driverList(search: String, filter: DriverFilter, offset: Int, limit: Int = PAGE_SIZE): Result<AdminDriverList> =
        AdminNetwork.adminRpc("admin_driver_list", buildJsonObject {
            // Hindi digits as digits (audit 19 H-03: the server keeps 0-9 only, so a typed «٠٥٥…» found nobody).
            put("p_search", AdminInputs.normalizeDigits(search).trim().take(40)); put("p_filter", filter.wire); put("p_offset", offset.coerceAtLeast(0)); put("p_limit", limit.coerceIn(1, 100))
        }).mapCatching { body -> AdminConsole.list(json.parseToJsonElement(body) as JsonObject) }

    /** Everything about one driver for the driver page (0020). */
    suspend fun driverDetail(driverId: String): Result<AdminDriverDetail> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_detail", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { body -> AdminConsole.detail(json.parseToJsonElement(body) as JsonObject) ?: error("bad driver page") }
    }

    /** What the fleet learned from confirmed accepts (0020). */
    suspend fun acceptLearning(): Result<AdminAcceptLearning> = AdminNetwork.adminRpc("admin_accept_learning")
        .mapCatching { body -> AdminConsole.acceptLearning(json.parseToJsonElement(body) as JsonObject) }

    /** Publishes (after review) or withdraws one accept-button id for every phone (0020). */
    suspend fun setAcceptId(viewId: String, publish: Boolean): Result<Unit> {
        if (!Regex("^[a-z0-9_]{2,32}$").matches(viewId)) return rejected()
        return AdminNetwork.adminRpc("admin_set_accept_id", buildJsonObject { put("p_view_id", viewId); put("p_publish", publish) }).map { }
    }

    /** Activation codes at a glance (0020). */
    suspend fun codeStats(): Result<AdminCodeStats> = AdminNetwork.adminRpc("admin_code_stats")
        .mapCatching { body -> AdminConsole.codeStats(json.parseToJsonElement(body) as JsonObject) }

    suspend fun resetDevice(driverId: String): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_reset_device", buildJsonObject { put("p_driver", driverId) }).map { }
    }

    /** Confirms (or withdraws) a number registered without an SMS code, after speaking to its owner (0060). */
    suspend fun verifyPhone(driverId: String, verified: Boolean): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_verify_phone", buildJsonObject { put("p_driver", driverId); put("p_verified", verified) }).map { }
    }

    /**
     * A forgotten password: a six-digit code (30 minutes, five tries) the administration gives to the account's own number
     * only, by WhatsApp or a call, so whoever writes from another number never gets it (0060).
     */
    suspend fun passwordResetCode(driverId: String): Result<String> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_password_reset_code", buildJsonObject { put("p_driver", driverId) }).mapCatching { body ->
            (json.parseToJsonElement(body) as JsonObject).str("code")?.takeIf { Regex("^[0-9]{6}$").matches(it) } ?: error("no_code")
        }
    }

    // ---- A driver's access: extend, end now, suspend or reactivate (all audited on the server)

    /** Adds [days] (1-3650) to the subscription, from the later of now and its current end. */
    suspend fun grantDays(driverId: String, days: Int, reason: String? = null, clientId: String = newClientId()): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId) || days !in 1..3650) return rejected()
        // The reason goes to the audit and to the driver's notification (0137, audit 14 §8.7); the id gives the days
        // once though the tap is sent again (0138, audit 15 §8.2).
        return AdminNetwork.adminRpc("admin_grant_days", buildJsonObject {
            put("p_driver", driverId); put("p_days", days); put("p_reason", reason?.trim()?.takeIf { it.isNotEmpty() }?.take(200))
            put("p_client_id", clientId)
        }).map { }
    }

    /** Ends the trial and the subscription now (0029); [note] reaches the driver. */
    suspend fun endAccess(driverId: String, note: String?, clientId: String = newClientId()): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        if (!reasonOk(note)) return rejected("reason_required")
        // The reason is required and the id gives the action once (0141, audit 19 H-04).
        return AdminNetwork.adminRpc("admin_end_access", buildJsonObject {
            put("p_driver", driverId); put("p_note", note!!.trim().take(200)); put("p_client_id", clientId)
        }).mapCatching(::okOrRefused)
    }

    /**
     * Blocks the person, not only the account (0041): the account is banned and every digest that
     * identifies them (device, trial devices, hardware fingerprint, verified email and phone) is put
     * on the blocklist, so any account they open on the same phone or identity is refused.
     */
    suspend fun blockAccount(driverId: String, reason: String?, clientId: String = newClientId()): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        if (!reasonOk(reason)) return rejected("reason_required")
        return AdminNetwork.adminRpc("admin_block_account", buildJsonObject {
            put("p_driver", driverId); put("p_reason", reason!!.trim().take(200)); put("p_client_id", clientId)
        }).mapCatching(::okOrRefused)
    }

    /** Lifts the block: removes this person's digests and restores the account. */
    suspend fun unblockAccount(driverId: String): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        // 0048 answers {"ok":false,"error":"not_found"} with HTTP 200 for an account deleted meanwhile (review admin #1).
        return AdminNetwork.adminRpc("admin_unblock_account", buildJsonObject { put("p_driver", driverId) }).mapCatching(::okOrRefused)
    }

    /** `{"ok":true}` is done; anything else is a refusal carrying the server's «error» as its code (AdminErrors). */
    internal fun okOrRefused(body: String) {
        val o = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        if (o?.get("ok")?.jsonPrimitive?.booleanOrNull == true) return
        throw FeatureException(FeatureFailure.REJECTED, o?.get("error")?.jsonPrimitive?.contentOrNull ?: "not_found")
    }

    /**
     * A `returns boolean` admin function answers `false` when the row it acts on is gone (another administrator was
     * first): that is a refusal, not a success (review admin #2).
     */
    internal fun trueOrGone(body: String) {
        if (body.trim() != "true") throw FeatureException(FeatureFailure.REJECTED, "not_found")
    }

    /** «active» lets the driver work again; «banned» suspends the account (the app shows «حسابك موقوف»). */
    suspend fun setStatus(driverId: String, status: String, note: String?, clientId: String = newClientId()): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId) || status !in setOf("active", "banned")) return rejected()
        if (status == "banned" && !reasonOk(note)) return rejected("reason_required")
        return AdminNetwork.adminRpc("admin_set_status", buildJsonObject {
            put("p_driver", driverId); put("p_status", status); put("p_note", note?.trim()?.take(200)?.ifBlank { null })
            put("p_client_id", clientId)
        }).mapCatching(::okOrRefused)
    }

    /** What deleting this account would take with it, or why it cannot be deleted (0039). */
    suspend fun accountDeletionCheck(driverId: String): Result<AdminDeletionCheck> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_account_deletion_check", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { body -> AdminControl.deletionCheck(json.parseToJsonElement(body) as JsonObject) }
    }

    /**
     * Deletes the account permanently; the answer is null when it is gone, else the server's refusal.
     * The server is asked again before any file goes, since stored files cannot come back. Repeating
     * after a failure is safe: deleting files that are already gone succeeds.
     */
    suspend fun deleteAccount(driverId: String): Result<String?> {
        val check = accountDeletionCheck(driverId).getOrElse { return Result.failure(it) }
        check.refusal?.let { return Result.success(it) }
        // The account first, its files after: a refused or failed deletion no longer leaves an account whose receipts
        // and support files are gone for good (audit A6-04). Files a failed delete leaves behind no row carries, so the
        // daily orphan cleanup takes them (admin_receipt_orphans, admin_support_orphans).
        val refusal = AdminNetwork.adminRpc("admin_delete_account", buildJsonObject { put("p_driver", driverId); put("p_confirmation", "DELETE") })
            .mapCatching { body -> AdminControl.deletionCheck(json.parseToJsonElement(body) as JsonObject).refusal }
            .getOrElse { return Result.failure(it) }
        if (refusal == null) runCatching { AdminFiles.deleteDriverFiles(driverId.lowercase()) }
        return Result.success(refusal)
    }

    /** Sets the driver's own invite code (4-20 letters, digits or '-'), e.g. a marketer's code. */
    suspend fun setReferralCode(driverId: String, code: String): Result<String> {
        val clean = code.trim().uppercase()
        if (!UUID_PATTERN.matches(driverId) || !REFERRAL_CODE.matches(clean)) return rejected()
        return AdminNetwork.adminRpc("admin_set_referral_code", buildJsonObject { put("p_driver", driverId); put("p_code", clean) })
            .mapCatching { body -> (json.parseToJsonElement(body) as? JsonPrimitive)?.contentOrNull ?: clean }
    }

    val REFERRAL_CODE = Regex("^[A-Z0-9-]{4,20}$")

    // ---- Full control (0030): home, revenue, audit log, administrators, groups, the drivers file

    suspend fun home(): Result<AdminHome> = AdminNetwork.adminRpc("admin_home")
        .mapCatching { body -> AdminControl.home(json.parseToJsonElement(body) as JsonObject) }

    suspend fun revenue(months: Int): Result<List<AdminRevenueMonth>> {
        if (months !in 1..24) return rejected()
        return AdminNetwork.adminRpc("admin_revenue_report", buildJsonObject { put("p_months", months) })
            .mapCatching { body -> AdminControl.revenue(json.parseToJsonElement(body) as? JsonArray) }
    }

    /**
     * Newest first; [before] is the last id of the previous page, [action] one action or null for all, [actor] one
     * administrator's id, «server», or null for everyone (0113; not sent when null, so a server before it still answers).
     */
    suspend fun auditLog(before: Long?, action: String?, limit: Int = 50, actor: String? = null, query: String = "",
                         fromDays: Int? = null): Result<AdminAuditPage> {
        if (action != null && !Regex("^[a-z_]{1,48}$").matches(action)) return rejected()
        if (actor != null && actor != AdminControl.SERVER_ACTOR && !UUID_PATTERN.matches(actor)) return rejected()
        val q = AdminInputs.normalizeDigits(query).trim().take(60)
        return AdminNetwork.adminRpc("admin_audit_log", buildJsonObject {
            put("p_before", before); put("p_limit", limit.coerceIn(1, 100)); put("p_action", action)
            actor?.let { put("p_actor", it) }
            // A search or a period asks the form that takes them (0145); without, the one every server has.
            if (q.isNotEmpty() || fromDays != null) {
                put("p_actor", actor); put("p_query", q.ifEmpty { null })
                put("p_from", fromDays?.let { java.time.Instant.now().minus(java.time.Duration.ofDays(it.toLong())).toString() })
                put("p_to", null as String?)
            }
        }).mapCatching { body -> AdminControl.audit(json.parseToJsonElement(body) as JsonObject) }
    }

    /** The signed-in administrator's role (0124); a server before it answers without one, which is «full». */
    suspend fun myRole(): Result<String?> = AdminNetwork.adminRpc("admin_session_status").mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonObject)?.str("role")
    }

    suspend fun setAdminRole(userId: String, role: String): Result<Unit> {
        if (!UUID_PATTERN.matches(userId) || role !in listOf("full", "support", "payments")) return rejected()
        return AdminNetwork.adminRpc("admin_set_admin_role", buildJsonObject { put("p_user", userId); put("p_role", role) }).map { }
    }

    suspend fun admins(): Result<List<AdminAccount>> = AdminNetwork.adminRpc("admin_list_admins")
        .mapCatching { body -> AdminControl.admins(json.parseToJsonElement(body) as? JsonArray) }

    /** The account the server added (named back for the record), or its reason: no_account, ambiguous, already_admin, bad_identity. */
    data class AddAdminResult(val error: String?, val added: String?)

    /** Adds an administrator with their role in the same server step (audit 20 H-05: «full» first, the role after). */
    suspend fun addAdmin(identity: String, role: String): Result<AddAdminResult> {
        if (!AdminControl.identityOk(identity) || role !in listOf("full", "support", "payments")) return rejected()
        return AdminNetwork.adminRpc("admin_add_admin", buildJsonObject { put("p_identity", identity.trim()); put("p_role", role) }).mapCatching { body ->
            val o = json.parseToJsonElement(body) as JsonObject
            if (o.bool("ok") == true) AddAdminResult(null, o.str("email") ?: o.str("phone")?.let { "+$it" })
            else AddAdminResult(o.str("error") ?: "failed", null)
        }
    }

    /** null on success, otherwise self, last_admin or not_admin. */
    suspend fun removeAdmin(userId: String): Result<String?> {
        if (!UUID_PATTERN.matches(userId)) return rejected()
        return AdminNetwork.adminRpc("admin_remove_admin", buildJsonObject { put("p_user", userId) })
            .mapCatching { body -> okOrError(body) }
    }

    // The social accounts' calls (audit 19 M-09: the card called the server itself).
    suspend fun socialLinksBody(): Result<String> = AdminNetwork.adminRpc("admin_social_links")

    suspend fun roadAlertsBody(): Result<String> = AdminNetwork.adminRpc("admin_road_alerts")

    suspend fun oemGuidesBody(): Result<String> = AdminNetwork.adminRpc("admin_oem_setup_guides")

    suspend fun maintenanceBody(): Result<String> = AdminNetwork.adminRpc("maintenance_notice")

    suspend fun roadHotspots(city: String, days: Int): Result<String> =
        AdminNetwork.adminRpc("admin_road_alert_hotspots", buildJsonObject { put("p_city", city); put("p_days", days) })

    suspend fun avoidConsensus(city: String, days: Int): Result<String> =
        AdminNetwork.adminRpc("admin_avoid_zone_consensus", buildJsonObject { put("p_city", city); put("p_days", days) })

    suspend fun promoteToReadyZone(country: String, city: String, lat: Double, lng: Double, radiusKm: Double, name: String,
                                   category: String, untilIso: String?): Result<String> =
        AdminNetwork.adminRpc("admin_promote_to_ready_zone", buildJsonObject {
            put("p_country", country); put("p_city", city); put("p_lat", lat); put("p_lng", lng); put("p_radius_km", radiusKm)
            put("p_name", name); put("p_category", category); put("p_until", untilIso)
        })

    suspend fun setMaintenance(on: Boolean, messageAr: String, messageEn: String): Result<String> =
        AdminNetwork.adminRpc("admin_set_maintenance", buildJsonObject { put("p_on", on); put("p_message_ar", messageAr); put("p_message_en", messageEn) })

    suspend fun setOemGuide(family: String, step: String, titleAr: String, titleEn: String, howAr: String, howEn: String, enabled: Boolean): Result<String> =
        AdminNetwork.adminRpc("admin_set_oem_setup_guide", buildJsonObject {
            put("p_family", family); put("p_step", step); put("p_title_ar", titleAr); put("p_title_en", titleEn)
            put("p_how_ar", howAr); put("p_how_en", howEn); put("p_enabled", enabled)
        })

    suspend fun setRoadAlerts(enabled: Boolean, ttlMinutes: Int): Result<String> =
        AdminNetwork.adminRpc("admin_set_road_alerts", buildJsonObject { put("p_enabled", enabled); put("p_ttl_minutes", ttlMinutes) })

    suspend fun removeRoadAlert(id: String): Result<String> = AdminNetwork.adminRpc("admin_remove_road_alert", buildJsonObject { put("p_id", id) })

    /** The cities the drivers' phones reported in 14 days, with how many drivers each (0219). */
    suspend fun driverCities(): Result<List<Pair<String, Int>>> = AdminNetwork.adminRpc("admin_driver_cities").mapCatching { body ->
        (json.parseToJsonElement(body) as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val city = o.str("city")?.takeIf { CITY.matches(it) } ?: return@mapNotNull null
            city to (o.int("drivers") ?: 0)
        }
    }

    /** The administration's road alert for [city] (0219): how many listening drivers it woke. */
    suspend fun createRoadAlert(city: String, category: String, lat: Double, lng: Double, place: String, note: String, hours: Int): Result<Int> {
        if (!CITY.matches(city) || category !in setOf("police", "checkpoint") || hours !in 1..24 || lat !in -90.0..90.0 || lng !in -180.0..180.0) return rejected()
        return AdminNetwork.adminRpc("admin_create_road_alert", buildJsonObject {
            put("p_city", city); put("p_category", category); put("p_lat", lat); put("p_lng", lng)
            put("p_place_name", place.trim().take(80).ifEmpty { null }); put("p_note", note.trim().take(140).ifEmpty { null }); put("p_hours", hours)
        }).mapCatching { text ->
            val o = json.parseToJsonElement(text) as JsonObject
            if (o.bool("ok") != true) throw FeatureException(FeatureFailure.REJECTED, o.str("error"))
            o.int("listeners") ?: 0
        }
    }

    /** A city's group name for the notifications (0219): «city:<id>», beside the fixed groups. */
    fun citySegment(city: String): String? = city.takeIf { CITY.matches(it) }?.let { "city:$it" }
    private val CITY = Regex("^[a-z0-9_-]{1,40}$")

    suspend fun setSocialLink(kind: String, url: String?, enabled: Boolean): Result<String> =
        AdminNetwork.adminRpc("admin_set_social_link", buildJsonObject { put("p_kind", kind); put("p_url", url); put("p_enabled", enabled) })

    // The announcement board's calls (audit 19 M-08: the card called the server itself, apart from every check here).
    suspend fun announcementsBody(): Result<String> = AdminNetwork.adminRpc("admin_announcements")

    suspend fun publishAnnouncement(title: String, body: String, icon: String, audience: String, days: Int?, startsAt: Instant?,
                                    buttons: List<Pair<String, String>>, clientId: String): Result<String> {
        if (!UUID_PATTERN.matches(clientId) || audience !in setOf("all", "subscribed", "trial", "expired", "none")) return rejected()
        return AdminNetwork.adminRpc("admin_publish_announcement", buildJsonObject {
            put("p_title", title.trim()); put("p_body", body); put("p_icon", icon); put("p_audience", audience)
            put("p_days", days); put("p_starts_at", startsAt?.toString()); put("p_client_id", clientId)
            put("p_buttons", kotlinx.serialization.json.buildJsonArray { buttons.forEach { (label, url) -> add(buildJsonObject { put("label", label); put("url", url) }) } })
        })
    }

    suspend fun stopAnnouncement(id: Long): Result<String> =
        AdminNetwork.adminRpc("admin_stop_announcement", buildJsonObject { put("p_id", id) })

    /** How many accounts [audience] reaches now (0141), shown before the broadcast. */
    suspend fun announcementAudienceCount(audience: String): Result<Int> {
        if (audience !in setOf("all", "subscribed", "trial", "expired", "none")) return rejected()
        return AdminNetwork.adminRpc("admin_announcement_audience_count", buildJsonObject { put("p_audience", audience) })
            .mapCatching { body -> (json.parseToJsonElement(body) as JsonPrimitive).content.toInt() }
    }

    suspend fun segmentCount(segment: DriverSegment): Result<Int> = segmentCount(segment.wire)

    /** A group by its name on the wire: a fixed group's or a city's («city:<id>», 0219). */
    suspend fun segmentCount(wire: String): Result<Int> =
        AdminNetwork.adminRpc("admin_segment_count", buildJsonObject { put("p_segment", wire) })
            .mapCatching { body -> (json.parseToJsonElement(body) as JsonPrimitive).content.toInt() }

    /** How many drivers it reached, or a failure; one push wakes the whole group. */
    suspend fun notifySegment(segment: DriverSegment, title: String, body: String, kind: String, action: String, expiryDays: Int, clientId: String): Result<Int> =
        notifySegment(segment.wire, title, body, kind, action, expiryDays, clientId)

    suspend fun notifySegment(wire: String, title: String, body: String, kind: String, action: String, expiryDays: Int, clientId: String): Result<Int> {
        val cleanTitle = title.trim(); val cleanBody = body.trim()
        if (cleanTitle.length !in 2..80 || cleanBody.length !in 2..500 || kind !in notificationKinds() || action !in notificationActions() ||
            expiryDays !in notificationExpiry() || !UUID_PATTERN.matches(clientId)) return rejected()
        return AdminNetwork.adminRpc("admin_notify_segment", buildJsonObject {
            put("p_segment", wire); put("p_title", cleanTitle); put("p_body", cleanBody)
            put("p_kind", kind); put("p_action", action.ifEmpty { null }); put("p_days", expiryDays.takeIf { it > 0 }); put("p_client_id", clientId)
        }).mapCatching { text ->
            val o = json.parseToJsonElement(text) as JsonObject
            // The server's reason in words (audit 19 M-10: it was dropped).
            if (o.bool("ok") != true) throw FeatureException(FeatureFailure.REJECTED, o.str("error"))
            o.int("count") ?: 0
        }
    }

    /** The drivers file as CSV into [out], and how many rows it holds: read a thousand at a time (0139, audit 16 8.2: one
     * answer of 20 000 rows passed the panel's 2 MB limit), 20 000 at most as before. Each page goes to [out] as it comes
     * and is dropped (Gemini 279 #194: every row was held, then the whole text beside it). */
    suspend fun exportDrivers(out: Appendable, search: String = "", filter: DriverFilter = DriverFilter.ALL, onProgress: (Int) -> Unit = {}): Result<Int> = runCatching {
        // What the table shows (audit 19 §8.9): its search and filter go with every page; the whole fleet without them
        // asks the server as before, so a server before 0142 still exports.
        val narrowed = search.isNotBlank() || filter != DriverFilter.ALL
        out.append(AdminControl.driversCsvHead())
        var count = 0
        var afterCreated: String? = null; var afterId: String? = null
        while (count < EXPORT_DRIVERS_CAP) {
            val body = AdminNetwork.adminRpc("admin_export_drivers_page", buildJsonObject {
                put("p_after_created", afterCreated); put("p_after_id", afterId); put("p_limit", 1000)
                if (narrowed) { put("p_search", AdminInputs.normalizeDigits(search).trim().take(40)); put("p_filter", filter.wire) }
            }).getOrThrow()
            val o = json.parseToJsonElement(body) as JsonObject
            val rows = JsonArray((o["rows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().take(EXPORT_DRIVERS_CAP - count))
            out.append(AdminControl.driversCsvLines(rows))
            count += rows.size
            onProgress(count)
            afterCreated = o.str("next_created") ?: break; afterId = o.str("next_id") ?: break
        }
        count
    }

    private fun okOrError(body: String): String? {
        val o = json.parseToJsonElement(body) as JsonObject
        return if (o.bool("ok") == true) null else o.str("error") ?: "failed"
    }

    // ---- Complaint diagnosis

    suspend fun diagnose(driverId: String): Result<AdminDiagnosis> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_offer_telemetry_for_driver", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { body -> AdminDiagnostics.from(json.parseToJsonElement(body) as JsonObject) }
    }

    /** Diagnosis by the support id a driver sends (installation correlation id). */
    suspend fun diagnoseSupportId(supportId: String): Result<AdminDiagnosis> {
        val id = supportId.trim().lowercase()
        if (!AdminDiagnostics.SUPPORT_ID.matches(id)) return rejected()
        return AdminNetwork.adminRpc("admin_offer_telemetry", buildJsonObject { put("p_correlation_id", id) })
            .mapCatching { body -> AdminDiagnostics.from(json.parseToJsonElement(body) as JsonObject).let { it.copy(correlationId = it.correlationId ?: id) } }
    }

    /** The fleet over the last 24 hours: tap latency, the pipeline stages and every reporting device. */
    suspend fun overview(): Result<AdminOverview> = AdminNetwork.adminRpc("admin_offer_telemetry_overview").mapCatching { body ->
        overviewFrom(json.parseToJsonElement(body) as JsonObject)
    }.map { it.copy(byApp = overviewByApp().getOrDefault(emptyList())) }

    internal fun overviewFrom(root: JsonObject): AdminOverview {
        val response = root["response_ms"] as? JsonObject
        return AdminOverview(
            p50Ms = (response?.get("p50") as? JsonPrimitive)?.doubleOrNull?.let { Math.round(it) },
            p90Ms = (response?.get("p90") as? JsonPrimitive)?.doubleOrNull?.let { Math.round(it) },
            samples = response?.int("samples") ?: 0,
            funnel = AdminDiagnostics.funnelRows(root["funnel"] as? JsonArray).take(30),
            devices = (root["devices"] as? JsonArray).orEmpty().mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                AdminDevice(row.str("correlation_id"), row.instant("last_seen"), row.str("app_version"), row.str("last_heartbeat"),
                    row.str("live_state")?.takeIf { it in setOf("monitoring", "online", "offline", "never") })
            },
            byVersion = (root["by_version"] as? JsonArray).orEmpty().mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                AdminBuildResponse(row.str("app_version") ?: return@mapNotNull null, row.bool("running") != false, row.int("devices") ?: 0,
                    (row["p50"] as? JsonPrimitive)?.doubleOrNull?.let { Math.round(it) },
                    (row["p90"] as? JsonPrimitive)?.doubleOrNull?.let { Math.round(it) }, row.int("samples") ?: 0)
            },
            states = FleetOverview.states(root["states"] as? JsonObject),
            pipeline = FleetOverview.pipeline(root["pipeline"] as? JsonObject),
            reasons = AdminDiagnostics.funnelRows(root["reasons"] as? JsonArray),
        )
    }

    /** «الإحصائيات»: the fleet's performance, efficiency and quality over [days], against the period before (0056). */
    /** The server that runs the app: database, files, connections, jobs, pushes (0067). */
    /** Signs the driver out on every phone, without blocking (0137, audit 14 §8.1). */
    suspend fun signOutDriver(driverId: String, reason: String?): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_sign_out_driver", buildJsonObject {
            put("p_driver", driverId); reason?.trim()?.takeIf { it.isNotEmpty() }?.let { put("p_reason", it.take(200)) }
        }).mapCatching(::okOrRefused)
    }

    /** Moves the driver to a new number (0137, §8.3, a full administrator); answers the number as stored. */
    suspend fun changeDriverPhone(driverId: String, phone: String, verified: Boolean): Result<String> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_change_driver_phone", buildJsonObject {
            put("p_driver", driverId); put("p_phone", AdminInputs.normalizeDigits(phone).trim()); put("p_verified", verified)
        }).mapCatching { body -> okOrRefused(body); (json.parseToJsonElement(body) as JsonObject)["phone"]?.jsonPrimitive?.contentOrNull.orEmpty() }
    }

    suspend fun blockInfo(driverId: String): Result<BlockInfo> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_block_info", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { AdminSecurity.blockInfo(json.parseToJsonElement(it) as JsonObject) }
    }

    /** Lifts one digest from the block list, with a reason (0137, §8.4, a full administrator). */
    suspend fun unblockDigest(digest: String, reason: String): Result<Unit> {
        if (!Regex("^[0-9a-f]{64}$").matches(digest) || reason.isBlank()) return rejected()
        return AdminNetwork.adminRpc("admin_unblock_digest", buildJsonObject { put("p_digest", digest); put("p_reason", reason.trim().take(200)) })
            .mapCatching(::okOrRefused)
    }

    suspend fun linkedAccounts(driverId: String): Result<LinkedAccounts> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_linked_accounts", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { AdminSecurity.linked(json.parseToJsonElement(it) as JsonObject) }
    }

    /** Renews the database's internal secrets (0136, a full administrator). */
    suspend fun rotateInternalSecrets(): Result<Unit> =
        AdminNetwork.adminRpc("admin_rotate_internal_secrets", buildJsonObject { }).map { }

    suspend fun serverHealth(): Result<AdminServerHealth> =
        AdminNetwork.adminRpc("admin_server_health", buildJsonObject { })
            .mapCatching { body -> ServerHealth.parse(json.parseToJsonElement(body) as JsonObject) }
            .map { h -> h.copy(autoheal = AdminNetwork.adminRpc("admin_autoheal_health", buildJsonObject { }).mapCatching { b ->
                ServerHealth.autoheal(json.parseToJsonElement(b) as JsonObject) }.getOrNull()) }

    /** «رحلة السائق» (0118): every driver of [scope] with the ten stages, the step in their way and the last contact. */
    suspend fun journey(scope: String, days: Int): Result<JourneyReport> {
        if (days !in 1..60 || scope !in setOf(DriverJourneys.NEW, DriverJourneys.ACTIVE)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_journeys", buildJsonObject { put("p_scope", scope); put("p_days", days) })
            .mapCatching { body -> DriverJourneys.parse(json.parseToJsonElement(body) as JsonObject) }
    }

    /** Where the phones placed new destinations and how fast, for the fleet and per city (0119). */
    suspend fun placeLookups(days: Int): Result<PlaceLookupReportData> {
        if (days !in 1..30) return rejected()
        return AdminNetwork.adminRpc("admin_place_lookup_report", buildJsonObject { put("p_days", days) })
            .mapCatching { body -> PlaceLookupReport.parse(json.parseToJsonElement(body) as JsonObject) }
    }

    /** A WhatsApp chat or a call opened from the page, recorded against the driver's step (0118). */
    suspend fun journeyContact(driverId: String, step: String, channel: String): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId) || step !in StuckDrivers.STEPS || channel !in setOf("whatsapp", "call")) return rejected()
        return AdminNetwork.adminRpc("admin_journey_contact", buildJsonObject {
            put("p_driver", driverId); put("p_step", step); put("p_channel", channel)
        }).mapCatching { body -> okOrError(body)?.let { throw FeatureException(FeatureFailure.REJECTED, it) } }
    }

    /** How many drivers a guidance send reached, or the server's error code (nobody, bad_text, too_many, bad_step). */
    data class GuideResult(val count: Int, val error: String?)

    /**
     * In-app guidance (0118) to [driverIds], every one at [step]; [clientId] stays with the send so a retry never sends
     * twice.
     */
    suspend fun journeyGuide(driverIds: List<String>, step: String, title: String, body: String, action: String, clientId: String): Result<GuideResult> {
        val cleanTitle = title.trim(); val cleanBody = body.trim()
        if (driverIds.isEmpty() || driverIds.size > 1000 || driverIds.any { !UUID_PATTERN.matches(it) } || step !in StuckDrivers.STEPS ||
            cleanTitle.length !in 2..80 || cleanBody.length !in 2..500 || action !in notificationActions() || !UUID_PATTERN.matches(clientId)) return rejected()
        return AdminNetwork.adminRpc("admin_journey_guide", buildJsonObject {
            put("p_drivers", JsonArray(driverIds.map { JsonPrimitive(it) })); put("p_step", step)
            put("p_title", cleanTitle); put("p_body", cleanBody); put("p_action", action.ifEmpty { null }); put("p_client_id", clientId)
        }).mapCatching { text ->
            val o = json.parseToJsonElement(text) as JsonObject
            if (o.bool("ok") == true) GuideResult(o.int("count") ?: 0, null) else GuideResult(0, o.str("error") ?: "failed")
        }
    }

    /** Which ride apps the drivers have and use (0059). */
    /** The driver's way from opening the app to an accepted offer, each step done or missing (0092). */
    suspend fun driverJourney(driverId: String): Result<DriverJourney?> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_journey", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { body -> StuckDrivers.journey(json.parseToJsonElement(body) as? JsonObject) }
    }

    /** How many subscriptions have expired, or ([apply]) every one of them renewed by [days] (0092); the count either way. */
    suspend fun renewExpired(days: Int, apply: Boolean): Result<Int> {
        if (days !in 1..365) return rejected()
        return AdminNetwork.adminRpc("admin_renew_expired", buildJsonObject { put("p_days", days); put("p_apply", apply) })
            .mapCatching { body ->
                val o = json.parseToJsonElement(body) as JsonObject
                if ((o["ok"] as? JsonPrimitive)?.booleanOrNull != true) throw FeatureException(FeatureFailure.REJECTED, (o["error"] as? JsonPrimitive)?.contentOrNull)
                (o["count"] as? JsonPrimitive)?.intOrNull ?: 0
            }
    }

    /** An announcement only [driverId] receives (0092); the server's error code, or null when it was sent. */
    suspend fun announceToDriver(driverId: String, title: String, body: String, icon: String, days: Int?,
                                 clientId: String = newClientId()): Result<String?> {
        if (!UUID_PATTERN.matches(driverId) || (days != null && days !in 1..365)) return rejected()
        // The board's own rule (audit 19 N-05): a refusal named here, before the server is asked.
        app.sabbaq.notifications.Announcements.error(title.trim(), body, icon, emptyList())?.let { return Result.success(it) }
        return AdminNetwork.adminRpc("admin_announce_to_driver", buildJsonObject {
            put("p_driver", driverId); put("p_title", title.trim()); put("p_body", body); put("p_icon", icon); put("p_days", days)
            put("p_client_id", clientId)
        }).mapCatching { res ->
            val o = json.parseToJsonElement(res) as JsonObject
            if ((o["ok"] as? JsonPrimitive)?.booleanOrNull == true) null else (o["error"] as? JsonPrimitive)?.contentOrNull ?: "unknown"
        }
    }

    /** The administration's own notes on a driver (0122), newest first; never seen by the driver. */
    data class DriverNote(val id: Long, val body: String, val author: String?, val authorId: String?, val at: Instant?,
                          /** Pinned first and on the driver's page top, and its category (0141, audit 19 §8.7). */
                          val pinned: Boolean = false, val category: String? = null)

    val NOTE_CATEGORIES = listOf("billing", "technical", "warning", "vip")

    suspend fun setNotePin(id: Long, pinned: Boolean, category: String?): Result<List<DriverNote>> {
        if (category != null && category !in NOTE_CATEGORIES) return rejected()
        return AdminNetwork.adminRpc("admin_set_note_pin", buildJsonObject { put("p_id", id); put("p_pinned", pinned); put("p_category", category) })
            .mapCatching(::parseNotes)
    }

    /** Who holds a support conversation and who else reads it now (0141, audit 19 §8.3); asked with the conversation. */
    data class SupportPresence(val assignedName: String?, val mine: Boolean, val viewingName: String?)

    suspend fun supportPresence(driverId: String): Result<SupportPresence> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_support_presence", buildJsonObject { put("p_driver", driverId) }).mapCatching { body ->
            val o = json.parseToJsonElement(body) as JsonObject
            if (o.bool("ok") != true) throw FeatureException(FeatureFailure.REJECTED, o.str("error"))
            SupportPresence(o.str("assigned_name"), o.bool("mine") == true, o.str("viewing_name"))
        }
    }

    suspend fun supportClaim(driverId: String, take: Boolean): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_support_claim", buildJsonObject { put("p_driver", driverId); put("p_take", take) }).mapCatching(::okOrRefused)
    }

    /** The administration's own quick replies (0141, audit 19 §8.5). */
    data class CannedReply(val id: Long, val title: String, val body: String)

    private fun parseCanned(body: String): List<CannedReply> = rows(body).mapNotNull { o ->
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
        CannedReply(id, o.str("title") ?: return@mapNotNull null, o.str("body") ?: return@mapNotNull null)
    }

    suspend fun cannedReplies(): Result<List<CannedReply>> = AdminNetwork.adminRpc("admin_canned_replies").mapCatching(::parseCanned)

    suspend fun saveCannedReply(title: String, body: String): Result<List<CannedReply>> {
        if (title.trim().length !in 1..40 || body.trim().length !in 1..1000) return rejected("bad_reply")
        return AdminNetwork.adminRpc("admin_save_canned_reply", buildJsonObject { put("p_id", null as Long?); put("p_title", title.trim()); put("p_body", body.trim()) })
            .mapCatching { b ->
                (runCatching { json.parseToJsonElement(b) as? JsonObject }.getOrNull())?.let { o -> throw FeatureException(FeatureFailure.REJECTED, o.str("error")) }
                parseCanned(b)
            }
    }

    suspend fun deleteCannedReply(id: Long): Result<List<CannedReply>> =
        AdminNetwork.adminRpc("admin_delete_canned_reply", buildJsonObject { put("p_id", id) }).mapCatching(::parseCanned)

    /** One line of a driver's story (0141, audit 19 §8.6). */
    data class TimelineEvent(val at: Instant?, val kind: String, val what: String?, val by: String?)

    suspend fun driverTimeline(driverId: String, before: Instant? = null): Result<List<TimelineEvent>> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_timeline", buildJsonObject { put("p_driver", driverId); put("p_before", before?.toString()) })
            .mapCatching { body -> rows(body).map { o -> TimelineEvent(o.instant("at"), o.str("kind") ?: "audit", o.str("what"), o.str("by")) } }
    }

    const val NOTE_MAX = 1000

    /** The driver's newest Play Integrity check (0179), or null when there is none. */
    suspend fun driverIntegrity(driverId: String): Result<DeviceIntegrity?> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_integrity", buildJsonObject { put("p_driver", driverId) }).map(DeviceIntegrity::parse)
    }

    suspend fun driverNotes(driverId: String): Result<List<DriverNote>> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_driver_notes", buildJsonObject { put("p_driver", driverId) }).mapCatching(::parseNotes)
    }

    suspend fun addDriverNote(driverId: String, body: String, clientId: String = newClientId()): Result<List<DriverNote>> {
        if (!UUID_PATTERN.matches(driverId) || body.trim().length !in 1..NOTE_MAX) return rejected()
        return AdminNetwork.adminRpc("admin_add_driver_note", buildJsonObject {
            put("p_driver", driverId); put("p_body", body.trim()); put("p_client_id", clientId)
        })
            .mapCatching(::parseNotes)
    }

    suspend fun deleteDriverNote(id: Long): Result<List<DriverNote>> =
        AdminNetwork.adminRpc("admin_delete_driver_note", buildJsonObject { put("p_id", id) }).mapCatching(::parseNotes)

    internal fun parseNotes(body: String): List<DriverNote> = rows(body).mapNotNull { o ->
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
        val text = o.str("body") ?: return@mapNotNull null
        DriverNote(id, text, o.str("author"), o.str("author_id"), o.instant("at"), o.bool("pinned") == true, o.str("category"))
    }

    /** The ride apps of [version]'s drivers alone (0093), or of the whole fleet. */
    suspend fun rideAppStats(days: Int, version: String? = null): Result<AdminRideAppStats> =
        AdminNetwork.adminRpc("admin_ride_app_stats", buildJsonObject { put("p_days", days); version?.let { put("p_version", it) } })
            .mapCatching { body -> RideAppStats.parse(json.parseToJsonElement(body) as JsonObject) }

    /** The statistics of [version] alone (0093), or of the whole fleet; without a version a server before 0093 answers too. */
    suspend fun appStats(days: Int, version: String? = null): Result<AdminAppStats> =
        AdminNetwork.adminRpc("admin_app_stats", buildJsonObject { put("p_days", days); version?.let { put("p_version", it) } })
            .mapCatching { body -> AppStats.parse(json.parseToJsonElement(body) as JsonObject) }
            .map { s -> s.copy(profileNow = profileLatest(days).getOrDefault(emptyMap()),
                signIns = AdminNetwork.adminRpc("admin_sign_ins", buildJsonObject { put("p_days", days) })
                    .mapCatching { b -> (json.parseToJsonElement(b) as JsonObject).long("sign_ins") }.getOrNull()) }

    suspend fun notificationFunnel(days: Int): Result<List<NotifOutcome>> =
        AdminNetwork.adminRpc("admin_notification_funnel", buildJsonObject { put("p_days", days.coerceIn(1, 30)) }).mapCatching { body ->
            (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
                NotifOutcome(o.str("version") ?: "?", o.str("outcome") ?: return@mapNotNull null, o.long("n") ?: 0, o.long("drivers") ?: 0)
            }
        }

    /** The daily timing tuning on or off (0146, full administrators), and its last ten policies. */
    suspend fun setTimingAutotune(on: Boolean): Result<Unit> =
        AdminNetwork.adminRpc("admin_set_timing_autotune", buildJsonObject { put("p_on", on) }).map { }

    data class AutotuneStep(val version: Int, val note: String, val status: String, val at: Instant?, val endReason: String?)

    suspend fun timingAutotuneHistory(): Result<List<AutotuneStep>> = AdminNetwork.adminRpc("admin_timing_autotune_history").mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
            AutotuneStep(o.int("version") ?: return@mapNotNull null, o.str("note").orEmpty(), o.str("status").orEmpty(), o.instant("at"), o.str("end_reason"))
        }
    }

    /** The period's Sabbaq builds alone (0146), to pick the tab before the first statistics load. */
    suspend fun statsBuilds(days: Int): Result<List<StatsBuild>> =
        AdminNetwork.adminRpc("admin_stats_builds", buildJsonObject { put("p_days", days) }).mapCatching { body ->
            AppStats.builds(json.parseToJsonElement(body) as? JsonArray)
        }

    /** Each screen profile's newest mode on the phones (0146); empty from a server before it, and the counts decide. */
    suspend fun profileLatest(days: Int): Result<Map<String, String>> =
        AdminNetwork.adminRpc("admin_profile_latest", buildJsonObject { put("p_days", days.coerceIn(1, 30)) }).mapCatching { body ->
            (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .mapNotNull { o -> (o.str("id") ?: return@mapNotNull null) to (o.str("mode") ?: return@mapNotNull null) }.toMap()
        }

    /** The offers' way per ride app in 24 hours (0146), so a small app failing is seen. */
    data class AppWay(val provider: String, val offers: Long, val readMisses: Long, val taps: Long, val confirmed: Long, val drivers: Long)

    suspend fun overviewByApp(): Result<List<AppWay>> = AdminNetwork.adminRpc("admin_overview_by_app", buildJsonObject { put("p_hours", 24) }).mapCatching { body ->
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
            AppWay(o.str("provider") ?: return@mapNotNull null, o.long("offers") ?: 0, o.long("read_misses") ?: 0, o.long("taps") ?: 0,
                o.long("confirmed") ?: 0, o.long("drivers") ?: 0)
        }
    }

    /** The waits before a tap measured in the field and the values the daily tuning sets (0110). */
    suspend fun timingReport(days: Int): Result<AdminTimingReport> =
        AdminNetwork.adminRpc("admin_timing_report", buildJsonObject { put("p_days", days) })
            .mapCatching { body -> TimingReport.parse(json.parseToJsonElement(body) as JsonObject) }

    /** What the engine fixed by itself (0058): whether it is on, and its latest steps, newest first. */
    suspend fun autohealLog(): Result<Pair<Boolean, List<AutohealStep>>> =
        AdminNetwork.adminRpc("admin_autoheal_log", buildJsonObject { put("p_limit", 20) }).mapCatching { body ->
            val root = json.parseToJsonElement(body) as JsonObject
            (root.bool("enabled") == true) to (root["log"] as? JsonArray).orEmpty().mapNotNull { e ->
                val r = e as? JsonObject ?: return@mapNotNull null
                AutohealStep(r.instant("at"), r.str("provider") ?: return@mapNotNull null, r.str("version").orEmpty(), r.str("stage").orEmpty(), r.int("policy"), r.str("detail"))
            }
        }

    /** «مشاكل الدخول»: failed sign-ins reported by the phones, grouped by cause, and the sign-ins that worked (0054). */
    suspend fun loginHealth(days: Int = 7): Result<AdminLoginHealth> =
        AdminNetwork.adminRpc("admin_login_health", buildJsonObject { put("p_days", days) }).mapCatching { body ->
            val root = json.parseToJsonElement(body) as JsonObject
            val s = root["signins"] as? JsonObject
            AdminLoginHealth(
                groups = (root["groups"] as? JsonArray).orEmpty().mapNotNull { e ->
                    val r = e as? JsonObject ?: return@mapNotNull null
                    LoginFailureGroup(r.str("stage") ?: return@mapNotNull null, r.str("code") ?: return@mapNotNull null, r.int("http") ?: 0,
                        r.str("provider_code"), r.int("n") ?: 0, r.int("devices") ?: 0, r.instant("last_at"), r.str("detail"), r.str("app_version"))
                },
                recent = (root["recent"] as? JsonArray).orEmpty().mapNotNull { e ->
                    val r = e as? JsonObject ?: return@mapNotNull null
                    LoginFailure(r.instant("at"), r.str("stage") ?: return@mapNotNull null, r.str("code") ?: return@mapNotNull null, r.int("http") ?: 0,
                        r.str("provider_code"), r.str("detail"), r.str("support_id"), r.str("app_version"), r.str("maker"), r.int("sdk"))
                },
                signins = LoginSignins(s?.int("google_users") ?: 0, s?.int("phone_users") ?: 0, s?.instant("last_google"), s?.instant("last_phone"),
                    s?.int("new_24h") ?: 0, s?.int("signins_24h") ?: 0),
                // A server before 0137 has no such key: no line, not zeros.
                phoneAccess = (root["phone_access"] as? JsonObject)?.let { p ->
                    PhoneAccessDay(
                        byOutcome = (p["by_outcome"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.intOrNull?.let { k to it } }.toMap(),
                        senders = p.int("senders") ?: 0, limitedSenders = p.int("limited_senders") ?: 0, resetsUsed = p.int("resets_used") ?: 0)
                },
            )
        }

    // ---- Activation codes

    // A function, not a table read (audit 05 H-03): a limited role passes is_admin() only inside its own functions
    // (0124), so the read always came back empty for «payments». One more row than the page says whether more follow.
    /** The codes list's filters (audit 20 H-06): state, days, batch and a part of a code or batch; empty = every code. */
    data class CodeFilter(val status: String? = null, val days: Int? = null, val batch: String? = null, val search: String = "") {
        val empty: Boolean get() = status == null && days == null && batch == null && search.isBlank()
    }

    suspend fun codes(offset: Int, filter: CodeFilter = CodeFilter()): Result<AdminPageOf<AdminCode>> =
        AdminNetwork.adminRpc("admin_list_codes", buildJsonObject {
            put("p_limit", PAGE_SIZE + 1); put("p_offset", offset.coerceAtLeast(0))
            // Filtered on the server (0145); with none, the two-argument form every server has.
            if (!filter.empty) {
                put("p_status", filter.status); put("p_days", filter.days); put("p_batch", filter.batch)
                put("p_search", AdminInputs.normalizeDigits(filter.search).trim().take(40).ifEmpty { null })
            }
        })
            .mapCatching { body ->
                val list = rows(body).mapNotNull { row ->
                    AdminCode(row.str("code") ?: return@mapNotNull null, row.int("days"), row.str("batch"),
                        row.str("redeemed_by"), row.bool("revoked") == true, row.instant("created_at"), row.instant("redeemed_at"), row.str("redeemed_name"))
                }
                AdminPageOf(list.take(PAGE_SIZE), offset, hasMore = list.size > PAGE_SIZE)
            }

    /** Count, days and batch exactly as admin_generate_codes accepts them; null when invalid. */
    fun generationValues(countText: String, days: Int, batchText: String): Triple<Int, Int, String?>? {
        val count = AdminInputs.boundedInt(countText, 1, 500) ?: return null
        val batch = batchText.trim()
        if (days !in CODE_DAYS || batch.length > 80 || batch.any { it.isISOControl() }) return null
        return Triple(count, days, batch.ifEmpty { null })
    }

    /** How long a batch may be redeemed, in days from now; null = no end (0145, audit 20 §8.7). */
    val CODE_EXPIRY_DAYS = listOf(30, 90, 180, 365)

    suspend fun generateCodes(count: Int, days: Int, batch: String?, clientId: String = newClientId(), expiresInDays: Int? = null): Result<List<String>> {
        if (count !in 1..500 || days !in CODE_DAYS || (batch != null && (batch.length > 80 || batch.any { it.isISOControl() }))) return rejected()
        if (expiresInDays != null && expiresInDays !in CODE_EXPIRY_DAYS) return rejected()
        return AdminNetwork.adminRpc("admin_generate_codes", buildJsonObject {
            put("p_days", days); put("p_count", count); put("p_batch", batch); put("p_client_id", clientId)
            // The end goes only when chosen, so a batch without one keeps the four-argument form.
            // In days: the server counts them from its own clock (review admin #41).
            expiresInDays?.let { put("p_expires_days", it) }
        }).mapCatching { body ->
            (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { element ->
                (element as? JsonPrimitive)?.contentOrNull ?: (element as? JsonObject)?.values?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }
            }
        }
    }

    /** One batch at a glance (admin_code_batches, 0145, audit 20 §8.6). */
    data class CodeBatch(val batch: String, val createdAt: Instant?, val days: Int, val total: Int, val used: Int, val available: Int,
                         val revoked: Int, val expiresAt: Instant?)
    data class CodeBatches(val batches: List<CodeBatch>, val lowStock: Int?, val low: List<Pair<Int, Int>>)

    suspend fun codeBatches(): Result<CodeBatches> = AdminNetwork.adminRpc("admin_code_batches").mapCatching { parseCodeBatches(it) }

    internal fun parseCodeBatches(body: String): CodeBatches {
        val o = json.parseToJsonElement(body) as JsonObject
        val batches = (o["batches"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            CodeBatch(it.str("batch").orEmpty(), it.instant("created"), it.int("days") ?: 0, it.int("total") ?: 0, it.int("used") ?: 0,
                it.int("available") ?: 0, it.int("revoked") ?: 0, it.instant("expires_at"))
        }
        val low = (o["low"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { r ->
            (r.int("days") ?: return@mapNotNull null) to (r.int("available") ?: 0)
        }
        return CodeBatches(batches, (o["low_stock"] as? JsonPrimitive)?.intOrNull, low)
    }

    /** The available-codes level under which the home page says so; null = never (full administrators). */
    suspend fun setCodesLowStock(level: Int?): Result<Unit> {
        if (level != null && level !in 1..100_000) return rejected()
        return AdminNetwork.adminRpc("admin_set_codes_low_stock", buildJsonObject { put("p_level", level) }).map { }
    }

    /** Only an unused code can be revoked; the server refuses a redeemed one. */
    suspend fun revokeCode(code: String): Result<Unit> {
        if (!Regex("^[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){3}$").matches(code)) return rejected()
        return AdminNetwork.adminRpc("admin_revoke_code", buildJsonObject { put("p_code", code) }).map { }
    }

    sealed interface ExportResult {
        data class Ready(val count: Int) : ExportResult
        data object Empty : ExportResult
        data object TooMany : ExportResult
        data object Incomplete : ExportResult
    }

    /**
     * Every available code into [out], or nothing: the server's exact count must match the rows received, once each, so a
     * capped or truncated response never becomes a partial file (anything but [ExportResult.Ready] leaves no file). Each
     * page goes to [out] as it comes; only the codes are remembered, to find a repeated one (Gemini 279 #197).
     */
    suspend fun exportAvailableCodes(out: Appendable, batch: String? = null, onProgress: (Int) -> Unit = {}): Result<ExportResult> {
        // Audited on the server, read in keyset pages so a large batch is whole (review admin #9).
        val seen = HashSet<String>()
        var count = 0
        var after: String? = null
        var total: Long? = null
        repeat(MAX_EXPORT_ROWS / EXPORT_PAGE + 2) {
            // One batch's available codes alone (admin_export_batch, 0145, audit 20 §8.6), or all of them.
            val page = (if (batch == null) AdminNetwork.adminRpc("admin_export_codes", buildJsonObject { put("p_after", after); put("p_limit", EXPORT_PAGE) })
                else AdminNetwork.adminRpc("admin_export_batch", buildJsonObject { put("p_batch", batch); put("p_after", after); put("p_limit", EXPORT_PAGE) }))
                .mapCatching { exportPage(it) }.getOrElse { return Result.failure(it) }
            if (total == null) {
                total = page.total ?: return Result.success(ExportResult.Incomplete)
                if ((total ?: 0) > MAX_EXPORT_ROWS) return Result.success(ExportResult.TooMany)
                runCatching { out.append(AdminInputs.codesCsvHead()) }.onFailure { return Result.failure(it) }
            }
            runCatching { out.append(AdminInputs.codesCsvLines(page.codes)) }.onFailure { return Result.failure(it) }
            count += page.codes.size
            page.codes.forEach { seen += it.code }
            onProgress(count)
            after = page.next ?: return Result.success(exportResult(count, seen.size == count, total))
        }
        return Result.success(ExportResult.Incomplete)
    }

    private const val EXPORT_PAGE = 1000

    internal data class ExportPage(val total: Long?, val codes: List<AdminExportCode>, val next: String?)

    internal fun exportPage(body: String): ExportPage {
        val o = json.parseToJsonElement(body) as JsonObject
        val codes = (o["codes"] as? JsonArray).orEmpty().mapNotNull { e ->
            val row = e as? JsonObject ?: return@mapNotNull null
            AdminExportCode(row.str("code") ?: return@mapNotNull null, row.int("days"), row.str("batch"))
        }
        return ExportPage((o["total"] as? JsonPrimitive)?.longOrNull, codes, o.str("next"))
    }

    /** The file only when every row the server counted arrived ([count] of them), once each ([unique]). */
    internal fun exportResult(count: Int, unique: Boolean, total: Long?): ExportResult = when {
        total == null || count.toLong() != total || !unique -> ExportResult.Incomplete
        count == 0 -> ExportResult.Empty
        else -> ExportResult.Ready(count)
    }

    // ---- Commercial policy

    /** The confirmed policy, or a failure: a reply missing any field never fills the form. */
    suspend fun policy(): Result<AdminPolicy> = AdminNetwork.adminRpc("admin_commercial_policy").mapCatching { body ->
        parsePolicy(json.parseToJsonElement(body) as? JsonObject) ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
    }

    internal fun parsePolicy(row: JsonObject?): AdminPolicy? {
        row ?: return null
        val trialEnabled = row.bool("trial_enabled") ?: return null
        val trialDays = row.int("trial_days")?.takeIf { it in 1..365 } ?: return null
        val price = (row["price_minor"] as? JsonPrimitive)?.longOrNull?.takeIf { it in AdminInputs.MIN_MINOR..AdminInputs.MAX_MINOR } ?: return null
        val days = row.int("subscription_days")?.takeIf { it in 1..365 } ?: return null
        if (row.str("currency") != "SAR") return null
        val contact = row["purchase_contact_url"]
        val contactUrl = when {
            contact == null || contact is JsonNull -> null
            else -> row.str("purchase_contact_url")?.takeIf(AdminInputs::isHttpsContact) ?: return null
        }
        val updatedAt = row.instant("updated_at") ?: return null
        return AdminPolicy(trialEnabled, trialDays, price, days, contactUrl,
            row.str("admin_whatsapp")?.takeIf(AdminInputs.WHATSAPP::matches), updatedAt)
    }

    /**
     * Saves the policy in one server operation, then the WhatsApp number in its own; the caller
     * reloads afterwards so the form only shows values the server confirmed.
     */
    suspend fun savePolicy(policy: AdminPolicy): Result<Unit> {
        if (policy.trialDays !in 1..365 || policy.subscriptionDays !in 1..365 || policy.priceMinor !in AdminInputs.MIN_MINOR..AdminInputs.MAX_MINOR ||
            (policy.contactUrl != null && !AdminInputs.isHttpsContact(policy.contactUrl)) ||
            (policy.whatsapp != null && !AdminInputs.WHATSAPP.matches(policy.whatsapp))) {
            return rejected()
        }
        // One server operation for both, against the policy as it was loaded (audit 20 H-04: two calls left one half saved,
        // and two administrators wrote over each other).
        return AdminNetwork.adminRpc("admin_save_offer", buildJsonObject {
            put("p_trial_enabled", policy.trialEnabled)
            put("p_trial_days", policy.trialDays)
            put("p_price_minor", policy.priceMinor)
            put("p_subscription_days", policy.subscriptionDays)
            put("p_purchase_contact_url", policy.contactUrl)
            put("p_whatsapp", policy.whatsapp)
            put("p_expected", policy.updatedAt.toString())
        }).mapCatching { body ->
            val o = json.parseToJsonElement(body) as JsonObject
            if (o.bool("ok") != true) throw FeatureException(FeatureFailure.REJECTED, o.str("error"))
        }
    }

    data class ReferralLeader(val name: String, val code: String, val invited: Int, val rewarded: Int, val id: String? = null)
    data class ReferralSettings(
        val enabled: Boolean, val rewardDays: Int, val claimWindowDays: Int,
        val claims: Int, val rewarded: Int, val rejected: Int, val top: List<ReferralLeader>,
    )

    suspend fun referralSettings(): Result<ReferralSettings> =
        AdminNetwork.adminRpc("admin_referral_settings").mapCatching { parseReferral(it) }

    suspend fun saveReferralSettings(enabled: Boolean, rewardDays: Int, claimWindowDays: Int): Result<ReferralSettings> {
        if (rewardDays !in 1..90 || claimWindowDays !in 1..30) return rejected()
        return AdminNetwork.adminRpc("admin_referral_settings", buildJsonObject {
            put("p_enabled", enabled); put("p_reward_days", rewardDays); put("p_claim_window_days", claimWindowDays)
        }).mapCatching { parseReferral(it) }
    }

    private fun parseReferral(body: String): ReferralSettings {
        val row = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
        return ReferralSettings(
            enabled = row.bool("enabled") ?: throw FeatureException(FeatureFailure.UNAVAILABLE),
            rewardDays = row.int("reward_days") ?: 7, claimWindowDays = row.int("claim_window_days") ?: 7,
            claims = row.int("claims") ?: 0, rewarded = row.int("rewarded") ?: 0, rejected = row.int("rejected") ?: 0,
            top = (row["top"] as? JsonArray).orEmpty().mapNotNull { t ->
                val o = t as? JsonObject ?: return@mapNotNull null
                ReferralLeader(o.str("name").orEmpty(), o.str("code").orEmpty(), o.int("invited") ?: 0, o.int("rewarded") ?: 0,
                    o.str("id")?.takeIf(UUID_PATTERN::matches))
            },
        )
    }

    /** `admin_geocode_settings`: the key itself never comes back, only whether one is set. */
    data class GeocodeSettings(
        val enabled: Boolean,
        val hasKey: Boolean,
        val monthlyCap: Int,
        val driverDailyCap: Int,
        val monthCalls: Int,
        val cachedAddresses: Int,
    )

    /** A Google API key: letters, digits, '-' and '_' (Google keys are 39 characters). */
    val GEOCODE_KEY = Regex("[A-Za-z0-9_-]{20,80}")

    suspend fun geocodeSettings(): Result<GeocodeSettings> =
        AdminNetwork.adminRpc("admin_geocode_settings").mapCatching { parseGeocode(it) }

    /** Removes the stored Google key (audit 29 M-04: an empty field meant «keep it», so a key could never be taken out). */
    suspend fun removeGeocodeKey(): Result<GeocodeSettings> =
        AdminNetwork.adminRpc("admin_geocode_settings", buildJsonObject { put("p_enabled", false); put("p_google_api_key", "") })
            .mapCatching { parseGeocode(it) }

    /** The phones' shared addresses (0120) and their switch (0147, audit 29 M-04). */
    data class GeocodeShare(val enabled: Boolean, val votes: Int, val google: Int, val phones: Int, val manual: Int, val disputed: Int)

    /** [enabled] null only reads. */
    suspend fun geocodeShare(enabled: Boolean? = null): Result<GeocodeShare> =
        AdminNetwork.adminRpc("admin_geocode_share", buildJsonObject { enabled?.let { put("p_enabled", it) } }).mapCatching { body ->
            val row = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
            val by = row["by_source"] as? JsonObject
            GeocodeShare(row.bool("enabled") ?: throw FeatureException(FeatureFailure.UNAVAILABLE), row.int("votes") ?: 0,
                by?.int("google") ?: 0, by?.int("phones") ?: 0, by?.int("manual") ?: 0, (row["disputed"] as? JsonArray)?.size ?: 0)
        }

    suspend fun saveGeocodeSettings(enabled: Boolean, key: String?, monthlyCap: Int, driverDailyCap: Int): Result<GeocodeSettings> {
        if (monthlyCap < 0 || driverDailyCap < 0 || (key != null && !GEOCODE_KEY.matches(key))) return rejected()
        return AdminNetwork.adminRpc("admin_geocode_settings", buildJsonObject {
            put("p_enabled", enabled)
            key?.let { put("p_google_api_key", it) }
            put("p_monthly_cap", monthlyCap)
            put("p_driver_daily_cap", driverDailyCap)
        }).mapCatching { parseGeocode(it) }
    }

    private fun parseGeocode(body: String): GeocodeSettings {
        val row = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
        return GeocodeSettings(
            enabled = row.bool("enabled") ?: throw FeatureException(FeatureFailure.UNAVAILABLE),
            hasKey = row.bool("has_key") ?: false,
            monthlyCap = row.int("monthly_cap") ?: 0,
            driverDailyCap = row.int("driver_daily_cap") ?: 0,
            monthCalls = row.int("month_calls") ?: 0,
            cachedAddresses = row.int("cached_addresses") ?: 0,
        )
    }

    /** `admin_places_settings`: the paid Places step of zone warming and its stored cells. */
    data class PlacesSettings(val enabled: Boolean, val cells: Int)

    /** [enabled] null only reads. */
    suspend fun placesSettings(enabled: Boolean? = null): Result<PlacesSettings> =
        AdminNetwork.adminRpc("admin_places_settings", buildJsonObject { enabled?.let { put("p_enabled", it) } }).mapCatching { body ->
            val row = json.parseToJsonElement(body) as? JsonObject ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
            PlacesSettings(row.bool("places_enabled") ?: throw FeatureException(FeatureFailure.UNAVAILABLE), row.int("cells") ?: 0)
        }

    /** One shared address (admin_geocode_browse, 0145, audit 20 §8.13): its key (address@cell), source, uses, point and voters. */
    data class GeocodeEntry(val key: String, val address: String, val source: String, val hits: Int, val createdAt: String,
                            val lat: Double?, val lng: Double?, val voters: Int)
    val GEOCODE_SOURCES = listOf("phones", "google", "manual")

    suspend fun geocodeBrowse(source: String?, search: String, limit: Int = 50): Result<List<GeocodeEntry>> {
        if ((source != null && source !in GEOCODE_SOURCES) || search.length > 80 || limit !in 1..200) return rejected()
        return AdminNetwork.adminRpc("admin_geocode_browse", buildJsonObject {
            put("p_source", source); put("p_search", search.trim().ifBlank { null }); put("p_limit", limit)
        }).mapCatching { body -> parseGeocodeBrowse(body) }
    }

    internal fun parseGeocodeBrowse(body: String): List<GeocodeEntry> =
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val point = o["point"] as? JsonObject
            GeocodeEntry(o.str("key") ?: return@mapNotNull null, o.str("address").orEmpty(), o.str("source").orEmpty(), o.int("hits") ?: 0,
                o.str("created_at").orEmpty(), (point?.get("lat") as? JsonPrimitive)?.doubleOrNull, (point?.get("lng") as? JsonPrimitive)?.doubleOrNull,
                o.int("voters") ?: 0)
        }

    /** Removes one shared address exactly (its cell too) and the phones' votes behind it. */
    suspend fun geocodeForgetKey(key: String): Result<Int> {
        if (key.length !in 1..240) return rejected()
        return AdminNetwork.adminRpc("admin_geocode_forget_key", buildJsonObject { put("p_key", key) })
            .mapCatching { body -> (json.parseToJsonElement(body) as? JsonObject)?.int("removed") ?: 0 }
    }

    /** Every vote one driver's phone gave, and the shared points those votes helped make (a poisoning driver). */
    suspend fun geocodeForgetDriver(driverId: String): Result<Pair<Int, Int>> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_geocode_forget_driver", buildJsonObject { put("p_driver", driverId) })
            .mapCatching { body -> (json.parseToJsonElement(body) as? JsonObject).let { (it?.int("points") ?: 0) to (it?.int("votes") ?: 0) } }
    }

    /** The phones' shared points made in the last [hours] hours, and their votes. */
    suspend fun geocodePurgePhones(hours: Int): Result<Int> {
        if (hours !in 1..720) return rejected()
        return AdminNetwork.adminRpc("admin_geocode_purge_phones", buildJsonObject { put("p_hours", hours) })
            .mapCatching { body -> (json.parseToJsonElement(body) as? JsonObject)?.int("removed") ?: 0 }
    }

    /** One referrer's month (admin_referral_report, 0145, audit 20 §8.8). */
    data class ReferrerMonth(val month: String, val name: String?, val code: String?, val invited: Int, val rewarded: Int, val refused: Int, val days: Int) {
        /** Most of a referrer's invitations refused as fraud: said in red (3 or more, half or more refused). */
        val suspicious: Boolean get() = invited >= 3 && refused * 2 >= invited
    }

    suspend fun referralReport(months: Int = 3): Result<List<ReferrerMonth>> {
        if (months !in 1..12) return rejected()
        return AdminNetwork.adminRpc("admin_referral_report", buildJsonObject { put("p_months", months) }).mapCatching { body ->
            (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { o ->
                ReferrerMonth(o.str("month").orEmpty(), o.str("name"), o.str("code"), o.int("invited") ?: 0, o.int("rewarded") ?: 0,
                    o.int("refused") ?: 0, o.int("days") ?: 0)
            }
        }
    }

    /** Forgets one stored address so the next lookup asks the map services again. */
    suspend fun geocodeForget(text: String): Result<Boolean> {
        val clean = text.trim()
        if (clean.length !in 2..200) return rejected()
        return AdminNetwork.adminRpc("admin_geocode_forget", buildJsonObject { put("p_text", clean) })
            .mapCatching { body -> (json.parseToJsonElement(body) as? JsonPrimitive)?.booleanOrNull == true }
    }

    /** The policy was saved but the WhatsApp number was not confirmed. */

    // ---- Notifications

    private val adminAr: Boolean get() = LocaleManager.isArabic()
    fun notificationKinds() = if (adminAr) linkedMapOf("info" to "معلومة", "warning" to "تنبيه", "success" to "خبر سار", "account" to "الاشتراك", "update" to "تحديث التطبيق")
        else linkedMapOf("info" to "Info", "warning" to "Warning", "success" to "Good news", "account" to "Subscription", "update" to "App update")
    fun notificationActions() = if (adminAr) linkedMapOf("" to "بدون زر", "open_account" to "فتح حسابي", "open_setup" to "إكمال الإعداد",
        "open_filters" to "مراجعة الشروط", "update_app" to "تحديث التطبيق", "open_support" to "فتح محادثة الدعم",
        "open_live_test" to "اختبار القبول الحي", "open_history" to "النشاط والتشخيص", "open_zones" to "المناطق")
        else linkedMapOf("" to "No button", "open_account" to "Open My Account", "open_setup" to "Complete setup",
        "open_filters" to "Review conditions", "update_app" to "Update the app", "open_support" to "Open support chat",
        "open_live_test" to "Live accept test", "open_history" to "Activity and diagnosis", "open_zones" to "Zones")
    fun notificationExpiry() = if (adminAr) linkedMapOf(0 to "لا ينتهي (يُحذف بعد 90 يومًا)", 1 to "يوم", 3 to "3 أيام", 7 to "أسبوع", 30 to "30 يومًا")
        else linkedMapOf(0 to "Does not expire (deleted after 90 days)", 1 to "A day", 3 to "3 days", 7 to "A week", 30 to "30 days")

    const val NOTIFICATIONS_CAP = 100
    /** The server's limit of one drivers' export (admin_export_drivers, 0030). */
    const val EXPORT_DRIVERS_CAP = 20_000

    suspend fun notifications(): Result<List<AdminNotification>> =
        AdminNetwork.adminRpc("admin_list_notifications", buildJsonObject { put("p_limit", NOTIFICATIONS_CAP) }).mapCatching { body ->
            rows(body).mapNotNull { row ->
                val id = row.str("id") ?: return@mapNotNull null
                AdminNotification(id, row.str("driver_id") == null, row.str("driver_name"), row.str("title").orEmpty(),
                    row.str("kind") ?: "info", row.int("read_count") ?: 0, row.instant("created_at"))
            }
        }

    /**
     * One message, sent once: [clientId] stays with the draft, so a retry after a lost answer returns the message the
     * server already stored instead of a second push to every driver, and the end is counted from the server's clock
     * (0115, review admin #36).
     */
    suspend fun sendNotification(driverId: String?, title: String, body: String, kind: String, action: String, expiryDays: Int, clientId: String): Result<Unit> {
        val cleanTitle = title.trim(); val cleanBody = body.trim()
        if (cleanTitle.length !in 2..80 || cleanBody.length !in 2..500 || kind !in notificationKinds() || action !in notificationActions() ||
            expiryDays !in notificationExpiry() || (driverId != null && !UUID_PATTERN.matches(driverId)) || !UUID_PATTERN.matches(clientId)) return rejected()
        return AdminNetwork.adminRpc("admin_send_notification", buildJsonObject {
            put("p_driver", driverId); put("p_title", cleanTitle); put("p_body", cleanBody)
            put("p_kind", kind); put("p_action", action.ifEmpty { null }); put("p_days", expiryDays.takeIf { it > 0 }); put("p_client_id", clientId)
        }).map { }
    }

    /** A notification sent later (0123): to everyone, one driver or a group; checked now by the server's own rules. */
    data class ScheduledNotification(val id: Long, val title: String, val target: String, val driverName: String?, val segment: String?,
                                     val sendAt: Instant?, val status: String, val error: String?, val by: String?)

    suspend fun scheduleNotification(target: String, driverId: String?, segment: String?, title: String, body: String, kind: String,
                                     action: String, expiryDays: Int, at: Instant, clientId: String = newClientId()): Result<Unit> {
        val cleanTitle = title.trim(); val cleanBody = body.trim()
        val targetOk = when (target) { "all" -> driverId == null && segment == null; "driver" -> driverId != null && UUID_PATTERN.matches(driverId) && segment == null
            "segment" -> driverId == null && segment != null; else -> false }
        if (!targetOk || cleanTitle.length !in 2..80 || cleanBody.length !in 2..500 || kind !in notificationKinds() || action !in notificationActions() ||
            expiryDays !in notificationExpiry()) return rejected()
        return AdminNetwork.adminRpc("admin_schedule_notification", buildJsonObject {
            put("p_target", target); put("p_driver", driverId); put("p_segment", segment); put("p_title", cleanTitle); put("p_body", cleanBody)
            put("p_kind", kind); put("p_action", action.ifEmpty { null }); put("p_days", expiryDays.takeIf { it > 0 }); put("p_send_at", at.toString())
            put("p_client_id", clientId)
        }).map { }
    }

    suspend fun scheduledNotifications(): Result<List<ScheduledNotification>> =
        AdminNetwork.adminRpc("admin_scheduled_notifications").mapCatching(::parseScheduled)

    suspend fun cancelScheduledNotification(id: Long): Result<Unit> =
        AdminNetwork.adminRpc("admin_cancel_scheduled_notification", buildJsonObject { put("p_id", id) }).map { }

    internal fun parseScheduled(body: String): List<ScheduledNotification> = rows(body).mapNotNull { o ->
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
        ScheduledNotification(id, o.str("title").orEmpty(), o.str("target") ?: "all", o.str("driver_name"), o.str("segment"),
            o.instant("send_at"), o.str("status") ?: "pending", o.str("error"), o.str("by"))
    }

    /** The audit log as CSV into [out] over [days] with the screen's filters (0123), and how many rows it holds; each
     * page goes to [out] as it comes (Gemini 279 #197). */
    suspend fun exportAudit(out: Appendable, days: Int, action: String?, actor: String?, onProgress: (Int) -> Unit = {}): Result<Int> {
        if (days !in 1..365) return rejected()
        // A thousand rows at a time by id (0139, audit 16 8.2), 20 000 at most as before.
        return runCatching {
            out.append(AdminControl.auditCsvHead())
            var count = 0
            var before: Long? = null
            while (count < EXPORT_DRIVERS_CAP) {
                val body = AdminNetwork.adminRpc("admin_export_audit_page", buildJsonObject {
                    put("p_days", days); put("p_action", action); put("p_actor", actor); put("p_before", before); put("p_limit", 1000)
                }).getOrThrow()
                val o = json.parseToJsonElement(body) as JsonObject
                val rows = JsonArray((o["rows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().take(EXPORT_DRIVERS_CAP - count))
                out.append(AdminControl.auditCsvLines(rows))
                count += rows.size
                onProgress(count)
                before = (o["next"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: break
            }
            count
        }
    }

    suspend fun deleteNotification(id: String): Result<Unit> {
        if (!UUID_PATTERN.matches(id)) return rejected()
        return AdminNetwork.adminRpc("admin_delete_notification", buildJsonObject { put("p_id", id) }).mapCatching(::trueOrGone)
    }

    // ---- Support inbox

    private fun threadRow(row: JsonObject): AdminThread? {
        val id = row.str("driver_id")?.takeIf(UUID_PATTERN::matches) ?: return null
        val last = row["last_message"] as? JsonObject
        return AdminThread(id, row.str("driver_name") ?: (if (LocaleManager.isArabic()) "سائق" else "Driver"), row.str("driver_phone").orEmpty(), row.str("status") == "closed",
            row.int("admin_unread")?.coerceAtLeast(0) ?: 0, row.instant("last_message_at"), last?.str("body"), last?.str("sender") == "admin")
    }

    /** One page of the inbox as the server filters it, how many match, and every unread reply of the open conversations. */
    data class AdminInbox(val threads: List<AdminThread>, val total: Int, val unreadTotal: Int,
                          /** Open conversations with unread messages, and those waiting for a reply (0141); null before it. */
                          val unreadThreads: Int? = null, val waiting: Int? = null)

    const val INBOX_PAGE = 50

    /**
     * The inbox searched and filtered on the server over every conversation, a page at a time (0115
     * admin_support_inbox, review admin #39): the 200 newest were all the old list, its search and its badge knew.
     */
    /** [waiting]: the open conversations whose last message is the driver's, the longest waiting first (0141, audit 19 §7.3). */
    suspend fun inbox(status: String?, search: String, unreadOnly: Boolean, offset: Int, waiting: Boolean = false): Result<AdminInbox> {
        if ((status != null && status != "open" && status != "closed") || offset < 0) return rejected()
        return AdminNetwork.adminRpc("admin_support_inbox", buildJsonObject {
            put("p_status", status?.let { JsonPrimitive(it) } ?: JsonNull); put("p_search", AdminInputs.normalizeDigits(search).trim().take(40).ifEmpty { null })
            put("p_unread", unreadOnly); put("p_limit", INBOX_PAGE); put("p_offset", offset); put("p_waiting", waiting)
        }).mapCatching(::inboxOf)
    }

    internal fun inboxOf(body: String): AdminInbox {
        val o = json.parseToJsonElement(body) as JsonObject
        val list = (o["threads"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::threadRow) }
        return AdminInbox(list, o.int("total")?.coerceAtLeast(list.size) ?: list.size, o.int("unread_total")?.coerceAtLeast(0) ?: 0,
            o.int("unread_threads")?.coerceAtLeast(0), o.int("waiting")?.coerceAtLeast(0))
    }

    /** Messages older than [beforeEpochMs] in one conversation (0115 admin_support_older), and whether still older ones exist. */
    suspend fun olderMessages(driverId: String, beforeEpochMs: Long): Result<Pair<List<SupportMessage>, Boolean>> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_support_older", buildJsonObject {
            put("p_driver", driverId); put("p_before", Instant.ofEpochMilli(beforeEpochMs).toString()); put("p_limit", 200)
        }).mapCatching { body ->
            val messages = SupportConversation.parseThread(json, body)?.messages.orEmpty()
            messages to ((json.parseToJsonElement(body) as? JsonObject)?.get("more")?.jsonPrimitive?.booleanOrNull == true)
        }
    }

    suspend fun conversation(driverId: String): Result<AdminConversation> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_support_thread", buildJsonObject { put("p_driver", driverId); put("p_limit", 200) }).mapCatching { body ->
            val root = json.parseToJsonElement(body) as JsonObject
            AdminConversation(
                name = root.str("driver_name") ?: (if (LocaleManager.isArabic()) "سائق" else "Driver"),
                phone = root.str("driver_phone").orEmpty(),
                closed = root.str("status") == "closed",
                appVersion = root.str("last_app_version")?.takeIf(VERSION_NAME::matches),
                correlationId = root.str("last_correlation_id")?.takeIf(AdminDiagnostics.SUPPORT_ID::matches),
                thread = SupportConversation.parseThread(json, body) ?: SupportThread(),
                rowsSent = (root["messages"] as? JsonArray)?.size ?: 0,
                driverReadAtEpochMs = AdminSupportRead.at(root.str("driver_read_at")),
            )
        }
    }

    /**
     * The client id is created once per typed reply and reused on retry, so a reply never doubles.
     * [imagePath] and [audioPath] are files already uploaded into the driver's folder.
     */
    suspend fun reply(driverId: String, clientId: String, body: String, imagePath: String? = null, audioPath: String? = null, audioMs: Int? = null): Result<Unit> {
        val text = SupportConversation.bodyFor(body, imagePath != null || audioPath != null)
        val filesOk = listOfNotNull(imagePath, audioPath).all { SupportConversation.FILE_PATH.matches(it) && it.startsWith("$driverId/") } &&
            (imagePath == null || imagePath.endsWith(".jpg")) && (audioPath == null || (audioPath.endsWith(".m4a") && SupportConversation.audioLengthOk(audioMs)))
        // The reply's id is checked like every other send's (audit 19 M-10).
        if (!UUID_PATTERN.matches(driverId) || !UUID_PATTERN.matches(clientId) || text == null || !filesOk) return rejected()
        return AdminNetwork.adminRpc("admin_support_reply", buildJsonObject {
            put("p_driver", driverId); put("p_client_id", clientId); put("p_body", text)
            imagePath?.let { put("p_image_path", it) }
            if (audioPath != null) { put("p_audio_path", audioPath); put("p_audio_ms", audioMs) }
        }).map { }
    }

    /** Uploads a reply's photo or voice note into the driver's folder of the «support» bucket. */
    suspend fun uploadSupportFile(driverId: String, bytes: ByteArray, audio: Boolean): Result<String> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return SupabaseClient.uploadSupportObject(driverId, bytes, audio)
    }

    /** The administration's one reaction on a message; null takes it back. */
    suspend fun react(messageId: String, reaction: String?): Result<Boolean> {
        if (!UUID_PATTERN.matches(messageId) || (reaction != null && reaction !in SupportConversation.REACTIONS)) return rejected()
        return AdminNetwork.adminRpc("admin_support_react", buildJsonObject { put("p_message_id", messageId); put("p_reaction", reaction) })
            .mapCatching { body -> (json.parseToJsonElement(body) as? JsonObject)?.get("ok")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true }
    }

    fun newClientId(): String = UUID.randomUUID().toString()

    suspend fun setThreadClosed(driverId: String, closed: Boolean): Result<Unit> {
        if (!UUID_PATTERN.matches(driverId)) return rejected()
        return AdminNetwork.adminRpc("admin_support_set_status", buildJsonObject {
            put("p_driver", driverId); put("p_status", if (closed) "closed" else "open")
        }).mapCatching(::trueOrGone)
    }

    // ---- Ride-app profiles

    suspend fun profiles(): Result<List<AdminProfile>> =
        AdminNetwork.adminRead("ride_profiles", "id,version,enabled,updated_at,body", "id.asc", 100).mapCatching { page ->
            rows(page.body).mapNotNull { row ->
                AdminProfile(row.str("id") ?: return@mapNotNull null, row.int("version") ?: 0, row.bool("enabled") == true, row.instant("updated_at"),
                    prettyJson.encodeToString(JsonObject.serializer(), row["body"] as? JsonObject ?: JsonObject(emptyMap())))
            }
        }

    /** Same rules as admin_upsert_profile and the app: valid id, required lists, a version above the published one. */
    /** The fields a profile may carry: the phone's own reader's (RideProfile), so a typo is refused, not silently ignored. */
    val PROFILE_KEYS: Set<String> = app.sabbaq.core.RideProfile.serializer().descriptor.let { d -> (0 until d.elementsCount).map(d::getElementName).toSet() }
    private val PACKAGE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    const val PROFILE_MAX_CHARS = 200_000

    /** The fields whose value differs from the published profile, for the confirmation (audit 21 HIGH-04). */
    fun profileDiff(next: JsonObject, published: AdminProfile?): List<String> {
        val old = published?.body?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return next.keys.sorted()
        return (next.keys + old.keys).filter { next[it] != old[it] }.sorted()
    }

    fun validateProfile(text: String, published: List<AdminProfile>): Result<JsonObject> {
        if (text.length > PROFILE_MAX_CHARS) return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "الملف أطول من $PROFILE_MAX_CHARS حرف." else "The profile is longer than $PROFILE_MAX_CHARS characters."))
        val parsed = runCatching { json.parseToJsonElement(text) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "المحتوى ليس JSON صالحًا." else "The content is not valid JSON."))
        val body = parsed as? JsonObject ?: return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "الملف يجب أن يكون كائن JSON." else "The file must be a JSON object."))
        val id = (body["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (id == null || !PROFILE_ID.matches(id)) return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "المعرّف id غير صالح." else "The id is invalid."))
        val version = (body["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        if (version == null || version < 1 || version > Int.MAX_VALUE) return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "رقم الإصدار version يجب أن يكون عددًا صحيحًا موجبًا." else "The version number must be a positive integer."))
        for (field in listOf("packages", "acceptLabels", "currencyTokens")) {
            val list = body[field] as? JsonArray
            if (list == null || list.none { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content?.isNotBlank() == true }) {
                return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "الحقل $field يجب أن يكون قائمة غير فارغة." else "The $field field must be a non-empty list."))
            }
        }
        // Every key one the phone reads (a typo was dropped there unseen), each package a real package name (a space or a
        // word broke the ride app's detection), and the whole read as the phone reads it (a wrong type is said here).
        (body.keys - PROFILE_KEYS).takeIf { it.isNotEmpty() }?.let { unknown ->
            return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "حقول لا يعرفها التطبيق: ${unknown.joinToString("، ")}." else "Fields the app does not know: ${unknown.joinToString(", ")}."))
        }
        (body["packages"] as JsonArray).mapNotNull { (it as? JsonPrimitive)?.content }.filterNot(PACKAGE::matches).takeIf { it.isNotEmpty() }?.let { bad ->
            return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "اسم حزمة غير صالح: «${bad.first()}»." else "Not a package name: «${bad.first()}»."))
        }
        runCatching { Json { ignoreUnknownKeys = true }.decodeFromJsonElement(app.sabbaq.core.RideProfile.serializer(), body) }.exceptionOrNull()?.let { e ->
            return Result.failure(IllegalArgumentException((if (LocaleManager.isArabic()) "لا يقرؤه التطبيق: " else "The app cannot read it: ") + (e.message?.lineSequence()?.firstOrNull() ?: "")))
        }
        published.firstOrNull { it.id == id }?.let { current ->
            if (version <= current.version) return Result.failure(IllegalArgumentException(if (LocaleManager.isArabic()) "ارفع رقم الإصدار فوق ${current.version}؛ لن يطبّق التطبيق إصدارًا مساويًا أو أقدم." else "Raise the version above ${current.version}; the app will not apply an equal or older version."))
        }
        return Result.success(body)
    }

    /**
     * The profile kept before the published one (0192, Gemini 279 #208), as a draft to publish again: its body with the
     * version above [published], and its switch; null when none was kept.
     */
    suspend fun previousProfile(id: String, published: Int): Result<Pair<String, Boolean>?> =
        AdminNetwork.adminRpc("admin_profile_previous", buildJsonObject { put("p_id", id) }).mapCatching { raw ->
            val o = json.parseToJsonElement(raw) as? JsonObject ?: return@mapCatching null
            previousDraft(o, published)
        }

    internal fun previousDraft(o: JsonObject, published: Int): Pair<String, Boolean>? {
        val body = o["body"] as? JsonObject ?: return null
        val next = JsonObject(body + ("version" to JsonPrimitive(published + 1)))
        val pretty = Json { prettyPrint = true }
        return pretty.encodeToString(JsonObject.serializer(), next) to (o.bool("enabled") ?: true)
    }

    suspend fun publishProfile(body: JsonObject, enabled: Boolean): Result<Unit> =
        AdminNetwork.adminRpc("admin_upsert_profile", buildJsonObject { put("p_body", body); put("p_enabled", enabled) }).map { }

    // ---- Parsing

    private fun rows(body: String): List<JsonObject> =
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.takeIf { d -> d % 1.0 == 0.0 && d in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() }?.toInt() }
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
/** A count or an amount past Int (audit 05 N-05: read through int() it became 0). */
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.let {
    it.longOrNull ?: it.doubleOrNull?.takeIf { d -> d % 1.0 == 0.0 && d in Long.MIN_VALUE.toDouble()..Long.MAX_VALUE.toDouble() }?.toLong()
}
internal fun JsonObject.instant(key: String): Instant? = str(key)?.let { raw ->
    runCatching { Instant.parse(raw) }.getOrNull() ?: runCatching { java.time.OffsetDateTime.parse(raw).toInstant() }.getOrNull()
}
