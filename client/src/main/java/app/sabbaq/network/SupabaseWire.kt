package app.sabbaq.network
import app.sabbaq.BuildConfig
import app.sabbaq.network.SupabaseClient.MAX_OFFER_DAYS
import app.sabbaq.network.SupabaseClient.MAX_PRICE_MINOR
import app.sabbaq.network.SupabaseClient.MIN_OFFER_DAYS
import app.sabbaq.network.SupabaseClient.MIN_PRICE_MINOR
import app.sabbaq.network.SupabaseClient.asResponseObject
import app.sabbaq.network.SupabaseClient.instantOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * The server's answers as Sabbaq reads them: the license, the public offer, a failure's own words, and the HTTP
 * result types (audit 03 I-01: out of the 2,300-line client, which keeps the session and the calls).
 */
internal object SupabaseWire {
    internal val json = Json { isLenient = false }

    internal fun parsePublicOffer(body: String): PublicOffer? {
        return try {
        val response = responseObject(body)
        val trialEnabled = response["trial_enabled"]?.jsonPrimitive?.booleanOrNull ?: return null
        val trialDays = response["trial_days"]?.jsonPrimitive?.intOrNull
            ?.takeIf { it in MIN_OFFER_DAYS..MAX_OFFER_DAYS } ?: return null
        val priceMinor = response["price_minor"]?.jsonPrimitive?.intOrNull
            ?.takeIf { it in MIN_PRICE_MINOR..MAX_PRICE_MINOR } ?: return null
        val currency = response["currency"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.uppercase(Locale.ROOT)
            // Both currencies the server allows (commercial_policy: SAR or JOD, in hundredths as Payments): a Jordanian
            // offer was refused here and the screens showed none (audit A4-16, A5-09).
            ?.takeIf { it == "SAR" || it == "JOD" } ?: return null
        val subscriptionDays = response["subscription_days"]?.jsonPrimitive?.intOrNull
            ?.takeIf { it in MIN_OFFER_DAYS..MAX_OFFER_DAYS } ?: return null
        val purchaseContactUrl = response["purchase_contact_url"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.takeIf { it.isNotEmpty() }
        if (purchaseContactUrl != null && !NetworkInputValidator.httpsUrl(purchaseContactUrl)) return null
        // An invalid number is dropped rather than failing the whole offer.
        val adminWhatsapp = response["admin_whatsapp"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.takeIf { Regex("^[1-9][0-9]{7,14}$").matches(it) }
        PublicOffer(
            trialEnabled = trialEnabled,
            trialDays = trialDays,
            priceMinor = priceMinor,
            currency = currency,
            subscriptionDays = subscriptionDays,
            purchaseContactUrl = purchaseContactUrl,
            adminWhatsapp = adminWhatsapp,
        )
    } catch (_: Exception) {
        null
    }
    }

    internal fun parseLicenseStatus(body: String): LicenseStatus? {
        return try {
            val response = responseObject(body)
            val state = response["state"]?.jsonPrimitive?.contentOrNull
                ?.trim()?.lowercase(Locale.ROOT)
                ?.let(LicenseState::fromWire)
                ?: return null
            LicenseStatus(
                state = state,
                serverTime = response.instantOrNull("server_time"),
                validUntil = response.instantOrNull("valid_until"),
                minimumVersionCode = response["min_version_code"]?.jsonPrimitive?.intOrNull,
                trialUntil = response.instantOrNull("trial_until"),
                proUntil = response.instantOrNull("pro_until"),
                trialEligible = response["trial_eligible"]?.jsonPrimitive?.booleanOrNull,
                trialEnabled = response["trial_enabled"]?.jsonPrimitive?.booleanOrNull,
                trialDays = response["trial_days"]?.jsonPrimitive?.intOrNull
                    ?.takeIf { it in MIN_OFFER_DAYS..MAX_OFFER_DAYS },
                confirmedAccepts = response["confirmed_accepts"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.takeIf { it >= 0 },
                periodStart = response.instantOrNull("period_start"),
                planKind = response["plan_kind"]?.jsonPrimitive?.contentOrNull?.takeIf { it in setOf("paid", "trial", "none") },
                planMonths = response["plan_months"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..120 },
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun licenseResponseFailure(status: LicenseStatus): ClientRequestException = when {
        status.minimumVersionCode == null || status.minimumVersionCode < 1 ->
            ClientRequestException("تعذر التحقق من اشتراكك الآن. حاول مجددًا.")
        BuildConfig.VERSION_CODE < status.minimumVersionCode ->
            ClientRequestException("يلزم تحديث التطبيق قبل استخدام الخدمة", failure = ClientFailure.UPDATE_REQUIRED)
        status.serverTime == null || status.validUntil == null ->
            ClientRequestException("تعذر تأكيد مدة اشتراكك الآن. حاول مجددًا.")
        else -> ClientRequestException("الترخيص غير صالح أو انتهت صلاحيته")
    }

    internal fun licenseStateFailure(state: LicenseState): LicenseStateException = when (state) {
        LicenseState.UNREGISTERED -> LicenseStateException(
            state,
            "حساب السائق غير مكتمل؛ أعد تسجيل الدخول أو تواصل مع الإدارة"
        )
        LicenseState.DEVICE_MISMATCH -> LicenseStateException(state, "الحساب مرتبط بجهاز آخر")
        LicenseState.BANNED, LicenseState.REJECTED ->
            LicenseStateException(state, "تم حظر أو رفض الحساب")
        else -> LicenseStateException(state, "اشتراكك غير متاح للاستخدام الآن. راجع صفحة حسابك.")
    }

    internal fun responseObject(body: String): JsonObject {
        val element = try {
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            throw ClientRequestException("تعذر إكمال هذه الخطوة. حاول مجددًا بعد قليل.")
        }
        return element.asResponseObject()
            ?: throw ClientRequestException("تعذر إكمال هذه الخطوة. حاول مجددًا بعد قليل.")
    }

    internal fun httpFailure(operation: String, response: HttpResponse): Result<Nothing> {
        val providerCode = runCatching {
            json.parseToJsonElement(response.body).jsonObject["error_code"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val detail = serverErrorDetail(response.body)
        val message = CustomerErrorMessages.forResponse(response.code, providerCode, detail, operation)
        return Result.failure(ClientRequestException(message, response.code, providerCode, detail))
    }

    internal fun serverErrorDetail(body: String): String? {
        val objectBody = try {
            json.parseToJsonElement(body).jsonObject
        } catch (_: Exception) {
            return null
        }
        val raw = listOf("error_description", "msg", "message", "error", "hint")
            .firstNotNullOfOrNull { field -> objectBody[field]?.jsonPrimitive?.contentOrNull }
            ?: return null
        val sanitized = raw.filter { it.code >= 0x20 && it.code != 0x7f }
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(180)
        return sanitized.takeIf { it.isNotEmpty() }
    }

    internal data class HttpResponse(val code: Int, val body: String, val contentRange: String? = null) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    /** [http] is the server's status (0: no answer, -1: refused on the phone); the rest is what Supabase said. */
    internal class ClientRequestException(
        message: String,
        val http: Int = -1,
        val providerCode: String? = null,
        val detail: String? = null,
        val failure: ClientFailure? = null,
    ) : Exception(message)
}

/**
 * Why a request failed, as a code the screens decide by (Gemini 279 #18: they compared the Arabic sentence, so a reworded
 * message fell silently to the generic text). The message stays for logs and the diagnostic, never for a decision.
 */
internal enum class ClientFailure {
    SESSION_ENDED, NOT_CONFIRMED_HERE, DEVICE_OTHER, BANNED, INCOMPLETE, UPDATE_REQUIRED, CODE_INVALID, RATE_LIMITED,
    ADMIN_ACCOUNT, ACCOUNT_BLOCKED, ACCOUNT_GONE, TRIAL_REFUSED;

    companion object {
        fun of(error: Throwable?): ClientFailure? = when (error) {
            is SupabaseWire.ClientRequestException -> error.failure
            is LicenseStateException -> when (error.state) {
                LicenseState.UNREGISTERED -> INCOMPLETE
                LicenseState.DEVICE_MISMATCH -> DEVICE_OTHER
                LicenseState.BANNED, LicenseState.REJECTED -> BANNED
                else -> null
            }
            else -> null
        }
    }
}
