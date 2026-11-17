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
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale

/**
 * Paying by bank transfer, as the reference app does (owner, 2026-11-03, migration 0029): the
 * driver's country (Saudi Arabia or Jordan) has its plans, discounts, promo, IBAN or CliQ alias
 * and WhatsApp; the driver sends the transfer reference with an optional receipt photo, or asks on
 * WhatsApp; the administration approves or rejects in the app. Every amount is the server's; the
 * phone only shows it. Amounts are in hundredths of the currency.
 */
/**
 * The receipt photo uploaded once: a retry after a refused or failed request sends the file already stored, not another
 * copy. Every retry uploaded the photo again under a new name, leaving copies of a bank receipt nothing removes.
 */
class ReceiptOnce {
    private var photo: ByteArray? = null
    private var path: String? = null

    suspend fun path(bytes: ByteArray, upload: suspend (ByteArray) -> Result<String>): Result<String> {
        val stored = path
        if (bytes === photo && stored != null) return Result.success(stored)
        return upload(bytes).onSuccess { photo = bytes; path = it }
    }
}

object Payments {
    private val json = Json { ignoreUnknownKeys = true }
    private val REFERENCE = Regex("^[A-Z0-9-]{3,40}$")
    private val WHATSAPP = Regex("^[1-9][0-9]{7,14}$")
    val COUNTRIES = listOf("SA", "JO")

    data class Plan(val months: Int, val amountMinor: Int, val fullMinor: Int, val discountPct: Int)
    data class Request(
        val id: Long, val months: Int, val amountMinor: Int, val currency: String, val reference: String,
        val status: String, val note: String?, val createdAt: String, val reviewedAt: String?,
    )
    data class Offer(
        val country: String, val enabled: Boolean, val currency: String, val monthMinor: Int, val plans: List<Plan>,
        val promoPct: Int, val promoMessage: String?, val promoEndsAt: Instant?,
        val iban: String?, val cliq: String?, val accountName: String?, val bankName: String?, val note: String?,
        val whatsapp: String?, val requests: List<Request>,
    ) {
        val pending: Request? get() = requests.firstOrNull { it.status == "pending" }
        /** The newest decision, shown until the driver sends another request. */
        val lastDecision: Request? get() = requests.firstOrNull()?.takeIf { it.status != "pending" }
        val validWhatsapp: String? get() = whatsapp?.takeIf(WHATSAPP::matches)

        /**
         * The server's price for [months]: a listed plan's own, else the month price x months less the
         * discount of the largest plan it reaches, exactly as private.plan_amount computes it.
         */
        fun amountFor(months: Int): Int? {
            if (months !in 1..24) return null
            plans.firstOrNull { it.months == months }?.let { return it.amountMinor }
            val pct = discountFor(months)
            return maxOf(1, Math.round(monthMinor.toDouble() * months * (100 - pct) / 100).toInt())
        }

        fun fullFor(months: Int): Int? = if (months !in 1..24) null else plans.firstOrNull { it.months == months }?.fullMinor ?: (monthMinor * months)
        fun discountFor(months: Int): Int = plans.filter { it.months <= months }.maxByOrNull { it.months }?.discountPct ?: 0
    }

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

    /** The reference as the server keeps it: spaces dropped, upper case; null when it cannot be one. */
    fun cleanReference(raw: String): String? = raw.filterNot(Char::isWhitespace).uppercase(Locale.ROOT).takeIf(REFERENCE::matches)

    /** A Saudi IBAN is SA + 22, a Jordanian one JO + 28, as the server checks them. */
    fun cleanIban(country: String, raw: String): String? {
        val iban = raw.filterNot(Char::isWhitespace).uppercase(Locale.ROOT)
        val rule = if (country == "JO") Regex("^JO[0-9]{2}[A-Z]{4}[0-9A-Z]{22}$") else Regex("^SA[0-9]{2}[0-9A-Z]{20}$")
        return iban.takeIf(rule::matches)
    }

    fun cleanCliq(raw: String): String? = raw.trim().takeIf { Regex("^[A-Za-z0-9._-]{3,40}$").matches(it) }

    /** 18.75 for 1875; whole amounts without decimals. Latin digits whatever the phone's language. */
    fun money(minor: Int): String = if (minor % 100 == 0) (minor / 100).toString() else String.format(Locale.US, "%d.%02d", minor / 100, minor % 100)

    /** «12.50» or «12» typed by the administration, in hundredths; null when it is not an amount. */
    fun parseMoney(text: String): Int? {
        val t = text.trim()
        if (!Regex("^[0-9]{1,7}([.][0-9]{1,2})?$").matches(t)) return null
        val parts = t.split('.')
        return parts[0].toInt() * 100 + (parts.getOrNull(1)?.padEnd(2, '0')?.toInt() ?: 0)
    }

    /** «SA03 8000 0000 …» grouped by four for reading and copying by eye. */
    fun groupedIban(iban: String): String = iban.chunked(4).joinToString(" ")

    suspend fun offer(): Result<Offer> = SupabaseClient.driverRpc("payment_offer").mapCatching { parseOffer(it) }

    /** Null when sent, else the server's reason: pending_exists, reference_used, bad_reference, transfer_off, too_many, … */
    suspend fun submit(months: Int, reference: String, receiptPath: String?): Result<String?> {
        val ref = cleanReference(reference) ?: return Result.success("bad_reference")
        if (months !in 1..24) return Result.success("bad_months")
        return SupabaseClient.driverRpc("submit_payment_request", buildJsonObject {
            put("p_months", months); put("p_reference", ref); put("p_receipt_path", receiptPath)
        }).mapCatching { body ->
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

    /** A review the server did not apply (admin_review_payment's error), in the administrator's words, never the code. */
    fun reviewErrorText(code: String, ar: Boolean): String = when (code) {
        "already_approved" -> if (ar) "وافق مدير آخر على هذا الطلب من قبل." else "Another administrator already approved this request."
        "already_rejected" -> if (ar) "رفض مدير آخر هذا الطلب من قبل." else "Another administrator already rejected this request."
        "no_request" -> if (ar) "لم يعد الطلب موجودًا؛ ربما حُذف حساب السائق." else "The request no longer exists; the driver's account may have been deleted."
        "bad_review" -> if (ar) "لم يقبل الخادم هذه المراجعة." else "The server did not accept this review."
        else -> if (code.startsWith("already_")) (if (ar) "رُوجع هذا الطلب من قبل." else "This request was already reviewed.")
            else (if (ar) "لم تُنفَّذ المراجعة؛ أعد التحميل وحاول مرة أخرى." else "The review was not applied; reload and try again.")
    }

    suspend fun settings(): Result<Settings> = SupabaseClient.adminRpc("admin_payment_settings").mapCatching { parseSettings(it) }

    suspend fun saveSettings(country: String, change: JsonObject): Result<Settings> {
        if (country !in COUNTRIES) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.adminRpc("admin_set_payment_settings", buildJsonObject { put("p_country", country); put("p", change) })
            .mapCatching { parseSettings(it) }
    }

    fun parseOffer(body: String): Offer {
        val o = json.parseToJsonElement(body).jsonObject
        return Offer(
            country = o.str("country") ?: "SA",
            enabled = o.bool("enabled") == true,
            currency = o.str("currency") ?: "SAR",
            monthMinor = o.int("month_minor") ?: 0,
            plans = (o["plans"] as? JsonArray).orEmpty().map { it.jsonObject }.map {
                Plan(it.int("months") ?: 1, it.int("amount_minor") ?: 0, it.int("full_minor") ?: 0, it.int("discount_pct") ?: 0)
            },
            promoPct = o.int("promo_pct") ?: 0,
            promoMessage = o.str("promo_message"),
            promoEndsAt = o.str("promo_ends_at")?.let(::instant),
            iban = o.str("iban"), cliq = o.str("cliq"), accountName = o.str("account_name"), bankName = o.str("bank_name"),
            note = o.str("note"), whatsapp = o.str("whatsapp"),
            requests = (o["requests"] as? JsonArray).orEmpty().map { it.jsonObject }.map {
                Request(it.long("id") ?: 0, it.int("months") ?: 0, it.int("amount_minor") ?: 0, it.str("currency") ?: "SAR",
                    it.str("reference").orEmpty(), it.str("status") ?: "pending", it.str("note"), it.str("created_at").orEmpty(), it.str("reviewed_at"))
            },
        )
    }

    fun parseAdminRequests(body: String): List<AdminRequest> =
        (json.parseToJsonElement(body) as? JsonArray).orEmpty().map { it.jsonObject }.map {
            AdminRequest(it.long("id") ?: 0, it.str("driver_id").orEmpty(), it.str("name"), it.str("phone"), it.str("country") ?: "SA",
                it.int("months") ?: 0, it.int("amount_minor") ?: 0, it.str("currency") ?: "SAR", it.int("discount_pct") ?: 0,
                it.str("reference").orEmpty(), it.str("receipt"), it.str("status") ?: "pending", it.str("note"), it.str("created_at").orEmpty())
        }

    fun parseSettings(body: String): Settings {
        val o = json.parseToJsonElement(body).jsonObject
        val countries = (o["countries"] as? JsonObject).orEmpty().mapValues { (key, value) ->
            val c = value.jsonObject
            CountrySettings(key, c.str("currency") ?: (if (key == "JO") "JOD" else "SAR"), c.bool("enabled") == true,
                c.int("price_month") ?: 0, c.int("price_quarter"), c.int("price_year"), c.int("discount_month") ?: 0,
                c.int("discount_quarter") ?: 0, c.int("discount_year") ?: 0, c.int("promo_pct") ?: 0, c.str("promo_ends_at"),
                c.str("promo_message"), c.str("iban"), c.str("cliq"), c.str("account_name"), c.str("bank_name"), c.str("note"), c.str("whatsapp"))
        }
        return Settings(countries, o.int("pending") ?: 0)
    }

    /** A Postgres timestamptz as JSON («2026-11-03T10:00:00.123+00:00»); null when it is not one. */
    fun instant(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(text) }.getOrNull()

    private fun JsonObject.prim(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.contentOrNull == null }
    private fun JsonObject.str(key: String) = prim(key)?.contentOrNull
    private fun JsonObject.int(key: String) = prim(key)?.intOrNull
    private fun JsonObject.long(key: String) = prim(key)?.longOrNull
    private fun JsonObject.bool(key: String) = prim(key)?.booleanOrNull
}
