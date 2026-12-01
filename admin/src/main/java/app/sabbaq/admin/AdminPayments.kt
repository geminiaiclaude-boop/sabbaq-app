package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.payments.Payments
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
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
        /** The accounts' own note, never shown to the driver (0145, audit 20 §8.3). */
        val internalNote: String? = null,
        /** The warning signs the server counts with the page (0145, §8.2): requests with the same reference or its last six
         *  digits, the driver's refused requests in 30 days, a blocked account, and the same receipt photo elsewhere. */
        val similarRef: Int = 0, val rejected30d: Int = 0, val blocked: Boolean = false, val sameReceipt: Int = 0,
    ) {
        val warned: Boolean get() = similarRef > 0 || rejected30d >= 2 || blocked || sameReceipt > 0
    }
    data class CountrySettings(
        val country: String, val currency: String, val enabled: Boolean, val priceMonth: Int, val priceQuarter: Int?, val priceYear: Int?,
        val discountMonth: Int, val discountQuarter: Int, val discountYear: Int, val promoPct: Int, val promoEndsAt: String?,
        val promoMessage: String?, val iban: String?, val cliq: String?, val accountName: String?, val bankName: String?,
        val note: String?, val whatsapp: String?,
        /** The country's row as the server gave it: what a save expects to still be there (audit 20 H-04). */
        val raw: JsonObject = JsonObject(emptyMap()),
    )
    data class Settings(val countries: Map<String, CountrySettings>, val pending: Int)

    /** The server's newest-first limit (admin_payment_requests). */
    const val REQUESTS_CAP = 200

    /** A page of requests (admin_payment_requests_page, 0138; audit 15 §8.3). */
    data class RequestsPage(val items: List<AdminRequest>, val total: Int, val hasMore: Boolean)
    const val PAGE = 50
    val STATUSES = setOf("pending", "approved", "rejected", "refunded", "cancelled")

    suspend fun requestsPage(status: String?, search: String, offset: Int, country: String? = null): Result<RequestsPage> {
        if ((status != null && status !in STATUSES) || offset < 0 || (country != null && country !in AdminZones.COUNTRIES)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        return AdminNetwork.adminRpc("admin_payment_requests_page", buildJsonObject {
            put("p_status", status); put("p_search", search.trim().take(40).ifBlank { null }); put("p_offset", offset); put("p_limit", PAGE)
            // Sent always, so the five-argument form with the warning signs answers (0145, §8.5).
            put("p_country", country)
        }).mapCatching { body ->
            val o = json.parseToJsonElement(body).jsonObject
            RequestsPage(parseAdminRequests((o["items"] ?: JsonArray(emptyList())).toString()), o.int("total") ?: 0, o.bool("has_more") == true)
        }
    }

    /** Reverses an approved transfer (0138, §8.1): its months taken back, the driver told, the reason audited. */
    suspend fun refund(id: Long, reason: String): Result<String?> {
        if (reason.isBlank()) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_refund_payment", buildJsonObject { put("p_id", id); put("p_reason", reason.trim().take(200)) })
            .mapCatching { body -> val o = json.parseToJsonElement(body).jsonObject; if (o.bool("ok") == true) null else o.str("error") ?: "unknown" }
    }

    /** Revokes every unused code of a batch (0138, §8.1); answers how many. */
    suspend fun revokeBatch(batch: String, reason: String): Result<Int> {
        if (batch.isBlank() || reason.isBlank()) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_revoke_batch", buildJsonObject { put("p_batch", batch.trim()); put("p_reason", reason.trim().take(200)) })
            .mapCatching { body -> json.parseToJsonElement(body).jsonObject.int("revoked") ?: 0 }
    }

    /** The signals of abuse (0138, §8.5): who in each list, and how many. */
    data class FraudLine(val name: String?, val count: Int, val note: String?)
    data class FraudSignals(val referenceRetries: List<FraudLine>, val referralsRefused: List<FraudLine>,
                            val manyFingerprints: List<FraudLine>, val sharedDevices: List<FraudLine>, val refunded: Int)

    suspend fun fraudSignals(days: Int = 30): Result<FraudSignals> =
        AdminNetwork.adminRpc("admin_fraud_signals", buildJsonObject { put("p_days", days) }).mapCatching { parseFraud(it) }

    fun parseFraud(body: String): FraudSignals {
        val o = json.parseToJsonElement(body).jsonObject
        fun list(k: String, note: String? = null) = (o[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            FraudLine(it.str("name") ?: it.str("device"), it.int("n") ?: 1, note?.let { n -> it.str(n) })
        }
        return FraudSignals(list("reference_retries"), list("referrals_refused", "reason"), list("many_fingerprints"),
            list("shared_devices"), o.int("refunded") ?: 0)
    }

    suspend fun adminRequests(status: String?): Result<List<AdminRequest>> {
        if (status != null && status !in setOf("pending", "approved", "rejected")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_payment_requests", buildJsonObject { put("p_status", status) }).mapCatching { parseAdminRequests(it) }
    }

    suspend fun review(id: Long, approve: Boolean, note: String?, internalNote: String? = null): Result<String?> =
        AdminNetwork.adminRpc("admin_review_payment", buildJsonObject {
            put("p_id", id); put("p_approve", approve); put("p_note", note?.trim()?.take(200)?.ifBlank { null })
            // The accounts' note goes only when written, so the three-argument form stays the one most reviews call.
            internalNote?.trim()?.take(500)?.ifBlank { null }?.let { put("p_internal_note", it) }
        }).mapCatching { body ->
            val o = json.parseToJsonElement(body).jsonObject
            if (o.bool("ok") == true) null else o.str("error") ?: "unknown"
        }

    /** The approved transfers of today, yesterday and the last 7 days per currency, to match the bank statement (§8.4). */
    data class Reconcile(val currency: String, val today: Long, val yesterday: Long, val week: Long, val todayCount: Int, val weekCount: Int)

    suspend fun reconcile(): Result<List<Reconcile>> = AdminNetwork.adminRpc("admin_payments_reconcile").mapCatching { parseReconcile(it) }

    fun parseReconcile(body: String): List<Reconcile> =
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            Reconcile(it.str("currency") ?: "SAR", it.long("today") ?: 0, it.long("yesterday") ?: 0, it.long("week") ?: 0,
                it.int("today_count") ?: 0, it.int("week_count") ?: 0)
        }

    /** A review the server did not apply (admin_review_payment's error), in the administrator's words, never the code. */
    fun reviewErrorText(code: String, ar: Boolean): String = when (code) {
        "already_approved" -> if (ar) "وافق مدير آخر على هذا الطلب من قبل." else "Another administrator already approved this request."
        "already_rejected" -> if (ar) "رفض مدير آخر هذا الطلب من قبل." else "Another administrator already rejected this request."
        "no_request" -> if (ar) "لم يعد الطلب موجودًا؛ ربما حُذف حساب السائق." else "The request no longer exists; the driver's account may have been deleted."
        "bad_review" -> if (ar) "لم يقبل الخادم هذه المراجعة." else "The server did not accept this review."
        "driver_blocked" -> if (ar) "الحساب محظور؛ ارفض الطلب أو ارفع الحظر أولًا." else "The account is blocked; reject the request or lift the block first."
        "not_approved" -> if (ar) "يُسترد التحويل المقبول فقط؛ أعد التحميل." else "Only an approved transfer is reversed; reload."
        "already_refunded" -> if (ar) "استُرد هذا التحويل من قبل." else "This transfer was already reversed."
        "already_cancelled" -> if (ar) "ألغى السائق هذا الطلب." else "The driver cancelled this request."
        else -> if (code.startsWith("already_")) (if (ar) "رُوجع هذا الطلب من قبل." else "This request was already reviewed.")
            else (if (ar) "لم تُنفَّذ المراجعة؛ أعد التحميل وحاول مرة أخرى." else "The review was not applied; reload and try again.")
    }

    suspend fun settings(): Result<Settings> = AdminNetwork.adminRpc("admin_payment_settings").mapCatching { parseSettings(it) }

    /**
     * Saves one country's transfer settings over [expected], the row as it was loaded: refused «stale_version» when
     * another administrator saved it meanwhile, instead of writing over it unseen (audit 20 H-04).
     */
    suspend fun saveSettings(country: String, change: JsonObject, expected: JsonObject): Result<Settings> {
        if (country !in AdminZones.COUNTRIES) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return AdminNetwork.adminRpc("admin_set_payment_settings", buildJsonObject { put("p_country", country); put("p", change); put("p_expected", expected) })
            .mapCatching { body ->
                val o = json.parseToJsonElement(body).jsonObject
                // A refusal is said by its code (stale_version), never read as an empty list of settings.
                if (o["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == false) throw FeatureException(FeatureFailure.REJECTED, o.str("error"))
                parseSettings(body)
            }
    }

    /** The settings [change] alters against the loaded row, by their keys (for the confirmation). */
    fun changedKeys(change: JsonObject, loaded: JsonObject): List<String> =
        change.keys.filter { k -> k != "promo_days" && change[k].toString() != (loaded[k] ?: kotlinx.serialization.json.JsonNull).toString() }

    fun parseAdminRequests(body: String): List<AdminRequest> =
        // A malformed row is skipped, not the whole list (audit 05 N-02), as every other admin list reads.
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            AdminRequest(it.long("id") ?: 0, it.str("driver_id").orEmpty(), it.str("name"), it.str("phone"), it.str("country") ?: "SA",
                it.int("months") ?: 0, it.int("amount_minor") ?: 0, it.str("currency") ?: "SAR", it.int("discount_pct") ?: 0,
                it.str("reference").orEmpty(), it.str("receipt"), it.str("status") ?: "pending", it.str("note"), it.str("created_at").orEmpty(),
                it.str("internal_note"), it.int("similar_ref") ?: 0, it.int("driver_rejected_30d") ?: 0, it.bool("driver_blocked") == true,
                it.int("same_receipt") ?: 0)
        }

    fun parseSettings(body: String): Settings {
        val o = json.parseToJsonElement(body).jsonObject
        val countries = (o["countries"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
            val c = value as? JsonObject ?: return@mapNotNull null
            key to run {
            CountrySettings(key, c.str("currency") ?: (if (key == "JO") "JOD" else "SAR"), c.bool("enabled") == true,
                c.int("price_month") ?: 0, c.int("price_quarter"), c.int("price_year"), c.int("discount_month") ?: 0,
                c.int("discount_quarter") ?: 0, c.int("discount_year") ?: 0, c.int("promo_pct") ?: 0, c.str("promo_ends_at"),
                c.str("promo_message"), c.str("iban"), c.str("cliq"), c.str("account_name"), c.str("bank_name"), c.str("note"), c.str("whatsapp"), c)
            }
        }.toMap()
        return Settings(countries, o.int("pending") ?: 0)
    }

    // The transfer settings' inputs, typed by the administration only (audit 23 A-11: they were the drivers' app's).
    /** A Saudi IBAN is SA + 22, a Jordanian one JO + 28, as the server checks them. */
    fun cleanIban(country: String, raw: String): String? {
        val iban = raw.filterNot(Char::isWhitespace).uppercase(Locale.ROOT)
        val rule = if (country == "JO") Regex("^JO[0-9]{2}[A-Z]{4}[0-9A-Z]{22}$") else Regex("^SA[0-9]{2}[0-9A-Z]{20}$")
        // The check digits too (ISO 13616, mod 97 = 1), as the server's private.iban_ok: one mistyped digit no
        // longer passes (audit A4-14).
        return iban.takeIf { rule.matches(it) && AdminInputs.ibanChecksumOk(it) }
    }

    fun cleanCliq(raw: String): String? = raw.trim().takeIf { Regex("^[A-Za-z0-9._-]{3,40}$").matches(it) }

    /** «12.50» or «12» typed by the administration, in hundredths; null when it is not an amount. */
    fun parseMoney(text: String): Int? {
        // Arabic-Indic and Persian digits and the Arabic decimal mark, as an Arabic keyboard types them (audit 20 M-02).
        val t = text.trim().map { c ->
            when (c) {
                in '٠'..'٩' -> '0' + (c - '٠')
                in '۰'..'۹' -> '0' + (c - '۰')
                '٫' -> '.'
                else -> c
            }
        }.joinToString("")
        if (!Regex("^[0-9]{1,7}([.][0-9]{1,2})?$").matches(t)) return null
        val parts = t.split('.')
        return parts[0].toInt() * 100 + (parts.getOrNull(1)?.padEnd(2, '0')?.toInt() ?: 0)
    }


    // The module's readers (AdminRepository.kt): one meaning of an empty or absent field everywhere (audit 20 N-04).
}
