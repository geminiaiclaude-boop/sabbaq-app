package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.payments.Payments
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
 * The administration's side of paying by bank transfer (migration 0029): the requests to review and each country's
 * transfer settings. It lives in the administration app (owner, 2026-11-23), so the drivers' app carries none of it;
 * the driver's side (the offer, sending a reference) stays in [Payments].
 */
object AdminPayments {
    private val json = Json { ignoreUnknownKeys = true }

    data class AdminRequest(
        val id: Long, val driverId: String, val name: String?, val phone: String?, val country: String, val months: Int,
        val amountMinor: Int, val currency: String, val discountPct: Int, val reference: String, val receipt: String?,
        val status: String, val note: String?, val createdAt: String,
    )
    data class CountrySettings(
        val country: String, val currency: String, val enabled: Boolean, val priceMonth: Int, val priceQuarter: Int?, val priceYear: Int?,
        val discountMonth: Int, val discountQuarter: Int, val discountYear: Int, val promoPct: Int, val promoEndsAt: String?,
        val promoMessage: String?, val iban: String?, val cliq: String?, val accountName: String?, val bankName: String?,
        val note: String?, val whatsapp: String?,
    )
    data class Settings(val countries: Map<String, CountrySettings>, val pending: Int)

    /** The server's newest-first limit (admin_payment_requests). */
    const val REQUESTS_CAP = 200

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

    /** A review the server did not apply (admin_review_payment's error), in the administrator's words, never the code. */
    fun reviewErrorText(code: String, ar: Boolean): String = when (code) {
        "already_approved" -> if (ar) "وافق مدير آخر على هذا الطلب من قبل." else "Another administrator already approved this request."
        "already_rejected" -> if (ar) "رفض مدير آخر هذا الطلب من قبل." else "Another administrator already rejected this request."
        "no_request" -> if (ar) "لم يعد الطلب موجودًا؛ ربما حُذف حساب السائق." else "The request no longer exists; the driver's account may have been deleted."
        "bad_review" -> if (ar) "لم يقبل الخادم هذه المراجعة." else "The server did not accept this review."
        "driver_blocked" -> if (ar) "الحساب محظور؛ ارفض الطلب أو ارفع الحظر أولًا." else "The account is blocked; reject the request or lift the block first."
        else -> if (code.startsWith("already_")) (if (ar) "رُوجع هذا الطلب من قبل." else "This request was already reviewed.")
            else (if (ar) "لم تُنفَّذ المراجعة؛ أعد التحميل وحاول مرة أخرى." else "The review was not applied; reload and try again.")
    }

    suspend fun settings(): Result<Settings> = SupabaseClient.adminRpc("admin_payment_settings").mapCatching { parseSettings(it) }

    suspend fun saveSettings(country: String, change: JsonObject): Result<Settings> {
        if (country !in Payments.COUNTRIES) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_set_payment_settings", buildJsonObject { put("p_country", country); put("p", change) })
            .mapCatching { parseSettings(it) }
    }

    fun parseAdminRequests(body: String): List<AdminRequest> =
        // A malformed row is skipped, not the whole list (audit 05 N-02), as every other admin list reads.
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            AdminRequest(it.long("id") ?: 0, it.str("driver_id").orEmpty(), it.str("name"), it.str("phone"), it.str("country") ?: "SA",
                it.int("months") ?: 0, it.int("amount_minor") ?: 0, it.str("currency") ?: "SAR", it.int("discount_pct") ?: 0,
                it.str("reference").orEmpty(), it.str("receipt"), it.str("status") ?: "pending", it.str("note"), it.str("created_at").orEmpty())
        }

    fun parseSettings(body: String): Settings {
        val o = json.parseToJsonElement(body).jsonObject
        val countries = (o["countries"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
            val c = value as? JsonObject ?: return@mapNotNull null
            key to run {
            CountrySettings(key, c.str("currency") ?: (if (key == "JO") "JOD" else "SAR"), c.bool("enabled") == true,
                c.int("price_month") ?: 0, c.int("price_quarter"), c.int("price_year"), c.int("discount_month") ?: 0,
                c.int("discount_quarter") ?: 0, c.int("discount_year") ?: 0, c.int("promo_pct") ?: 0, c.str("promo_ends_at"),
                c.str("promo_message"), c.str("iban"), c.str("cliq"), c.str("account_name"), c.str("bank_name"), c.str("note"), c.str("whatsapp"))
            }
        }.toMap()
        return Settings(countries, o.int("pending") ?: 0)
    }

    private fun JsonObject.prim(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.contentOrNull == null }
    private fun JsonObject.str(key: String) = prim(key)?.contentOrNull
    private fun JsonObject.int(key: String) = prim(key)?.intOrNull
    private fun JsonObject.long(key: String) = prim(key)?.longOrNull
    private fun JsonObject.bool(key: String) = prim(key)?.booleanOrNull
}
