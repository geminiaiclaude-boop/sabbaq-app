package app.sabbaq.payments

import kotlinx.coroutines.sync.withLock
import app.sabbaq.network.SupabaseClient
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
 * A stored photo no request uses yet is deleted when the driver picks another one ([path] with [delete]) or leaves
 * the card without sending it ([abandon]); once a request carries it ([committed]) it is the request's and stays.
 */
class ReceiptOnce {
    @Volatile private var photo: ByteArray? = null
    @Volatile private var path: String? = null
    // Two taps on «send» at once uploaded the photo twice and the first copy stayed (audit A4-13): one at a time.
    private val mutex = kotlinx.coroutines.sync.Mutex()
    // Raised by [abandon]: an upload asked for before it (waiting for the lock, or on its way) removes what it stored
    // (audit 03 M-04: it got the lock after the abandon and left the photo in the bucket).
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    // The abandoning card's own delete, for an upload already on its way that was asked without one.
    @Volatile private var abandonDelete: (suspend (String) -> Unit)? = null

    suspend fun path(bytes: ByteArray, upload: suspend (ByteArray) -> Result<String>): Result<String> = path(bytes, upload, null)

    suspend fun path(
        bytes: ByteArray,
        upload: suspend (ByteArray) -> Result<String>,
        delete: (suspend (String) -> Unit)?,
    ): Result<String> {
        val asked = generation.get()
        return mutex.withLock { pathLocked(bytes, upload, delete, asked) }
    }

    private suspend fun pathLocked(
        bytes: ByteArray,
        upload: suspend (ByteArray) -> Result<String>,
        delete: (suspend (String) -> Unit)?,
        asked: Int,
    ): Result<String> {
        if (generation.get() != asked) return Result.failure(IllegalStateException("abandoned"))
        val stored = path
        // The same photo by its content, not only the same array (a recompressed copy of one picture is the same).
        if (stored != null && photo?.let { it === bytes || it.contentEquals(bytes) } == true) return Result.success(stored)
        val result = upload(bytes)
        val uploaded = result.getOrNull() ?: return result
        // Abandoned while it uploaded: what it stored is no request's photo, and goes now.
        if (generation.get() != asked) {
            (delete ?: abandonDelete)?.let { d -> runCatching { d(uploaded) } }
            return Result.failure(IllegalStateException("abandoned"))
        }
        // The replaced photo was never part of a request: nothing would ever remove it otherwise.
        if (stored != null && delete != null) runCatching { delete(stored) }
        photo = bytes; path = uploaded
        return result
    }

    /** A request was accepted with the stored photo: it belongs to that request now and is never deleted here. */
    fun committed() { photo = null; path = null }

    /** The card closes (or the photo is removed) with a stored photo no request uses: delete it. */
    suspend fun abandon(delete: suspend (String) -> Unit) {
        // After an upload still on its way (audit 03 M-04): read before it ended, the path was null, and the photo the
        // upload then stored stayed in the bucket with nothing to remove it.
        abandonDelete = delete
        generation.incrementAndGet()
        val stored = mutex.withLock { path?.also { photo = null; path = null } } ?: return
        runCatching { delete(stored) }
    }
}

object Payments {
    private val json = Json { ignoreUnknownKeys = true }
    private val REFERENCE = Regex("^[A-Z0-9-]{3,40}$")
    private val WHATSAPP = Regex("^[1-9][0-9]{7,14}$")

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
            // No month price: no amount to show, not 0.01 (audit 03 I-03).
            if (monthMinor <= 0) return null
            val pct = discountFor(months)
            return maxOf(1, Math.round(monthMinor.toDouble() * months * (100 - pct) / 100).toInt())
        }

        fun fullFor(months: Int): Int? = if (months !in 1..24) null else plans.firstOrNull { it.months == months }?.fullMinor
            ?: (monthMinor * months).takeIf { monthMinor > 0 }
        fun discountFor(months: Int): Int = plans.filter { it.months <= months }.maxByOrNull { it.months }?.discountPct ?: 0
    }

    /** The reference as the server keeps it: spaces dropped, upper case; null when it cannot be one. */
    fun cleanReference(raw: String): String? = raw.filterNot(Char::isWhitespace).uppercase(Locale.ROOT).takeIf(REFERENCE::matches)

    /** 18.75 for 1875; whole amounts without decimals. Latin digits whatever the phone's language. */
    /** The same writing for a total past Int (audit 05 N-05: revenue was cut at 21 474 836.47). */
    fun money(minor: Long): String {
        val sign = if (minor < 0) "-" else ""
        val m = kotlin.math.abs(minor)
        return sign + if (m % 100 == 0L) (m / 100).toString() else String.format(Locale.US, "%d.%02d", m / 100, m % 100)
    }

    fun money(minor: Int): String {
        // The sign once, in front: «-1.-50» was written for -150 (audit A4-14).
        val sign = if (minor < 0) "-" else ""
        val m = kotlin.math.abs(minor.toLong())
        return sign + if (m % 100 == 0L) (m / 100).toString() else String.format(Locale.US, "%d.%02d", m / 100, m % 100)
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

    fun parseOffer(body: String): Offer {
        val o = json.parseToJsonElement(body).jsonObject
        return Offer(
            country = o.str("country") ?: "SA",
            enabled = o.bool("enabled") == true,
            currency = o.str("currency") ?: "SAR",
            monthMinor = o.int("month_minor") ?: 0,
            plans = (o["plans"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
                Plan(it.int("months") ?: 1, it.int("amount_minor") ?: 0, it.int("full_minor") ?: 0, it.int("discount_pct") ?: 0)
            },
            promoPct = o.int("promo_pct") ?: 0,
            promoMessage = o.str("promo_message"),
            promoEndsAt = o.str("promo_ends_at")?.let(::instant),
            iban = o.str("iban"), cliq = o.str("cliq"), accountName = o.str("account_name"), bankName = o.str("bank_name"),
            note = o.str("note"), whatsapp = o.str("whatsapp"),
            requests = (o["requests"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
                Request(it.long("id") ?: 0, it.int("months") ?: 0, it.int("amount_minor") ?: 0, it.str("currency") ?: "SAR",
                    it.str("reference").orEmpty(), it.str("status") ?: "pending", it.str("note"), it.str("created_at").orEmpty(), it.str("reviewed_at"))
            },
        )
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
