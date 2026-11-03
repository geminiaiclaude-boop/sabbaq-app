package app.sabbaq.payments

import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Paying by bank transfer, as the reference app does (owner, 2026-11-03, migration 0029): the
 * driver picks a plan, transfers to the administration's IBAN and sends the transfer reference,
 * or asks on WhatsApp; the administration approves or rejects in the app. Every amount is the
 * server's; the phone only shows it.
 */
object Payments {
    private val json = Json { ignoreUnknownKeys = true }
    private val REFERENCE = Regex("^[A-Z0-9-]{3,40}$")

    data class Plan(val months: Int, val amountMinor: Int, val fullMinor: Int, val discountPct: Int)
    data class Request(val id: Long, val months: Int, val amountMinor: Int, val reference: String, val status: String, val note: String?, val createdAt: String)
    data class Offer(
        val enabled: Boolean, val currency: String, val monthMinor: Int, val plans: List<Plan>,
        val promoMessage: String?, val promoEndsAt: String?, val iban: String?, val accountName: String?,
        val bankName: String?, val note: String?, val whatsapp: String?, val requests: List<Request>,
    ) {
        val pending: Request? get() = requests.firstOrNull { it.status == "pending" }
    }

    data class AdminRequest(
        val id: Long, val driverId: String, val name: String?, val phone: String?, val months: Int, val amountMinor: Int,
        val discountPct: Int, val reference: String, val status: String, val note: String?, val createdAt: String,
    )
    data class Settings(
        val transferEnabled: Boolean, val iban: String?, val accountName: String?, val bankName: String?, val note: String?,
        val discountMonth: Int, val discountQuarter: Int, val discountYear: Int, val promoPct: Int, val promoEndsAt: String?,
        val promoMessage: String?, val pending: Int,
    )

    /** The reference as the server keeps it: spaces dropped, upper case; null when it cannot be one. */
    fun cleanReference(raw: String): String? = raw.filterNot(Char::isWhitespace).uppercase().takeIf(REFERENCE::matches)

    /** A Saudi IBAN, SA + 22 characters, as the server checks it. */
    fun cleanIban(raw: String): String? = raw.filterNot(Char::isWhitespace).uppercase().takeIf { Regex("^SA[0-9]{2}[0-9A-Z]{20}$").matches(it) }

    /** 18.75 for 1875 halalas; whole riyals without decimals. */
    fun money(minor: Int): String = if (minor % 100 == 0) (minor / 100).toString() else String.format(java.util.Locale.US, "%d.%02d", minor / 100, minor % 100)

    /** «SA03 8000 0000 …» grouped by four for reading and copying by eye. */
    fun groupedIban(iban: String): String = iban.chunked(4).joinToString(" ")

    suspend fun offer(): Result<Offer> = SupabaseClient.driverRpc("payment_offer").mapCatching { parseOffer(it) }

    /** Ok, or the server's reason: pending_exists, reference_used, bad_reference, transfer_off, too_many, … */
    suspend fun submit(months: Int, reference: String): Result<String?> {
        val ref = cleanReference(reference) ?: return Result.success("bad_reference")
        if (months !in 1..24) return Result.success("bad_months")
        return SupabaseClient.driverRpc("submit_payment_request", buildJsonObject { put("p_months", months); put("p_reference", ref) })
            .mapCatching { body ->
                val o = json.parseToJsonElement(body).jsonObject
                if (o.bool("ok") == true) null else o.str("error") ?: "unknown"
            }
    }

    suspend fun adminRequests(status: String?): Result<List<AdminRequest>> {
        if (status != null && status !in setOf("pending", "approved", "rejected")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_payment_requests", buildJsonObject { put("p_status", status) }).mapCatching { parseAdminRequests(it) }
    }

    suspend fun review(id: Long, approve: Boolean, note: String?): Result<String?> =
        SupabaseClient.adminRpc("admin_review_payment", buildJsonObject {
            put("p_id", id); put("p_approve", approve); put("p_note", note?.trim()?.take(200)?.ifBlank { null })
        }).mapCatching { body ->
            val o = json.parseToJsonElement(body).jsonObject
            if (o.bool("ok") == true) null else o.str("error") ?: "unknown"
        }

    suspend fun settings(): Result<Settings> = SupabaseClient.adminRpc("admin_payment_settings").mapCatching { parseSettings(it) }

    suspend fun saveSettings(change: JsonObject): Result<Settings> =
        SupabaseClient.adminRpc("admin_set_payment_settings", buildJsonObject { put("p", change) }).mapCatching { parseSettings(it) }

    fun parseOffer(body: String): Offer {
        val o = json.parseToJsonElement(body).jsonObject
        return Offer(
            enabled = o.bool("enabled") == true,
            currency = o.str("currency") ?: "SAR",
            monthMinor = o.int("month_minor") ?: 0,
            plans = (o["plans"] as? JsonArray).orEmpty().map { it.jsonObject }.map {
                Plan(it.int("months") ?: 1, it.int("amount_minor") ?: 0, it.int("full_minor") ?: 0, it.int("discount_pct") ?: 0)
            },
            promoMessage = o.str("promo_message"), promoEndsAt = o.str("promo_ends_at"),
            iban = o.str("iban"), accountName = o.str("account_name"), bankName = o.str("bank_name"), note = o.str("note"),
            whatsapp = o.str("whatsapp"),
            requests = (o["requests"] as? JsonArray).orEmpty().map { it.jsonObject }.map {
                Request(it.long("id") ?: 0, it.int("months") ?: 0, it.int("amount_minor") ?: 0, it.str("reference").orEmpty(),
                    it.str("status") ?: "pending", it.str("note"), it.str("created_at").orEmpty())
            },
        )
    }

    fun parseAdminRequests(body: String): List<AdminRequest> =
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().map { it.jsonObject }.map {
            AdminRequest(it.long("id") ?: 0, it.str("driver_id").orEmpty(), it.str("name"), it.str("phone"), it.int("months") ?: 0,
                it.int("amount_minor") ?: 0, it.int("discount_pct") ?: 0, it.str("reference").orEmpty(), it.str("status") ?: "pending",
                it.str("note"), it.str("created_at").orEmpty())
        }

    fun parseSettings(body: String): Settings {
        val o = json.parseToJsonElement(body).jsonObject
        return Settings(o.bool("transfer_enabled") == true, o.str("iban"), o.str("account_name"), o.str("bank_name"), o.str("note"),
            o.int("discount_month") ?: 0, o.int("discount_quarter") ?: 0, o.int("discount_year") ?: 0, o.int("promo_pct") ?: 0,
            o.str("promo_ends_at"), o.str("promo_message"), o.int("pending") ?: 0)
    }

    private fun JsonObject.prim(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.contentOrNull == null }
    private fun JsonObject.str(key: String) = prim(key)?.contentOrNull
    private fun JsonObject.int(key: String) = prim(key)?.intOrNull
    private fun JsonObject.long(key: String) = prim(key)?.longOrNull
    private fun JsonObject.bool(key: String) = prim(key)?.booleanOrNull
}
