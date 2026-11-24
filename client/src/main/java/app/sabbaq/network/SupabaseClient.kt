package app.sabbaq.network

import app.sabbaq.LocaleManager

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import app.sabbaq.BuildConfig
import app.sabbaq.core.OfferTelemetryContract
import app.sabbaq.core.OfferTelemetryEvent
import app.sabbaq.core.TelemetryUploadPolicy
import app.sabbaq.support.SupportConversation
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** العرض العام الوحيد القادم من الخادم؛ السعر بالهللات ولا يُعامل كدفعة محلية. */
data class PublicOffer(
    val trialEnabled: Boolean,
    val trialDays: Int,
    val priceMinor: Int,
    val currency: String,
    val subscriptionDays: Int,
    val purchaseContactUrl: String? = null,
    /** wa.me digits of the administration's WhatsApp, set from the admin panel. */
    val adminWhatsapp: String? = null,
)

/** لقطة قراءة فقط من آخر `license_status` ناجح للجلسة الذاكرية الحالية. */
data class SubscriptionSnapshot(
    val state: LicenseState,
    val serverTime: Instant?,
    val validUntil: Instant?,
    val trialUntil: Instant?,
    val proUntil: Instant?,
    val trialEligible: Boolean?,
    val trialEnabled: Boolean?,
    val trialDays: Int?,
    /** Confirmed accepts the server counted for the account; null when the server does not send it. */
    val confirmedAccepts: Long? = null,
)

/**
 * عميل API عديم الحالة الدائمة: لا تُخزَّن رموز الوصول أو معرّفات الأجهزة على القرص.
 * كل عملية حساسة تلتقط لقطة متسقة من الجلسة كي لا تستخدم بيانات جلسة سبقتها عملية دخول أخرى.
 */
object SupabaseClient {
    private const val MAX_RESPONSE_BYTES = 256 * 1024
    private const val ADMIN_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_TOKEN_LENGTH = 8 * 1024
    private const val MAX_ANON_KEY_LENGTH = 8 * 1024
    private const val MAX_EMAIL_LENGTH = 254
    private const val MAX_NAME_LENGTH = 160
    private const val ACCOUNT_DELETION_CONFIRMATION = "DELETE"
    private const val MAX_PHONE_LENGTH = 64
    private const val MAX_CODE_LENGTH = 128
    private const val MIN_OFFER_DAYS = 1
    private const val MAX_OFFER_DAYS = 365
    // حد عرض دفاعي مطابق لسياسة الخادم: لا يقبل العميل قيمة سالبة/صفرية أو غير معقولة.
    private const val MIN_PRICE_MINOR = 1
    private const val MAX_PRICE_MINOR = 100_000_000

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        // إعادة محاولة POST بعد انقطاع الاتصال قد تكرر التسجيل أو استبدال كود التفعيل.
        .retryOnConnectionFailure(false)
        // لا تُمرَّر ترويسة Authorization إلى عنوان إعادة توجيه غير متوقع.
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val json = Json { isLenient = false }
    private val sessions = AuthSessionStore(MonotonicClock { SystemClock.elapsedRealtime() })

    // Session renewal. Supabase access tokens live about an hour; without renewal monitoring
    // stopped itself an hour after sign-in. The refresh token rotates on every renewal.
    @Volatile private var refreshToken: String? = null
    @Volatile private var accessIssuedAt: Long = 0L
    @Volatile private var appContext: Context? = null
    private val renewLock = kotlinx.coroutines.sync.Mutex()
    private const val RENEW_AFTER_MILLIS = 40L * 60L * 1000L

    // Every vault write goes through here: the newest refresh token is always the last one written, and a failed
    // write is retried on the next tick instead of leaving a consumed token for the next process to be refused with.
    private val vault = VaultWriter(
        store = { token, device -> appContext?.let { SessionVault.save(it, token, device) } ?: true },
        wipe = { appContext?.let(SessionVault::clear) },
    )

    /**
     * Before any authenticated call: retries a vault write that failed, then renews an access token that is about to
     * age out. Every RPC passes here, so a session is never left to expire into a 401 by a screen nobody renews for.
     */
    private suspend fun renewIfDue() {
        if (vault.dirty) withContext(Dispatchers.IO) { vault.retry { refreshToken } }
        if (refreshToken != null && SystemClock.elapsedRealtime() - accessIssuedAt > RENEW_AFTER_MILLIS) renewAccessToken()
    }

    /** Called once from Application so the client can keep the session across process restarts. */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * توافق مؤقت مع مستهلكي الواجهة الحاليين. القيمة تُقرأ من الذاكرة ولا يمكن تعديلها
     * من خارج العميل؛ يجب أن تهاجر الواجهة إلى [hasRedeemableSession] بدلًا من قراءة الرمز.
     */
    @Deprecated("استخدم hasRedeemableSession() ولا تمرر رموز الجلسة بين المكونات")
    val currentToken: String
        get() = sessions.snapshot()?.token.orEmpty()

    /** معرّف الجهاز المقترن بالجلسة الذاكرية فقط، وليس معرّفًا محفوظًا. */
    @Deprecated("استخدم hasRedeemableSession()")
    val currentDeviceId: String
        get() = sessions.snapshot()?.deviceId.orEmpty()

    fun hasRedeemableSession(): Boolean = sessions.snapshot()?.deviceId != null

    /** True when the last license answer named a minimum version newer than this build. */
    @Volatile var appUpdateRequired: Boolean = false
        private set

    /** The minimum version the last licence answer required when above this build, else 0 (the inbox names it). */
    @Volatile var appMinimumVersionCode: Int = 0
        private set

    /**
     * A stable, non-reversible key for the signed-in account (SHA-256 of the token's `sub`), so
     * device-local data such as the notification inbox is never shown to another account. Read
     * locally from the current token; null without a session.
     */
    fun accountKey(): String? {
        val token = sessions.snapshot()?.token ?: return null
        val payload = token.split('.').getOrNull(1) ?: return null
        val subject = runCatching {
            val claims = json.parseToJsonElement(String(java.util.Base64.getUrlDecoder().decode(payload.padEnd((payload.length + 3) / 4 * 4, '=')), Charsets.UTF_8))
            (claims as? JsonObject)?.get("sub")?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return java.security.MessageDigest.getInstance("SHA-256").digest(subject.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
    }

    /** فحص محلي فقط؛ لا ينفّذ اتصالًا من مسار أحداث إمكانية الوصول. */
    fun hasValidLicense(): Boolean = sessions.hasValidLicense()

    /** Uploads only the bounded metadata contract; requires the existing authenticated session. */
    suspend fun uploadOfferTelemetry(events: List<OfferTelemetryEvent>): TelemetryUploadPolicy.Outcome {
        // Only KeeperService renews the access token; with monitoring off it would expire after
        // an hour and telemetry about exactly that state could never be uploaded.
        renewIfDue()
        sessions.snapshot() ?: return TelemetryUploadPolicy.Outcome.NO_SESSION
        if (events.isEmpty() || events.size > OfferTelemetryContract.MAX_BATCH_EVENTS) return TelemetryUploadPolicy.Outcome.INVALID_BATCH
        val payload = json.encodeToString(events)
        if (payload.toByteArray().size > 200_000) return TelemetryUploadPolicy.Outcome.INVALID_BATCH
        val body = buildJsonObject { put("p_events", json.parseToJsonElement(payload)) }.toString()
        // featureCall renews the token once on a 401 and sends the batch again, so an expired token costs no round.
        val result = featureCall({ token ->
            authenticatedRequest(endpoint("rest/v1/rpc/ingest_offer_telemetry"), token, body.toRequestBody(jsonMediaType))
        }) { response ->
            Result.success(when {
                response.isSuccessful -> TelemetryUploadPolicy.Outcome.ACCEPTED
                // 400/422: the server's contract refused the payload; retrying unchanged cannot help.
                response.code == 400 || response.code == 422 -> TelemetryUploadPolicy.Outcome.INVALID_BATCH
                response.code == 401 || response.code == 403 -> TelemetryUploadPolicy.Outcome.NO_SESSION
                else -> TelemetryUploadPolicy.Outcome.TRANSIENT_FAILURE
            })
        }
        return result.getOrElse { error ->
            if (featureFailureOf(error) == FeatureFailure.SESSION) TelemetryUploadPolicy.Outcome.NO_SESSION
            else TelemetryUploadPolicy.Outcome.TRANSIENT_FAILURE
        }
    }

    /**
     * Enabled ride-app profiles published by the administration (RLS: authenticated, enabled
     * only). Returned as a `{"profiles":[...]}` bundle for [app.sabbaq.core.Profiles.decode], which
     * drops anything unusable, so a bad row can never disable bundled parsing.
     */
    suspend fun fetchRideProfiles(): Result<String> {
        // On featureCall: renewed before the token ages out and once on a 401, like every other background read.
        val url = endpoint("rest/v1/ride_profiles").newBuilder()
            .addQueryParameter("select", "body")
            .addQueryParameter("enabled", "eq.true")
            .build()
        return featureCall({ token -> requestBuilder(url).header("Authorization", "Bearer $token").get().build() }) { response ->
            if (!response.isSuccessful) return@featureCall Result.failure(FeatureException.fromStatus(response.code))
            val rows = runCatching { json.parseToJsonElement(response.body) as? JsonArray }.getOrNull()
                ?: return@featureCall Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
            val bodies = JsonArray(rows.mapNotNull { (it as? JsonObject)?.get("body") as? JsonObject })
            Result.success(buildJsonObject { put("profiles", bodies) }.toString())
        }
    }

    /** The signed-in driver's notifications (own and broadcasts) as the raw `my_notifications` array. */
    suspend fun fetchNotifications(): Result<String> = supportCall("rpc/my_notifications", buildJsonObject { put("p_limit", 50) }) { response ->
        if (response.isSuccessful) Result.success(response.body) else Result.failure(FeatureException.fromStatus(response.code))
    }

    /** Sends read receipts; ids the server does not show to this driver are ignored there. */
    suspend fun markNotificationsRead(ids: Collection<String>): Result<Unit> {
        if (ids.isEmpty()) return Result.success(Unit)
        // Renewed before and once again on a 401, as every account call (audit A4-12: an hour-old token failed here).
        val body = buildJsonObject { put("p_ids", JsonArray(ids.take(200).map { JsonPrimitive(it) })) }.toString()
        return featureCall({ token -> authenticatedRequest(endpoint("rest/v1/rpc/mark_notifications_read"), token, body.toRequestBody(jsonMediaType)) }) { response ->
            if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code))
        }
    }

    /** Saves this phone's instant-notification token for the signed-in driver (`register_push_token`, 0026). */
    suspend fun registerPushToken(token: String): Result<Unit> {
        val body = buildJsonObject { put("p_token", token) }.toString()
        return featureCall({ session -> authenticatedRequest(endpoint("rest/v1/rpc/register_push_token"), session, body.toRequestBody(jsonMediaType)) }) { response ->
            if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code))
        }
    }

    /** The signed-in driver's support conversation (`support_my_thread`); reading it clears the reply badge. */
    suspend fun fetchSupportThread(): Result<String> = supportCall("rpc/support_my_thread", buildJsonObject { put("p_limit", 100) }) { response ->
        if (response.isSuccessful) Result.success(response.body) else Result.failure(FeatureException.fromStatus(response.code))
    }

    /** Unread administration replies, for the top-bar badge; marks nothing read. */
    suspend fun fetchSupportUnread(): Result<Int> = supportCall("rpc/support_unread", buildJsonObject { }) { response ->
        if (!response.isSuccessful) Result.failure(FeatureException.fromStatus(response.code))
        else response.body.trim().toIntOrNull()?.let { Result.success(it.coerceAtLeast(0)) }
            ?: Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
    }

    enum class SupportSendResult { SENT, RATE_LIMITED, REJECTED, RETRY }

    enum class FeatureFailure { OFFLINE, SESSION, UNAVAILABLE, REJECTED }

    /**
     * A failed feature call. [serverCode] is the refusal the server named (`raise exception '<code>'`), when it named one:
     * the administration says it in words (AdminErrors, review admin #6). The message is «KIND» or «KIND:code».
     */
    class FeatureException(val kind: FeatureFailure, val serverCode: String? = null) :
        Exception(serverCode?.let { "${kind.name}:$it" } ?: kind.name) {
        companion object {
            private val CODE = Regex("^[a-z][a-z0-9_]{1,48}$")

            /**
             * Refusals raised with errcode 42501 (HTTP 403) that are about the request, not the session: they must not
             * lock the administration panel (0114 admin_set_status «admin_account»).
             */
            private val NOT_SESSION = setOf("admin_account")

            fun fromStatus(code: Int, serverCode: String? = null): FeatureException {
                val named = serverCode?.trim()?.takeIf { CODE.matches(it) }
                return FeatureException(when (code) {
                    401 -> FeatureFailure.SESSION
                    403 -> if (named in NOT_SESSION) FeatureFailure.REJECTED else FeatureFailure.SESSION
                    400, 409, 422 -> FeatureFailure.REJECTED
                    else -> FeatureFailure.UNAVAILABLE
                }, named)
            }
        }
    }

    fun featureFailureOf(error: Throwable?): FeatureFailure =
        (error as? FeatureException)?.kind ?: FeatureFailure.UNAVAILABLE

    /** The server's answer for one order address (shared cache, Google behind it). */
    sealed class GeocodeAnswer {
        class Found(val points: List<DoubleArray>) : GeocodeAnswer()
        object NotFound : GeocodeAnswer()
        /** Google off, capped, failing or no connection: the app uses its own geocoders. */
        object Unavailable : GeocodeAnswer()
    }

    /**
     * `geocode_resolve`: [key] is the folded address, [text] the address as shown; the driver's
     * position is sent only rounded to 0.5° (region bias), never the fix itself.
     */
    suspend fun geocodeResolve(key: String, text: String, near: DoubleArray?): GeocodeAnswer {
        val payload = buildJsonObject {
            put("p_key", key.take(200))
            put("p_text", text.take(300))
            near?.let {
                put("p_lat", Math.round(it[0] * 2.0) / 2.0)
                put("p_lng", Math.round(it[1] * 2.0) / 2.0)
            }
        }
        return supportCall("rpc/geocode_resolve", payload) { response ->
            if (!response.isSuccessful) return@supportCall Result.success(GeocodeAnswer.Unavailable)
            val answer = runCatching {
                val body = json.parseToJsonElement(response.body) as JsonObject
                val status = (body["status"] as? JsonPrimitive)?.content
                if (status != "hit" && status != "resolved") return@runCatching GeocodeAnswer.Unavailable
                val points = (body["points"] as? JsonArray).orEmpty().mapNotNull { p ->
                    val o = p as? JsonObject ?: return@mapNotNull null
                    val lat = (o["lat"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                    val lng = (o["lng"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                    if (lat == null || lng == null) null else doubleArrayOf(lat, lng)
                }
                if (points.isEmpty()) GeocodeAnswer.NotFound else GeocodeAnswer.Found(points)
            }.getOrDefault(GeocodeAnswer.Unavailable)
            Result.success(answer)
        }.getOrDefault(GeocodeAnswer.Unavailable)
    }

    /**
     * Shares a free lookup's one point for [text] (0120): the server keeps it as this driver's vote and serves the
     * address to every driver once a second driver's phone placed it in the same spot. Sent with the same rounded
     * position as [geocodeResolve], so it lands in the same cell. Best effort: a failure changes nothing here.
     */
    suspend fun geocodeContribute(text: String, point: DoubleArray, near: DoubleArray) {
        val payload = buildJsonObject {
            put("p_text", text.take(300))
            put("p_lat", point[0]); put("p_lng", point[1])
            put("p_near_lat", Math.round(near[0] * 2.0) / 2.0)
            put("p_near_lng", Math.round(near[1] * 2.0) / 2.0)
        }
        supportCall("rpc/geocode_contribute", payload) { Result.success(Unit) }
    }

    /**
     * Sends one support message, with words, an uploaded photo or voice note, or both. Idempotent on
     * [clientId], so a retry after a lost response is safe. REJECTED means the server refused the
     * content (retrying unchanged cannot help); RETRY covers network and server faults.
     */
    suspend fun sendSupportMessage(
        clientId: String,
        body: String,
        appVersion: String?,
        correlationId: String?,
        imagePath: String? = null,
        audioPath: String? = null,
        audioMs: Int? = null,
    ): SupportSendResult {
        val payload = buildJsonObject {
            put("p_client_id", clientId)
            put("p_body", body)
            appVersion?.let { put("p_app_version", it) }
            correlationId?.let { put("p_correlation_id", it) }
            imagePath?.let { put("p_image_path", it) }
            if (audioPath != null && audioMs != null) { put("p_audio_path", audioPath); put("p_audio_ms", audioMs) }
        }
        return supportCall("rpc/support_send", payload) { response ->
            Result.success(when {
                response.isSuccessful -> SupportSendResult.SENT
                response.code == 429 -> SupportSendResult.RATE_LIMITED
                response.code == 400 || response.code == 422 -> SupportSendResult.REJECTED
                else -> SupportSendResult.RETRY
            })
        }.getOrDefault(SupportSendResult.RETRY)
    }

    /** The driver's one reaction on a message of their conversation; null takes it back (0033). */
    suspend fun supportReact(messageId: String, reaction: String?): Result<Boolean> {
        if (!RECEIPT_FOLDER.matches(messageId) || (reaction != null && reaction !in SupportConversation.REACTIONS)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        val payload = buildJsonObject { put("p_message_id", messageId); put("p_reaction", reaction) }
        return supportCall("rpc/support_react", payload) { response ->
            if (!response.isSuccessful) Result.failure(FeatureException.fromStatus(response.code))
            else Result.success(runCatching { responseObject(response.body)["ok"]?.jsonPrimitive?.booleanOrNull }.getOrNull() == true)
        }
    }

    /**
     * Calls for the notification and support layers. Failures carry a [FeatureFailure] so the
     * screens can say what actually happened (no internet, session, service) instead of always
     * blaming the connection. An expired access token is renewed once and the call retried.
     */
    private suspend fun <T> supportCall(path: String, body: JsonObject, handle: (HttpResponse) -> Result<T>): Result<T> =
        featureCall({ token -> authenticatedRequest(endpoint("rest/v1/$path"), token, body.toString().toRequestBody(jsonMediaType)) }, handle = handle)

    private suspend fun <T> featureCall(build: (String) -> Request, maxBytes: Int = MAX_RESPONSE_BYTES, handle: (HttpResponse) -> Result<T>): Result<T> {
        renewIfDue()
        repeat(2) { attempt ->
            val session = sessions.snapshot() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
            val response = withContext(Dispatchers.IO) {
                try {
                    execute(build(session.token), maxBytes)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ResponseTooLargeException) {
                    HttpResponse(599, "")
                } catch (_: IOException) {
                    null
                } catch (_: Exception) {
                    HttpResponse(599, "")
                }
            } ?: return Result.failure(FeatureException(FeatureFailure.OFFLINE))
            if (response.code == 401 && attempt == 0 && refreshToken != null && renewAccessToken()) return@repeat
            return if (response.code == 401) Result.failure(FeatureException(FeatureFailure.SESSION)) else handle(response)
        }
        return Result.failure(FeatureException(FeatureFailure.SESSION))
    }

    /**
     * The account calls whose screens show the server's own words (trial, code, account page, deletion). Like
     * [featureCall]: the token is renewed before it ages out, and a 401 renews it once under the lock and sends again;
     * the session is never dropped here, only by the auth server's refusal of the refresh token (renewAccessToken).
     * [handle] gets the token the answer belongs to, for checks that the session did not change meanwhile.
     */
    private suspend fun <T> accountCall(build: (token: String) -> Request, handle: (token: String, response: HttpResponse) -> Result<T>): Result<T> {
        renewIfDue()
        repeat(2) { attempt ->
            val token = sessions.snapshot()?.token
                ?: return Result.failure(ClientRequestException("انتهت الجلسة؛ سجّل الدخول من جديد"))
            var expired = false
            val result = networkCall {
                val response = execute(build(token))
                if (response.code == 401 && attempt == 0 && refreshToken != null) {
                    expired = true
                    Result.failure(SessionExpiredException())
                } else {
                    if (response.code == 401) dropUnrenewable(token)
                    handle(token, response)
                }
            }
            if (!expired) return result
            if (!renewAccessToken()) {
                return Result.failure(ClientRequestException(if (sessions.snapshot() == null) "انتهت الجلسة؛ سجّل الدخول من جديد"
                    else "تعذر تجديد الجلسة مؤقتًا؛ تحقق من الشبكة وحاول لاحقًا", http = 0))
            }
        }
        return Result.failure(ClientRequestException("انتهت الجلسة؛ سجّل الدخول من جديد"))
    }

    /**
     * A 401 on [token]: a session that can renew is kept for the next renewal (the refresh token decides, rule 6 and
     * owner 2026-11-17); only one that has no refresh token at all can never recover and is dropped.
     */
    private fun dropUnrenewable(token: String) {
        if (refreshToken == null) sessions.clearIfMatches(token)
    }

    private val ADMIN_NAME = Regex("^[a-z_]{3,48}$")

    /** The signed-in account's id (the token's subject), for paths in its own storage folder. */
    fun accountId(): String? {
        val token = sessions.snapshot()?.token ?: return null
        val payload = token.split('.').getOrNull(1) ?: return null
        return runCatching {
            val claims = json.parseToJsonElement(String(java.util.Base64.getUrlDecoder().decode(payload.padEnd((payload.length + 3) / 4 * 4, '=')), Charsets.UTF_8))
            (claims as? JsonObject)?.get("sub")?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { RECEIPT_FOLDER.matches(it) }
    }

    /**
     * The registered phone (or Google e-mail) from the token, unmasked: the WhatsApp activation
     * message carries it so the administration finds the account, as the reference app does.
     */
    fun accountLabel(): String? {
        val token = sessions.snapshot()?.token ?: return null
        val payload = token.split('.').getOrNull(1) ?: return null
        val claims = runCatching {
            json.parseToJsonElement(String(java.util.Base64.getUrlDecoder().decode(payload.padEnd((payload.length + 3) / 4 * 4, '=')), Charsets.UTF_8)) as? JsonObject
        }.getOrNull() ?: return null
        val phone = claims["phone"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("+")) it else "+$it" }
        return phone ?: claims["email"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private val RECEIPT_FOLDER = Regex("^[0-9a-f-]{36}$")
    private val RECEIPT_PATH = Regex("^[0-9a-f-]{36}/[0-9a-f-]{36}\\.jpg$")
    private const val MAX_RECEIPT_BYTES = 2 * 1024 * 1024

    /**
     * Uploads a receipt photo (JPEG, at most 2 MB) into the driver's own folder of the private
     * «receipts» bucket (0029) and returns its path for the payment request.
     */
    suspend fun uploadReceipt(jpeg: ByteArray): Result<String> {
        if (jpeg.isEmpty() || jpeg.size > MAX_RECEIPT_BYTES) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        val folder = accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        val path = "$folder/${java.util.UUID.randomUUID()}.jpg"
        val body = jpeg.toRequestBody("image/jpeg".toMediaType())
        return featureCall({ token ->
            requestBuilder(endpoint("storage/v1/object/receipts/$path"))
                .header("Authorization", "Bearer $token").header("x-upsert", "false").post(body).build()
        }) { response -> if (response.isSuccessful) Result.success(path) else Result.failure(FeatureException.fromStatus(response.code)) }
    }

    /**
     * Deletes every receipt photo in the driver's own folder; called before the account is deleted,
     * since deleting database rows does not remove stored files. Success when there is none.
     */
    suspend fun deleteMyReceipts(): Result<Unit> = deleteMyFiles("receipts", RECEIPT_PATH)

    /**
     * Deletes one receipt photo of the driver's own folder that no payment request uses (a photo replaced or removed
     * before sending, ReceiptOnce). A path outside the signed-in account's folder is refused here.
     */
    suspend fun deleteReceipt(path: String): Result<Unit> {
        val folder = accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        if (!RECEIPT_PATH.matches(path) || !path.startsWith("$folder/")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return featureCall({ token ->
            requestBuilder(endpoint("storage/v1/object/receipts/$path")).header("Authorization", "Bearer $token").delete().build()
        }) { response ->
            // Already gone is the outcome asked for.
            if (response.isSuccessful || response.code == 404) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code))
        }
    }

    /** A receipt photo for the administration (the bucket's policy lets only admins read others'). */
    suspend fun downloadReceipt(path: String): Result<ByteArray> {
        if (!RECEIPT_PATH.matches(path)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return downloadObject("receipts", path, "image/jpeg", MAX_RECEIPT_BYTES)
    }

    const val MAX_SUPPORT_BYTES = 2 * 1024 * 1024

    /**
     * Uploads a support photo (JPEG) or voice note (AAC in MP4) into [folder] of the private
     * «support» bucket (0033) and returns its path for the message: the driver writes only their
     * own folder; the administration writes the driver's folder, which the server checks too.
     */
    suspend fun uploadSupportFile(folder: String, bytes: ByteArray, audio: Boolean): Result<String> {
        if (bytes.isEmpty() || bytes.size > MAX_SUPPORT_BYTES || !RECEIPT_FOLDER.matches(folder)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        val path = "$folder/${java.util.UUID.randomUUID()}.${if (audio) "m4a" else "jpg"}"
        val body = bytes.toRequestBody((if (audio) "audio/mp4" else "image/jpeg").toMediaType())
        return featureCall({ token ->
            requestBuilder(endpoint("storage/v1/object/support/$path"))
                .header("Authorization", "Bearer $token").header("x-upsert", "false").post(body).build()
        }) { response -> if (response.isSuccessful) Result.success(path) else Result.failure(FeatureException.fromStatus(response.code)) }
    }

    /** A photo or voice note of a support conversation: the driver's own, or any for the administration. */
    suspend fun downloadSupportFile(path: String): Result<ByteArray> {
        if (!SupportConversation.FILE_PATH.matches(path)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return downloadObject("support", path, if (path.endsWith(".m4a")) "audio/mp4" else "image/jpeg", MAX_SUPPORT_BYTES)
    }

    /** Deletes some of the driver's own support files (a message dropped after its file was uploaded). */
    suspend fun deleteSupportFiles(paths: List<String>): Result<Unit> {
        val folder = accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        val own = paths.filter { SupportConversation.FILE_PATH.matches(it) && it.startsWith("$folder/") }
        if (own.isEmpty()) return Result.success(Unit)
        val deleteBody = buildJsonObject { put("prefixes", JsonArray(own.map { JsonPrimitive(it) })) }.toString().toRequestBody(jsonMediaType)
        return featureCall({ token ->
            requestBuilder(endpoint("storage/v1/object/support")).header("Authorization", "Bearer $token").delete(deleteBody).build()
        }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
    }

    /**
     * The administration deletes a stored file (0035): a receipt photo ([kind] "receipt", [id] the
     * payment request) or a support photo / voice note ("support_image" / "support_audio", [id] the
     * message). The object goes first, then the row forgets its path; repeating after a failure is
     * safe, since deleting an object that is already gone succeeds.
     */
    suspend fun adminDeleteFile(kind: String, id: String, path: String): Result<Unit> {
        val bucket = if (kind == "receipt") "receipts" else "support"
        val pattern = if (kind == "receipt") RECEIPT_PATH else SupportConversation.FILE_PATH
        if (kind !in setOf("receipt", "support_image", "support_audio") || !pattern.matches(path)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        // The row first, the stored file after: a refused clear no longer leaves a request or message pointing at a file
        // that is gone (audit A6-04). A file left by a failed delete is no row's, so the daily orphan cleanup takes it.
        val body = adminRpc("admin_clear_file", buildJsonObject { put("p_kind", kind); put("p_id", id) }).getOrElse { return Result.failure(it) }
        val ok = runCatching { (json.parseToJsonElement(body) as JsonObject)["ok"]?.jsonPrimitive?.booleanOrNull }.getOrNull() == true
        if (!ok) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        val deleteBody = buildJsonObject { put("prefixes", JsonArray(listOf(JsonPrimitive(path)))) }.toString().toRequestBody(jsonMediaType)
        featureCall({ token ->
            requestBuilder(endpoint("storage/v1/object/$bucket")).header("Authorization", "Bearer $token").delete(deleteBody).build()
        }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
        return Result.success(Unit)
    }

    /** Deletes the driver's support photos and voice notes; called before the account is deleted. */
    suspend fun deleteMySupportFiles(): Result<Unit> = deleteMyFiles("support", SupportConversation.FILE_PATH)

    /**
     * Deletes every file in the driver's own folder of [bucket] whose path matches [pattern]; stored
     * files do not go with the account's rows. Lists in pages of 1000 until the folder is empty.
     */
    private suspend fun deleteMyFiles(bucket: String, pattern: Regex): Result<Unit> {
        val folder = accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        return deleteFolderFiles(bucket, folder, pattern)
    }

    /** The administration deletes a driver's receipts and support files before deleting the account (0039). */
    suspend fun adminDeleteDriverFiles(driverId: String): Result<Unit> {
        deleteFolderFiles("receipts", driverId, RECEIPT_PATH).onFailure { return Result.failure(it) }
        return deleteFolderFiles("support", driverId, SupportConversation.FILE_PATH)
    }

    /**
     * Support files no message names any more (0085: purged threads left them in storage): deleted in pages of 100;
     * the number deleted. Only paths of the support files' own shape are ever deleted.
     */
    suspend fun adminDeleteSupportOrphans(): Result<Int> = adminDeleteOrphans("admin_support_orphans", "support", SupportConversation.FILE_PATH)

    /**
     * Receipt photos no transfer request names any more, older than a day (0114 admin_receipt_orphans): deleted with the
     * support sweep, once a day from an administrator's panel. Only names shaped like a receipt path are ever deleted.
     */
    suspend fun adminDeleteReceiptOrphans(): Result<Int> = adminDeleteOrphans("admin_receipt_orphans", "receipts", RECEIPT_PATH)

    /** The paths in an orphan listing that match [pattern]; anything else in the answer is ignored, never deleted. */
    fun orphanPaths(body: String, pattern: Regex): List<String> =
        runCatching { (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
            .getOrDefault(emptyList()).filter { pattern.matches(it) }.distinct()

    fun receiptOrphanPaths(body: String): List<String> = orphanPaths(body, RECEIPT_PATH)

    private suspend fun adminDeleteOrphans(function: String, bucket: String, pattern: Regex): Result<Int> {
        val body = adminRpc(function, buildJsonObject { put("p_limit", 500) }).getOrElse { return Result.failure(it) }
        val paths = orphanPaths(body, pattern)
        for (chunk in paths.chunked(100)) {
            val deleteBody = buildJsonObject { put("prefixes", JsonArray(chunk.map { JsonPrimitive(it) })) }.toString().toRequestBody(jsonMediaType)
            featureCall({ token ->
                requestBuilder(endpoint("storage/v1/object/$bucket")).header("Authorization", "Bearer $token").delete(deleteBody).build()
            }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
                .onFailure { return Result.failure(it) }
        }
        return Result.success(paths.size)
    }

    private suspend fun deleteFolderFiles(bucket: String, folder: String, pattern: Regex): Result<Unit> {
        // Entries kept (not ours to delete) stay at the head of the listing: the next page starts past them, and the
        // listing ends on its own count, not on how many matched (audit A4-04).
        var offset = 0
        repeat(50) {
            val listBody = buildJsonObject { put("prefix", folder); put("limit", 1000); put("offset", offset) }.toString().toRequestBody(jsonMediaType)
            val page = featureCall({ token -> authenticatedRequest(endpoint("storage/v1/object/list/$bucket"), token, listBody) }) { response ->
                when {
                    response.code == 400 || response.code == 404 -> Result.success(0 to emptyList<String>())
                    !response.isSuccessful -> Result.failure(FeatureException.fromStatus(response.code))
                    else -> runCatching {
                        val raw = (json.parseToJsonElement(response.body) as? JsonArray).orEmpty()
                        raw.size to raw.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
                            .map { "$folder/$it" }.filter { pattern.matches(it) }
                    }
                }
            }.getOrElse { return Result.failure(it) }
            val (rawCount, names) = page
            offset += rawCount - names.size
            if (names.isEmpty()) {
                if (rawCount < 1000) return Result.success(Unit)
                return@repeat
            }
            val deleteBody = buildJsonObject { put("prefixes", JsonArray(names.map { JsonPrimitive(it) })) }.toString().toRequestBody(jsonMediaType)
            featureCall({ token ->
                requestBuilder(endpoint("storage/v1/object/$bucket")).header("Authorization", "Bearer $token").delete(deleteBody).build()
            }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
                .onFailure { return Result.failure(it) }
            if (rawCount < 1000) return Result.success(Unit)
        }
        return Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
    }

    /** One private object, read in chunks and refused past [maxBytes]. */
    private suspend fun downloadObject(bucket: String, path: String, accept: String, maxBytes: Int): Result<ByteArray> {
        renewIfDue()
        val session = sessions.snapshot() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        val request = requestBuilder(endpoint("storage/v1/object/authenticated/$bucket/$path"))
            .header("Authorization", "Bearer ${session.token}").header("Accept", accept).get().build()
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(request).execute().use { response ->
                    val body = response.body
                    when {
                        !response.isSuccessful -> Result.failure(FeatureException.fromStatus(response.code))
                        body == null || body.contentLength() > maxBytes -> Result.failure(FeatureException(FeatureFailure.REJECTED))
                        else -> {
                            // InputStream.readNBytes needs Android 13; read in chunks up to one byte past the limit.
                            val bytes = body.byteStream().use { input ->
                                val out = ByteArrayOutputStream()
                                val buffer = ByteArray(16 * 1024)
                                while (out.size() <= maxBytes) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                }
                                out.toByteArray()
                            }
                            if (bytes.size > maxBytes) Result.failure(FeatureException(FeatureFailure.REJECTED)) else Result.success(bytes)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                Result.failure(FeatureException(FeatureFailure.OFFLINE))
            }
        }
    }

    /** The signed-in driver's own RPCs the payment page uses (0029); anything else is refused here. */
    private val DRIVER_RPCS = setOf("payment_offer", "submit_payment_request", "my_phone", "set_my_phone", "set_my_name", "change_my_password", "my_subscription_history")

    suspend fun driverRpc(function: String, body: JsonObject = buildJsonObject { }): Result<String> {
        if (function !in DRIVER_RPCS) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return supportCall("rpc/$function", body) { response ->
            if (response.isSuccessful) Result.success(response.body) else Result.failure(FeatureException.fromStatus(response.code))
        }
    }

    /**
     * An administration RPC for the native admin screens. The server's require_admin() decides;
     * the body comes back raw for the admin repository to parse.
     */
    suspend fun adminRpc(function: String, body: JsonObject = buildJsonObject { }): Result<String> {
        if (!ADMIN_NAME.matches(function)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return featureCall({ token -> authenticatedRequest(endpoint("rest/v1/rpc/$function"), token, body.toString().toRequestBody(jsonMediaType)) }, ADMIN_RESPONSE_BYTES) { response ->
            if (response.isSuccessful) Result.success(response.body)
            else Result.failure(FeatureException.fromStatus(response.code, serverErrorDetail(response.body)))
        }
    }

    /** Rows of one admin read plus, when asked for, the exact number of matching rows on the server. */
    data class AdminPage(val body: String, val total: Long?)

    /**
     * A read of an admin-visible table (RLS lets administrators select). [filters] are PostgREST
     * column filters such as `revoked=eq.false`; [exactCount] asks the server for the full count
     * so a capped response can never pass for a complete one.
     */
    suspend fun adminRead(
        table: String,
        select: String,
        order: String,
        limit: Int,
        offset: Int = 0,
        filters: Map<String, String> = emptyMap(),
        exactCount: Boolean = false,
    ): Result<AdminPage> {
        if (!ADMIN_NAME.matches(table) || !Regex("^[a-z_,]{2,200}$").matches(select) || !Regex("^[a-z_]+\\.(asc|desc)$").matches(order) ||
            filters.any { (column, condition) -> !ADMIN_NAME.matches(column) || !Regex("^(eq|is)\\.[a-z0-9_]{1,40}$").matches(condition) }) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        return featureCall({ token ->
            val url = endpoint("rest/v1/$table").newBuilder()
                .addQueryParameter("select", select)
                .apply { filters.forEach { (column, condition) -> addQueryParameter(column, condition) } }
                .addQueryParameter("order", order)
                .addQueryParameter("limit", limit.coerceIn(1, 1001).toString())
                .addQueryParameter("offset", offset.coerceAtLeast(0).toString())
                .build()
            requestBuilder(url).header("Authorization", "Bearer $token")
                .apply { if (exactCount) header("Prefer", "count=exact") }
                .get().build()
        }, ADMIN_RESPONSE_BYTES) { response ->
            if (!response.isSuccessful) return@featureCall Result.failure(FeatureException.fromStatus(response.code))
            val total = response.contentRange?.substringAfter('/', "")?.toLongOrNull()
            if (exactCount && total == null) Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
            else Result.success(AdminPage(response.body, total))
        }
    }

    /**
     * Whether the signed-in account is an administrator right now. The native admin screen asks
     * once on entry; every admin call is still checked by the server's require_admin().
     */
    suspend fun adminAccess(): Result<Boolean> {
        val snapshot = sessions.snapshot() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        return adminRpc("is_admin").mapCatching { body ->
            if (sessions.snapshot()?.generation != snapshot.generation) throw FeatureException(FeatureFailure.SESSION)
            json.parseToJsonElement(body).jsonPrimitive.booleanOrNull ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
        }
    }

    /** يمكّن مسار تسجيل خروج مستقبلي من إبطال الجلسة الذاكرية صراحةً. */
    fun clearSession(forget: Boolean = true) {
        sessions.clear()
        refreshToken = null
        if (forget) vault.clear()
    }

    /**
     * Signs the current session out on the auth server too (its refresh token stops working), then here. The
     * administration app uses it for an account that is not an administrator and for «تسجيل الخروج» (review
     * 2026-11-24: the phone forgot the session while the server kept it alive). A failed call still clears it here.
     */
    suspend fun revokeSession() {
        // Cleared here first, synchronously: a sign-in made while the server call is on the wire is never wiped by it.
        val token = sessions.snapshot()?.token
        clearSession()
        if (token != null) runCatching {
            networkCall {
                val url = endpoint("auth/v1/logout").newBuilder().addQueryParameter("scope", "local").build()
                execute(requestBuilder(url).header("Authorization", "Bearer $token").post("{}".toRequestBody(jsonMediaType)).build())
                Result.success(Unit)
            }
        }
    }

    /** True when a saved session exists that [restoreSession] can try to resume. */
    fun hasSavedSession(): Boolean = appContext?.let(SessionVault::exists) == true

    /**
     * Resumes the saved session after a restart: renews the access token with the stored
     * refresh token, rebinds the stored device and checks the license. A refused refresh
     * token (signed out elsewhere, account deleted) wipes the vault.
     */
    suspend fun restoreSession(): Result<Boolean> = resume(licence = true)

    /**
     * The administration app's resume (owner, 2026-11-23): the same exchange of the saved refresh token, without the
     * licence check and its device binding, since an administrator is not a driver of this phone. True once the session
     * is back; the caller then asks [adminAccess] whether the account is still an administrator.
     */
    suspend fun restoreAdminSession(): Result<Boolean> = resume(licence = false)

    /** Keeps an administrator signed in for the administration app's next start, once [adminAccess] said yes. */
    fun persistAdminSession(deviceId: String): Boolean {
        val safeDeviceId = NetworkInputValidator.deviceId(deviceId) ?: return false
        if (sessions.snapshot() == null || refreshToken == null) return false
        persistSession(safeDeviceId)
        return true
    }

    private suspend fun resume(licence: Boolean): Result<Boolean> {
        fun resumed() = if (licence) sessions.hasValidLicense() else sessions.snapshot() != null
        if (resumed()) return Result.success(true)
        val context = appContext ?: return invalidInput("التطبيق لم يجهز بعد")
        return renewMutex {
            // Re-check under the lock: the screen and the service may both try to resume, and a
            // second exchange of an already-rotated refresh token would be refused.
            if (resumed()) return@renewMutex Result.success(true)
            val saved = try {
                SessionVault.load(context)
            } catch (unavailable: SessionVault.VaultUnavailableException) {
                return@renewMutex Result.failure(unavailable)
            } ?: return@renewMutex Result.success(false)
            // A sign-in or sign-out while this exchange is on the wire wins (audit A4-01): the resumed account must not
            // replace the one the driver just chose, nor its vault.
            val generationBefore = sessions.generation()
            val exchanged = exchangeRefreshToken(saved.refreshToken)
            val pair = exchanged.getOrNull()
            if (pair == null) {
                val failure = exchanged.exceptionOrNull()
                    ?: ClientRequestException("تعذر تجديد الجلسة")
                // A server refusal means the refresh token is dead. Network/server failures
                // are returned to the caller and leave the encrypted vault intact for retry.
                if (failure is RefreshRefusedException) {
                    if (sessions.generation() == generationBefore && sessions.snapshot() == null) endRefusedSession()
                    return@renewMutex Result.success(false)
                }
                return@renewMutex Result.failure(failure)
            }
            if (sessions.generation() != generationBefore || sessions.snapshot() != null) return@renewMutex staleSessionFailure()
            // Supabase rotates refresh tokens. Persist the new token before the separate
            // license request so a transient license/network failure cannot leave the vault
            // holding an already-consumed refresh token.
            // A write that fails is kept pending and retried on the next tick: the old token is already consumed, so
            // giving up here (as before) left the driver signed out at the next restart for a passing Keystore fault.
            withContext(Dispatchers.IO) { vault.save({ pair.second }, saved.deviceId) }
            val attempt = sessions.beginAuthentication()
            if (!sessions.activate(attempt, pair.first)) return@renewMutex staleSessionFailure()
            refreshToken = pair.second
            accessIssuedAt = SystemClock.elapsedRealtime()
            if (licence) checkLicenseAndBindDevice(pair.first, saved.deviceId) else Result.success(true)
        }
    }

    private suspend fun <T> renewMutex(block: suspend () -> T): T = renewLock.lock().let {
        try { block() } finally { renewLock.unlock() }
    }

    /** Renews the in-memory access token; the device binding and license lease are kept. */
    private suspend fun renewAccessToken(): Boolean {
        // What this caller saw: renewed by another while it waited for the lock, it has nothing to exchange (audit A4-01:
        // every waiting call rotated the token again, one after the other).
        val seenToken = sessions.snapshot()?.token
        val seenIssuedAt = accessIssuedAt
        return renewMutex {
            val current = sessions.snapshot() ?: return@renewMutex false
            if (current.token != seenToken || accessIssuedAt != seenIssuedAt) return@renewMutex true
            renewLocked(current)
        }
    }

    private suspend fun renewLocked(current: SessionSnapshot): Boolean {
        val stored = refreshToken ?: return false
        val exchanged = exchangeRefreshToken(stored)
        val pair = exchanged.getOrNull()
        if (pair == null) {
            // Refused by the server: revoke everywhere so nothing keeps running on a dead session — only if that session is
            // still the one signed in: another account signed in meanwhile keeps its vault and its paid period (audit A4-01).
            if (exchanged.exceptionOrNull() is RefreshRefusedException && sessions.clearIfMatches(current.token)) {
                refreshToken = null
                endRefusedSession()
            }
            return false
        }
        if (!sessions.replaceToken(current.token, pair.first)) return false
        refreshToken = pair.second
        accessIssuedAt = SystemClock.elapsedRealtime()
        // Keystore + commit(): never on the caller's thread, which is Main for KeeperService. The write is checked:
        // a failure stays pending and is retried on the next tick (renewIfDue), so the vault never keeps the token
        // this renewal just consumed.
        appContext?.let { ctx ->
            withContext(Dispatchers.IO) {
                val device = current.deviceId ?: runCatching { SessionVault.load(ctx)?.deviceId }.getOrNull()
                if (device != null) vault.save({ refreshToken }, device)
            }
        }
        return true
    }

    /**
     * The server refused the saved refresh token: the session ended elsewhere (signed out, account blocked or deleted).
     * That is an explicit refusal, so the saved paid period stops the tap gate here as it does after a refused licence
     * (rule 6). The tap gate reads only the saved end date and the driver's switch: after a process restart the resume
     * used to wipe the vault and keep both, so a blocked account went on accepting until its old end date.
     */
    private fun endRefusedSession() {
        vault.clear()
        app.sabbaq.Settings.subscriptionEndsAtMs = 1L
        app.sabbaq.Settings.stopMonitoring("session_refused")
    }

    private suspend fun exchangeRefreshToken(token: String): Result<Pair<String, String>> = networkCall {
        val url = endpoint("auth/v1/token").newBuilder().addQueryParameter("grant_type", "refresh_token").build()
        val request = requestBuilder(url)
            .post(buildJsonObject { put("refresh_token", token) }.toString().toRequestBody(jsonMediaType))
            .build()
        val response = execute(request)
        if (response.code in 400..499) {
            return@networkCall if (isPermanentRefreshTokenRejection(response.code, response.body)) {
                Result.failure(RefreshRefusedException())
            } else {
                Result.failure(ClientRequestException("تعذر تجديد الجلسة مؤقتًا"))
            }
        }
        if (!response.isSuccessful) return@networkCall Result.failure(ClientRequestException("تعذر تجديد الجلسة"))
        tokenPairFrom(response.body)?.let { Result.success(it) }
            ?: Result.failure(ClientRequestException("تعذر تجديد الجلسة"))
    }

    /**
     * Whether the auth server itself refused the refresh token for good, the only case that signs a driver out
     * (owner, 2026-11-17: «الاحتفاظ بجلسة المستخدم ولا نطلب منه تسجيل دخول … الا في الحالات الهندسية»). A bare 4xx is
     * not enough: a hotel or carrier login page, a proxy or a CDN error answers 4xx too, and the saved session was
     * wiped for it. It takes the auth server's own JSON naming the token, the session or the account as gone
     * (error_code, or the older "invalid_grant"); anything else keeps the saved session and is tried again.
     */
    internal fun isPermanentRefreshTokenRejection(statusCode: Int, body: String): Boolean {
        if (statusCode !in 400..499 || statusCode == 408 || statusCode == 425 || statusCode == 429) return false
        val o = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return false
        val code = (o["error_code"] as? JsonPrimitive)?.contentOrNull
        if (code != null) return code in REFUSED_SESSION_CODES
        return (o["error"] as? JsonPrimitive)?.contentOrNull == "invalid_grant"
    }

    /** The auth server's codes for a session that is gone: signed out elsewhere, ended, blocked or deleted. */
    private val REFUSED_SESSION_CODES = setOf(
        "refresh_token_not_found", "refresh_token_already_used", "session_not_found", "session_expired",
        "user_not_found", "user_banned",
    )

    /** Saves the session for automatic resume once a device is bound and the license is valid. */
    private fun persistSession(deviceId: String) {
        // The token is read inside the vault's lock: a renewal that rotated it meanwhile is never overwritten by the
        // older one this call would have captured, and a failed write is retried on the next tick.
        vault.save({ refreshToken }, deviceId)
    }

    /**
     * يبدأ Google Credential Manager من Activity فقط، ثم يستبدل Google ID token بجلسة
     * Supabase ويفحص إنشاء ملف السائق قبل كشف رمز الجلسة للمستدعي.
     */
    suspend fun signInWithGoogle(context: Context): Result<String> = googleSignIn(context).reportedAs("google")

    private suspend fun googleSignIn(context: Context): Result<String> {
        val webClientId = NetworkInputValidator.googleWebClientId(BuildConfig.GOOGLE_WEB_CLIENT_ID)
            ?: return invalidInput((if (LocaleManager.isArabic()) "الدخول باستخدام Google غير متاح في هذا الإصدار. حدّث التطبيق أو جرّب رقم الجوال." else "Google sign-in is not available in this version. Update the app or try the phone number."))
        val activity = context.findActivity()
            ?: return invalidInput((if (LocaleManager.isArabic()) "تسجيل Google يجب أن يبدأ من شاشة التطبيق" else "Google sign-in must start from the app screen"))
        val attempt = sessions.beginAuthentication()
        val nonce = GoogleNonce.create()
        val googleCredential = try {
            val option = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setAutoSelectEnabled(false)
                .setServerClientId(webClientId)
                .setNonce(nonce.sha256)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build()
            val credential = CredentialManager.create(activity).getCredential(activity, request).credential
            if (credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                return Result.failure(ClientRequestException((if (LocaleManager.isArabic()) "نوع هوية Google غير متطابق. اختر حسابك وحاول مجددًا. [G-CRED-TYPE]" else "The Google identity type does not match. Choose your account and try again. [G-CRED-TYPE]")))
            }
            GoogleIdTokenCredential.createFrom(credential.data)
        } catch (_: GetCredentialCancellationException) {
            return Result.failure(ClientRequestException((if (LocaleManager.isArabic()) "تم إلغاء تسجيل الدخول باستخدام Google. [G-USER-CANCEL]" else "Google sign-in was canceled. [G-USER-CANCEL]")))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (credEx: GetCredentialException) {
            val type = credEx.type.substringAfterLast('.').ifBlank { "UNKNOWN" }
            return Result.failure(ClientRequestException((if (LocaleManager.isArabic()) "تعذر الحصول على هوية Google من خدمات الجهاز. [G-PLAY-$type]" else "Could not get the Google identity from the device services. [G-PLAY-$type]"),
                detail = credEx.javaClass.simpleName))
        } catch (error: Exception) {
            return Result.failure(ClientRequestException((if (LocaleManager.isArabic()) "تعذر بدء تسجيل الدخول باستخدام Google. [G-INIT-FAIL]" else "Could not start Google sign-in. [G-INIT-FAIL]"),
                detail = error.javaClass.simpleName))
        }
        val idToken = NetworkInputValidator.token(googleCredential.idToken)
            ?: return invalidInput((if (LocaleManager.isArabic()) "رمز هوية Google غير صالح أو منتهي الصلاحية. [G-TOKEN-INVALID]" else "The Google identity token is invalid or expired. [G-TOKEN-INVALID]"))
        val displayName = NetworkInputValidator.displayName(googleCredential.displayName)

        return networkCall {
            val url = endpoint("auth/v1/token").newBuilder()
                .addQueryParameter("grant_type", "id_token")
                .build()
            val request = requestBuilder(url)
                .post(
                    buildJsonObject {
                        put("provider", "google")
                        put("id_token", idToken)
                        put("nonce", nonce.raw)
                    }.toString().toRequestBody(jsonMediaType)
                )
                .build()
            val response = execute(request)
            if (!response.isSuccessful) {
                return@networkCall httpFailure("تبادل هوية Google", response)
            }
            val token = accessTokenFrom(response.body)
                ?: return@networkCall Result.failure(ClientRequestException((if (LocaleManager.isArabic()) "لم يكتمل تسجيل الدخول. حاول مجددًا." else "Sign-in did not complete. Try again.")))
            val profile = ensureDriverProfile(token, displayName)
            if (profile.isFailure) {
                return@networkCall Result.failure(profile.exceptionOrNull()!!)
            }
            claimPendingReferral(token)
            if (!sessions.activate(attempt, token)) return@networkCall staleSessionFailure()
            refreshToken = tokenPairFrom(response.body)?.second
            accessIssuedAt = SystemClock.elapsedRealtime()
            Result.success(token)
        }
    }

    /** يرسل تحدي OTP إلى رقم سعودي بعد تحويله فقط إلى +9665XXXXXXXX. */
    suspend fun requestPhoneOtp(phone: String): Result<Unit> = phoneOtpRequest(phone).reportedAs("otp_request")

    private suspend fun phoneOtpRequest(phone: String): Result<Unit> {
        val safePhone = NetworkInputValidator.saudiE164(phone)
            ?: return invalidInput("أدخل رقم جوالك السعودي المكوّن من 10 أرقام ويبدأ بـ05.")
        val attempt = sessions.beginAuthentication()
        return networkCall {
            val request = requestBuilder(endpoint("auth/v1/otp"))
                .post(
                    buildJsonObject {
                        put("phone", safePhone)
                        put("create_user", true)
                    }.toString().toRequestBody(jsonMediaType)
                )
                .build()
            val response = execute(request)
            if (!response.isSuccessful) return@networkCall httpFailure("إرسال رمز التحقق", response)
            if (!sessions.markPhoneOtpRequested(attempt, safePhone)) return@networkCall staleSessionFailure()
            Result.success(Unit)
        }
    }

    /**
     * يتحقق من ستة أرقام فقط ثم ينشئ ملف السائق قبل تفعيل الجلسة الذاكرية.
     * لا يُحفظ الرمز أو nonce أو أي token على القرص.
     */
    suspend fun verifyPhoneOtp(phone: String, code: String): Result<String> = phoneOtpVerify(phone, code).reportedAs("otp_verify")

    private suspend fun phoneOtpVerify(phone: String, code: String): Result<String> {
        val safePhone = NetworkInputValidator.saudiE164(phone)
            ?: return invalidInput("أدخل رقم جوالك السعودي المكوّن من 10 أرقام ويبدأ بـ05.")
        val safeCode = NetworkInputValidator.otpCode(code)
            ?: return invalidInput("رمز التحقق يجب أن يتكون من 6 أرقام")
        val attempt = sessions.phoneOtpAttempt(safePhone)
            ?: return Result.failure(ClientRequestException("اطلب رمز تحقق جديدًا قبل التحقق"))

        return networkCall {
            val request = requestBuilder(endpoint("auth/v1/verify"))
                .post(
                    buildJsonObject {
                        put("type", "sms")
                        put("phone", safePhone)
                        put("token", safeCode)
                    }.toString().toRequestBody(jsonMediaType)
                )
                .build()
            val response = execute(request)
            if (!response.isSuccessful) return@networkCall httpFailure("التحقق من الرمز", response)
            val token = accessTokenFrom(response.body)
                ?: return@networkCall Result.failure(ClientRequestException((if (LocaleManager.isArabic()) "لم يكتمل تسجيل الدخول. حاول مجددًا." else "Sign-in did not complete. Try again.")))
            val profile = ensureDriverProfile(token)
            if (profile.isFailure) {
                return@networkCall Result.failure(profile.exceptionOrNull()!!)
            }
            claimPendingReferral(token)
            if (!sessions.activate(attempt, token)) return@networkCall staleSessionFailure()
            refreshToken = tokenPairFrom(response.body)?.second
            accessIssuedAt = SystemClock.elapsedRealtime()
            Result.success(token)
        }
    }

    /**
     * Phone sign-in with a password, no SMS code (0060, Edge function phone-access): whether [phone] is registered, so the
     * screen opens the sign-in page or the sign-up page.
     */
    suspend fun phoneRegistered(phone: String): Result<Boolean> = networkCall {
        val safePhone = NetworkInputValidator.mobileE164(phone)
            ?: return@networkCall invalidInput(phoneFormatMessage())
        val response = phoneAccess(buildJsonObject { put("action", "check"); put("phone", safePhone) })
        if (!response.isSuccessful) return@networkCall phoneAccessFailure(response)
        val registered = runCatching { json.parseToJsonElement(response.body).jsonObject["registered"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            ?: return@networkCall Result.failure(ClientRequestException(phoneAccessMessage("server")))
        Result.success(registered)
    }.reportedAs("phone_access")

    /**
     * Signs in with [phone] and [password] from any phone, creates the account when [fullName] is given, or sets
     * [password] as the new one with the administration's [resetCode] (0060). The session comes from a one-time hash
     * exchanged at /auth/v1/verify; the password never reaches Supabase Auth.
     */
    suspend fun phoneSignIn(phone: String, password: String, deviceId: String?, fullName: String? = null, resetCode: String? = null): Result<String> =
        phoneSignInCall(phone, password, deviceId, fullName, resetCode).reportedAs("phone_access")

    private suspend fun phoneSignInCall(phone: String, password: String, deviceId: String?, fullName: String?, resetCode: String?): Result<String> {
        val safePhone = NetworkInputValidator.mobileE164(phone) ?: return invalidInput(phoneFormatMessage())
        if (password.length !in 6..72 || password.trim() != password) return invalidInput(phoneAccessMessage("weak_password"))
        val attempt = sessions.beginAuthentication()
        val fingerprint = DeviceFingerprint.current()
        return networkCall {
            val response = phoneAccess(buildJsonObject {
                put("action", if (fullName != null) "register" else "login")
                put("phone", safePhone); put("password", password)
                deviceId?.let { put("device_id", it) }
                fingerprint?.let { put("fingerprint", it) }
                fullName?.let { put("full_name", it) }
                resetCode?.filter(Char::isDigit)?.takeIf { it.length == 6 }?.let { put("reset", it) }
            })
            if (!response.isSuccessful) return@networkCall phoneAccessFailure(response)
            val hash = runCatching { json.parseToJsonElement(response.body).jsonObject["token_hash"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                ?: return@networkCall Result.failure(ClientRequestException(phoneAccessMessage("server")))
            val verify = execute(requestBuilder(endpoint("auth/v1/verify"))
                .post(buildJsonObject { put("type", "magiclink"); put("token_hash", hash) }.toString().toRequestBody(jsonMediaType))
                .build())
            if (!verify.isSuccessful) return@networkCall httpFailure("phone_access", verify)
            val token = accessTokenFrom(verify.body)
                ?: return@networkCall Result.failure(ClientRequestException(phoneAccessMessage("server")))
            val profile = ensureDriverProfile(token, fullName)
            if (profile.isFailure) return@networkCall Result.failure(profile.exceptionOrNull()!!)
            claimPendingReferral(token)
            if (!sessions.activate(attempt, token)) return@networkCall staleSessionFailure()
            refreshToken = tokenPairFrom(verify.body)?.second
            accessIssuedAt = SystemClock.elapsedRealtime()
            Result.success(token)
        }
    }

    private fun phoneAccess(body: kotlinx.serialization.json.JsonObject): HttpResponse =
        execute(requestBuilder(endpoint("functions/v1/phone-access")).post(body.toString().toRequestBody(jsonMediaType)).build())

    private fun phoneAccessFailure(response: HttpResponse): Result<Nothing> {
        val code = runCatching { json.parseToJsonElement(response.body).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull() ?: "server"
        return Result.failure(ClientRequestException(phoneAccessMessage(code), response.code, code, null))
    }

    private fun phoneFormatMessage(): String = if (LocaleManager.isArabic()) "أدخل رقم جوال سعودي يبدأ بـ05 أو أردني يبدأ بـ07، من 10 أرقام."
        else "Enter a Saudi mobile starting 05 or a Jordanian one starting 07, 10 digits."

    /** The driver's words for each answer of phone-access, with a support code. */
    internal fun phoneAccessMessage(code: String): String {
        val ar = LocaleManager.isArabic()
        return when (code) {
            "wrong_password" -> if (ar) "كلمة المرور غير صحيحة. إن نسيتها اطلب رمزًا من الإدارة. [P-PASSWORD]" else "Wrong password. If you forgot it, ask the administration for a code. [P-PASSWORD]"
            "wrong_reset" -> if (ar) "رمز الإدارة غير صحيح أو انتهت مدته (30 دقيقة). اطلب رمزًا جديدًا. [P-RESET]" else "The administration's code is wrong or expired (30 minutes). Ask for a new one. [P-RESET]"
            "weak_password" -> if (ar) "كلمة المرور من 6 أحرف على الأقل، بلا مسافة في أولها أو آخرها. [P-WEAK]" else "The password needs at least 6 characters, with no space at its start or end. [P-WEAK]"
            "not_registered" -> if (ar) "هذا الرقم غير مسجّل. أنشئ حسابًا جديدًا. [P-NOT-REGISTERED]" else "This number is not registered. Create a new account. [P-NOT-REGISTERED]"
            "taken" -> if (ar) "هذا الرقم مسجّل الآن. اختر «تسجيل الدخول». [P-TAKEN]" else "This number is registered now. Choose «Sign in». [P-TAKEN]"
            "limited" -> if (ar) "محاولات كثيرة. حاول مجددًا بعد ساعة. [P-LIMITED]" else "Too many tries. Try again in an hour. [P-LIMITED]"
            "name_required" -> if (ar) "اكتب اسمك (حرفان على الأقل). [P-NAME]" else "Enter your name (at least two letters). [P-NAME]"
            "bad_phone" -> phoneFormatMessage() + " [P-FORMAT]"
            "bad_device" -> if (ar) "تعذر التعرّف على هذا الجوال. [P-DEVICE]" else "This phone could not be identified. [P-DEVICE]"
            "blocked" -> if (ar) "هذا الحساب موقوف. تواصل مع الإدارة. [P-BLOCKED]" else "This account is suspended. Contact the administration. [P-BLOCKED]"
            else -> if (ar) "تعذر الدخول بالرقم الآن. تحقق من الاتصال وحاول مجددًا. [P-SERVER]" else "Phone sign-in is not available right now. Check the connection and try again. [P-SERVER]"
        }
    }

    /** يقرأ سياسة الاشتراك العامة من RPC بلا جلسة ولا يقدم بديلًا محليًا عند الفشل. */
    suspend fun fetchPublicOffer(): Result<PublicOffer> = networkCall {
        val request = requestBuilder(endpoint("rest/v1/rpc/public_offer"))
            .post("{}".toRequestBody(jsonMediaType))
            .build()
        val response = execute(request)
        if (!response.isSuccessful) return@networkCall httpFailure("قراءة عرض الاشتراك", response)
        parsePublicOffer(response.body)?.let { Result.success(it) }
            ?: Result.failure(ClientRequestException("تعذر عرض تفاصيل الاشتراك الآن. حاول مجددًا بعد قليل."))
    }

    /**
     * طرق الدخول المفعّلة على الخادم الآن. تسمح للواجهة بإخفاء طريقة معطّلة (مثل الجوال
     * قبل ربط مزود SMS مدفوع) دون إصدار جديد؛ تفعيلها في Supabase يعيد إظهارها.
     */
    suspend fun fetchAuthProviders(): Result<AuthProviders> = networkCall {
        val response = execute(requestBuilder(endpoint("auth/v1/settings")).get().build())
        if (!response.isSuccessful) return@networkCall httpFailure("قراءة طرق الدخول", response)
        AuthSettingsParser.parse(response.body)?.let { Result.success(it) }
            ?: Result.failure(ClientRequestException("تعذر قراءة طرق الدخول المتاحة."))
    }

    /** آخر لقطة `license_status` تخص رمز الجلسة الموجود في الذاكرة فقط. */
    fun subscriptionSnapshot(): SubscriptionSnapshot? = sessions.subscriptionSnapshot()

    /** Told every licence answer (CelebrationCenter.observe). */
    @Volatile var subscriptionListener: ((SubscriptionSnapshot) -> Unit)? = null

    @Volatile private var fingerprintReportedFor: String? = null

    /**
     * Tells the server the phone's one-way hardware digest (0040), once per account in each run of the
     * app and before anything a trial depends on. Failing to report never blocks the driver: the
     * Android-id check still stands, and the next check tries again.
     */
    private suspend fun reportDeviceFingerprint(token: String) {
        val account = accountId() ?: return
        if (fingerprintReportedFor == account) return
        val fingerprint = DeviceFingerprint.current() ?: return
        networkCall {
            val request = authenticatedRequest(
                endpoint("rest/v1/rpc/report_device_fingerprint"),
                token,
                buildJsonObject { put("p_fingerprint", fingerprint) }.toString().toRequestBody(jsonMediaType)
            )
            val response = execute(request)
            if (response.isSuccessful) Result.success(Unit) else httpFailure("report_device_fingerprint", response)
        }.onSuccess { fingerprintReportedFor = account }
    }

    /**
     * يبدأ التجربة على الخادم للجهاز المربوط فقط. الرد `ok` لا يكوّن lease محليًا؛
     * يجب أن يعقبَه `license_status` ناجح، وتكون قيمة النتيجة هي نتيجة إعادة الفحص.
     */
    suspend fun startTrial(): Result<Boolean> {
        val session = sessions.snapshot()
            ?: return Result.failure(ClientRequestException("انتهت الجلسة؛ سجّل الدخول من جديد"))
        val deviceId = session.deviceId
            ?: return Result.failure(ClientRequestException("أعد تسجيل الدخول قبل بدء تجربتك."))
        renewIfDue()
        sessions.snapshot()?.token?.let { reportDeviceFingerprint(it) }
        return accountCall({ token ->
            authenticatedRequest(
                endpoint("rest/v1/rpc/start_trial"),
                token,
                buildJsonObject {
                    put("p_device_id", deviceId)
                    put("p_version_code", BuildConfig.VERSION_CODE)
                }.toString().toRequestBody(jsonMediaType)
            )
        }) { _, response ->
            if (!response.isSuccessful) return@accountCall httpFailure("بدء التجربة", response)
            val ok = try {
                responseObject(response.body)["ok"]?.jsonPrimitive?.booleanOrNull == true
            } catch (_: Exception) {
                false
            }
            if (!ok) return@accountCall Result.failure(ClientRequestException("تعذر بدء التجربة"))
            Result.success(Unit)
        }.fold(
            onSuccess = {
                // A renewed token is the same session (same generation and device); a new sign-in is not.
                val current = sessions.snapshot()
                if (current?.generation != session.generation || current.deviceId != deviceId) staleSessionFailure()
                else revalidateLicense()
            },
            onFailure = { Result.failure(it) }
        )
    }

    /**
     * يحذف حساب الجلسة الحالية نهائيًا عبر `delete_my_account`. لا يُرسل الطلب إلا بعد
     * تأكيد صريح في الواجهة، وتُمسح الجلسة الذاكرية بعد نجاح الخادم فقط.
     */
    suspend fun deleteAccount(): Result<Unit> {
        sessions.snapshot()
            ?: return Result.failure(ClientRequestException("انتهت الجلسة؛ سجّل الدخول من جديد"))
        // A banned account's deletion is refused by the server (0044): keep its files until the administration decides.
        if (subscriptionSnapshot()?.state == LicenseState.BANNED) return Result.failure(ClientRequestException(if (LocaleManager.isArabic()) "لا يمكن حذف حساب محظور من التطبيق. تواصل مع إدارة سبّاق." else "A blocked account cannot be deleted from the app. Contact Sabbaq's administration."))
        // An administrator's account is refused by the server too (admin_account): its files are not deleted first
        // (audit A4-04), so the server is asked before anything goes. A banned account's files are kept by the storage
        // policy itself (0050).
        if (adminAccess().getOrNull() != false) return Result.failure(ClientRequestException(
            if (LocaleManager.isArabic()) "تعذر التحقق من الحساب قبل حذفه، أو هو حساب إدارة لا يُحذف من التطبيق. تحقق من الاتصال ثم أعد المحاولة، أو تواصل مع مسؤول النظام."
            else "Could not check the account before deleting it, or it is an administration account, which the app does not delete. Check the connection and try again, or contact the system administrator."))
        // Receipt photos and support files first: the account's rows go with it, stored files do not (0029, 0033).
        if (deleteMyReceipts().isFailure) {
            return Result.failure(ClientRequestException(if (LocaleManager.isArabic()) "تعذر حذف صور الإيصالات. تحقق من الاتصال ثم أعد المحاولة."
                else "Could not delete the receipt photos. Check the connection and try again."))
        }
        if (deleteMySupportFiles().isFailure) {
            return Result.failure(ClientRequestException(if (LocaleManager.isArabic()) "تعذر حذف صور الدعم ورسائله الصوتية. تحقق من الاتصال ثم أعد المحاولة."
                else "Could not delete the support photos and voice notes. Check the connection and try again."))
        }
        return accountCall({ token ->
            authenticatedRequest(
                endpoint("rest/v1/rpc/delete_my_account"),
                token,
                buildJsonObject { put("p_confirmation", ACCOUNT_DELETION_CONFIRMATION) }
                    .toString().toRequestBody(jsonMediaType)
            )
        }) { token, response ->
            if (!response.isSuccessful) return@accountCall httpFailure("حذف الحساب", response)
            val result = responseObject(response.body)
            if (result["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                // Gone on the server: nothing of it stays on the phone, even if the app dies before the screen's
                // own cleanup (audit A4-04).
                if (sessions.clearIfMatches(token)) {
                    refreshToken = null
                    vault.clear()
                    app.sabbaq.Settings.subscriptionEndsAtMs = 1L
                }
                Result.success(Unit)
            } else {
                Result.failure(ClientRequestException(
                    when (result["error"]?.jsonPrimitive?.contentOrNull) {
                        "admin_account" -> "حسابات الإدارة لا تُحذف من التطبيق؛ تواصل مع مسؤول النظام."
                        "account_blocked" -> if (LocaleManager.isArabic()) "لا يمكن حذف حساب محظور من التطبيق. تواصل مع إدارة سبّاق." else "A blocked account cannot be deleted from the app. Contact Sabbaq's administration."
                        "not_found" -> "لم يعد هذا الحساب موجودًا."
                        else -> "تعذر حذف الحساب الآن. حاول مجددًا بعد قليل."
                    }
                ))
            }
        }
    }

    /** هوية الدخول للعرض فقط، مقنّعة قبل مغادرة العميل الشبكي ولا تُخزَّن. */
    /** What the account page shows about who is signed in; [identity] is already masked. */
    data class AccountProfile(val identity: String, val displayName: String?, val viaGoogle: Boolean)

    suspend fun accountIdentity(): Result<AccountProfile> {
        return accountCall({ token ->
            requestBuilder(endpoint("auth/v1/user"))
                .header("Authorization", "Bearer $token")
                .get()
                .build()
        }) { _, response ->
            if (!response.isSuccessful) return@accountCall httpFailure("قراءة بيانات الحساب", response)
            val user = responseObject(response.body)
            val label = AccountIdentityMask.phone(user["phone"]?.jsonPrimitive?.contentOrNull)
                ?: AccountIdentityMask.email(user["email"]?.jsonPrimitive?.contentOrNull)
                ?: return@accountCall Result.failure(ClientRequestException("لا تتوفر بيانات دخول لعرضها."))
            val metadata = user["user_metadata"] as? JsonObject
            val name = (metadata?.get("full_name") ?: metadata?.get("name"))?.jsonPrimitive?.contentOrNull
                ?.trim()?.filter { !it.isISOControl() }?.take(40)?.takeIf { it.length >= 2 }
            val provider = (user["app_metadata"] as? JsonObject)?.get("provider")?.jsonPrimitive?.contentOrNull
            Result.success(AccountProfile(label, name, viaGoogle = provider == "google"))
        }
    }

    suspend fun isAdmin(token: String): Result<Boolean> {
        val safeToken = NetworkInputValidator.token(token)
            ?: return invalidInput("رمز الجلسة غير صالح")

        return networkCall {
            val request = authenticatedRequest(
                endpoint("rest/v1/rpc/is_admin"),
                safeToken,
                "{}".toRequestBody(jsonMediaType)
            )
            val response = execute(request)
            if (response.code == 401) dropUnrenewable(safeToken)
            if (!response.isSuccessful) {
                return@networkCall httpFailure("التحقق من صلاحية المشرف", response)
            }

            val value = try {
                json.parseToJsonElement(response.body).jsonPrimitive.booleanOrNull
            } catch (_: Exception) {
                null
            }
            if (value == null) {
                Result.failure(ClientRequestException("استجابة التحقق من صلاحية المشرف غير صالحة"))
            } else {
                Result.success(value)
            }
        }
    }

    /**
     * يفحص حالة الترخيص ويربط الجهاز المرشح في الذاكرة فقط. تعني false الناجحة أن
     * الجلسة قابلة للاسترداد (pending/expired)، لا أنها مرخّصة.
     */
    suspend fun checkLicenseAndBindDevice(token: String, deviceId: String): Result<Boolean> {
        val safeToken = NetworkInputValidator.token(token)
            ?: return invalidInput("رمز الجلسة غير صالح")
        val safeDeviceId = NetworkInputValidator.deviceId(deviceId)
            ?: return invalidInput("معرّف الجهاز غير صالح")
        if (!sessions.isCurrentToken(safeToken)) {
            return Result.failure(ClientRequestException("انتهت الجلسة أو تغيّرت؛ سجّل الدخول من جديد"))
        }
        reportDeviceFingerprint(safeToken)

        return networkCall {
            val requestStartedAt = sessions.monotonicNow()
            val request = authenticatedRequest(
                endpoint("rest/v1/rpc/license_status"),
                safeToken,
                buildJsonObject {
                    put("p_device_id", safeDeviceId)
                    put("p_version_code", BuildConfig.VERSION_CODE)
                }.toString().toRequestBody(jsonMediaType)
            )
            val response = execute(request)
            if (response.code == 401) dropUnrenewable(safeToken)
            if (!response.isSuccessful) {
                return@networkCall httpFailure("فحص الترخيص", response)
            }

            handleLicenseStatus(
                token = safeToken,
                candidateDeviceId = safeDeviceId,
                body = response.body,
                requestStartedAt = requestStartedAt
            ).also { if (it.getOrNull() == true) persistSession(safeDeviceId) }
        }
    }

    /**
     * Moves the signed-in account to this device (self-service, limited by the server to
     * two moves per 30 days). The caller re-checks the license afterwards.
     */
    suspend fun transferDevice(token: String, deviceId: String): Result<Unit> {
        val safeToken = NetworkInputValidator.token(token)
            ?: return invalidInput("رمز الجلسة غير صالح")
        val safeDeviceId = NetworkInputValidator.deviceId(deviceId)
            ?: return invalidInput("معرّف الجهاز غير صالح")
        if (!sessions.isCurrentToken(safeToken)) {
            return Result.failure(ClientRequestException("انتهت الجلسة أو تغيّرت؛ سجّل الدخول من جديد"))
        }
        return networkCall {
            val request = authenticatedRequest(
                endpoint("rest/v1/rpc/transfer_device"),
                safeToken,
                buildJsonObject { put("p_device_id", safeDeviceId) }.toString().toRequestBody(jsonMediaType)
            )
            val response = execute(request)
            if (response.code == 401) dropUnrenewable(safeToken)
            if (!response.isSuccessful) return@networkCall httpFailure("نقل الحساب", response)
            val result = responseObject(response.body)
            if (result["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                Result.success(Unit)
            } else {
                when (result["error"]?.jsonPrimitive?.contentOrNull) {
                    "transfer_limit" -> Result.failure(DeviceTransferLimitException(
                        result["retry_after"]?.jsonPrimitive?.contentOrNull?.take(10)
                    ))
                    "account_blocked" -> Result.failure(ClientRequestException("تم حظر أو رفض الحساب"))
                    else -> Result.failure(ClientRequestException("تعذر نقل الحساب الآن. حاول مجددًا بعد قليل."))
                }
            }
        }
    }

    /**
     * يعيد الفحص باستعمال جلسة الجهاز الحالية؛ تستدعيه الواجهة/نبض الخدمة فقط.
     * لا يستدعي [hasValidLicense] هذه الدالة مطلقًا.
     */
    suspend fun revalidateLicense(): Result<Boolean> {
        // Renew before the access token ages out, and once more if the server already refused it.
        renewIfDue()
        // Phones already signed in fill the ledger too, without signing in again.
        sessions.snapshot()?.token?.let { reportDeviceFingerprint(it) }
        val first = revalidateOnce()
        if (first.exceptionOrNull() is SessionExpiredException) {
            if (renewAccessToken()) return revalidateOnce()
            // renewAccessToken() ends the session itself when the server refuses the refresh
            // token; a renewal that failed for lack of network keeps the paid lease (rule 6).
        }
        return first
    }

    private suspend fun revalidateOnce(): Result<Boolean> {
        val session = sessions.snapshot()
            ?: return Result.failure(ClientRequestException("انتهت الجلسة؛ سجّل الدخول من جديد"))
        val deviceId = session.deviceId
            ?: return Result.failure(ClientRequestException("تحقق من الترخيص والجهاز قبل المتابعة"))

        return networkCall {
            val requestStartedAt = sessions.monotonicNow()
            val request = authenticatedRequest(
                endpoint("rest/v1/rpc/license_status"),
                session.token,
                buildJsonObject {
                    put("p_device_id", deviceId)
                    put("p_version_code", BuildConfig.VERSION_CODE)
                }.toString().toRequestBody(jsonMediaType)
            )
            val response = execute(request)
            if (response.code == 401) {
                // Renewable: keep the session for one refresh attempt; drop it only if that fails.
                if (refreshToken != null) return@networkCall Result.failure(SessionExpiredException())
                sessions.clearIfMatches(session.token)
            }
            if (!response.isSuccessful) {
                return@networkCall httpFailure("إعادة التحقق من الترخيص", response)
            }
            handleLicenseStatus(
                token = session.token,
                candidateDeviceId = deviceId,
                body = response.body,
                requestStartedAt = requestStartedAt
            ).also { if (it.getOrNull() == true) persistSession(deviceId) }
        }
    }

    suspend fun redeemCode(code: String): Result<Boolean> {
        val safeCode = NetworkInputValidator.activationCode(code)
            ?: return invalidInput("رمز التفعيل غير صالح")
        val session = sessions.snapshot()
            ?: return Result.failure(ClientRequestException("انتهت الجلسة؛ سجّل الدخول من جديد"))
        val deviceId = session.deviceId
            ?: return Result.failure(ClientRequestException("تحقق من الترخيص والجهاز قبل إدخال رمز التفعيل"))

        return accountCall({ token ->
            authenticatedRequest(
                endpoint("rest/v1/rpc/redeem_code"),
                token,
                buildJsonObject {
                    put("p_code", safeCode)
                    put("p_device_id", deviceId)
                }.toString().toRequestBody(jsonMediaType)
            )
        }) { token, response ->
            if (!response.isSuccessful) {
                return@accountCall httpFailure("تفعيل الرمز", response)
            }

            val result = responseObject(response.body)
            if (result["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                if (sessions.invalidateLicenseIfMatches(token)) Result.success(true)
                else staleSessionFailure()
            } else {
                when (result["error"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT)) {
                    "invalid_code" -> Result.failure(ClientRequestException("الرمز غير صحيح أو استُخدم مسبقًا"))
                    "rate_limited" -> Result.failure(ClientRequestException("محاولات كثيرة؛ يرجى الانتظار قبل المحاولة مجددًا"))
                    "device_mismatch" -> Result.failure(ClientRequestException("هذا الحساب مرتبط بجهاز آخر"))
                    "unregistered" -> Result.failure(licenseStateFailure(LicenseState.UNREGISTERED))
                    else -> Result.failure(ClientRequestException("تعذر تفعيل الرمز"))
                }
            }
        }
    }

    /**
     * The invite code typed before signing in is attached right after the profile exists. A
     * network failure keeps it for the next sign-in or the referral page; any server answer
     * (accepted or refused) clears it and is remembered for the page to show once.
     */
    private fun claimPendingReferral(token: String) {
        val code = app.sabbaq.Settings.pendingReferralCode ?: return
        runCatching {
            val response = execute(authenticatedRequest(endpoint("rest/v1/rpc/claim_referral_code"), token,
                buildJsonObject { put("p_code", code) }.toString().toRequestBody(jsonMediaType)))
            if (!response.isSuccessful) return
            val claim = ReferralParser.claim(json.parseToJsonElement(response.body) as JsonObject)
            app.sabbaq.Settings.referralClaimOutcome = if (claim.ok) "ok" else (claim.reason ?: "invalid_code")
            app.sabbaq.Settings.pendingReferralCode = null
        }
    }

    /** `my_referrals`: the referral page. */
    suspend fun myReferrals(): Result<ReferralSummary> =
        supportCall("rpc/my_referrals", buildJsonObject { }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            val summary = runCatching { ReferralParser.summary(json.parseToJsonElement(response.body) as JsonObject) }.getOrNull()
            if (summary == null) Result.failure(FeatureException(FeatureFailure.UNAVAILABLE)) else Result.success(summary)
        }

    /** `app_update_info`: the newest published release and the minimum version. */
    suspend fun appUpdateInfo(): Result<app.sabbaq.core.AppRelease> =
        supportCall("rpc/app_update_info", buildJsonObject { }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            runCatching { FleetParser.release(json.parseToJsonElement(response.body) as JsonObject) }.getOrNull()
                ?.let { Result.success(it) } ?: Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
        }

    /** `shared_lexicon`: the live words every app reads with, plus the shadow words to test. */
    suspend fun sharedLexicon(): Result<JsonObject> =
        supportCall("rpc/shared_lexicon", buildJsonObject { }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            (runCatching { json.parseToJsonElement(response.body) as JsonObject }.getOrNull())
                ?.takeIf { FleetParser.lexicon(it) != null }
                ?.let { Result.success(it) } ?: Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
        }

    /** `announcements` (0068): the live announcements for this account, newest first, as JSON. */
    suspend fun announcements(): Result<String> =
        supportCall("rpc/announcements", buildJsonObject { }) { response ->
            if (response.isSuccessful) Result.success(response.body) else Result.failure(FeatureException.fromStatus(response.code))
        }

    /** `announcement_seen` (0068): the popup was shown, or one of its buttons tapped; counted once per account. */
    suspend fun announcementSeen(id: Long, clicked: Boolean): Result<Unit> =
        supportCall("rpc/announcement_seen", buildJsonObject { put("p_id", id); put("p_clicked", clicked) }) { response ->
            if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code))
        }

    /** `social_links` (0032): Sabbaq's social accounts switched on, as JSON. */
    suspend fun socialLinks(): Result<String> =
        supportCall("rpc/social_links", buildJsonObject { }) { response ->
            if (response.isSuccessful) Result.success(response.body) else Result.failure(FeatureException.fromStatus(response.code))
        }

    /**
     * `engine_policy` (0031, schema since 0038): the engine policy for this phone, {"version": 0}
     * when none applies. The schema it reads is sent, so a policy written for a newer one is
     * never served to it.
     */
    suspend fun enginePolicy(): Result<JsonObject> =
        supportCall("rpc/engine_policy", buildJsonObject {
            put("p_app_code", app.sabbaq.BuildConfig.VERSION_CODE)
            put("p_schema", app.sabbaq.core.engine.EnginePolicy.SCHEMA)
        }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            (runCatching { json.parseToJsonElement(response.body) as JsonObject }.getOrNull())
                ?.let { Result.success(it) } ?: Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
        }

    /** `zone_policy`: this driver's shared exclude zones, zone limit and shared-zone radius. */
    suspend fun zonePolicy(): Result<JsonObject> =
        // p_choice (0073): the ready zones come only to an app where each place is off until the driver turns it on.
        supportCall("rpc/zone_policy", buildJsonObject { put("p_choice", true) }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            (runCatching { json.parseToJsonElement(response.body) as JsonObject }.getOrNull())
                ?.let { Result.success(it) } ?: Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
        }

    /**
     * `zone_places`: the named places Google knows within [radius] m of a grid point inside a
     * zone being warmed. Null when the step is off, capped or failed (the warming then stops it).
     */
    suspend fun zonePlaces(lat: Double, lng: Double, radius: Int): List<app.sabbaq.core.engine.zones.ZoneName>? {
        val payload = buildJsonObject { put("p_lat", lat); put("p_lng", lng); put("p_radius", radius) }
        return supportCall("rpc/zone_places", payload) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            val body = runCatching { json.parseToJsonElement(response.body) as JsonObject }.getOrNull()
                ?.takeIf { (it["status"] as? JsonPrimitive)?.content == "resolved" }
                ?: return@supportCall Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
            Result.success((body["places"] as? JsonArray).orEmpty().mapNotNull { p ->
                val o = p as? JsonObject ?: return@mapNotNull null
                val name = (o["name"] as? JsonPrimitive)?.content?.trim().orEmpty()
                val a = (o["lat"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                val b = (o["lng"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                if (name.isEmpty() || a == null || b == null) null else app.sabbaq.core.engine.zones.ZoneName(name, listOf(doubleArrayOf(a, b)))
            })
        }.getOrNull()
    }

    /** `ingest_screen_sample`: one redacted unread-offer screen; true when the server stored it. */
    suspend fun ingestScreenSample(sample: JsonObject): Result<Boolean> =
        supportCall("rpc/ingest_screen_sample", buildJsonObject { put("p_sample", sample) }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            val stored = runCatching { (json.parseToJsonElement(response.body) as JsonObject)["stored"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            Result.success(stored == true)
        }

    /** `claim_referral_code` from the referral page. */
    suspend fun claimReferralCode(code: String): Result<ReferralClaim> =
        supportCall("rpc/claim_referral_code", buildJsonObject { put("p_code", code.trim().uppercase(Locale.ROOT)) }) { response ->
            if (!response.isSuccessful) return@supportCall Result.failure(FeatureException.fromStatus(response.code))
            runCatching { ReferralParser.claim(json.parseToJsonElement(response.body) as JsonObject) }
                .fold({ Result.success(it) }, { Result.failure(FeatureException(FeatureFailure.UNAVAILABLE)) })
        }

    /** RPC واحد مشترك لكل هويات العملاء الجديدة؛ لا يفعّل الجلسة أو الرخصة بذاته. */
    private fun ensureDriverProfile(token: String, displayName: String? = null): Result<Unit> {
        val request = authenticatedRequest(
            endpoint("rest/v1/rpc/ensure_driver_profile"),
            token,
            buildJsonObject {
                displayName?.let { put("p_display_name", it) }
            }.toString().toRequestBody(jsonMediaType)
        )
        val response = execute(request)
        if (response.code == 401) sessions.clearIfMatches(token)
        if (!response.isSuccessful) return httpFailure("إعداد ملف السائق", response)
        return Result.success(Unit)
    }

    private fun parsePublicOffer(body: String): PublicOffer? {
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

    private fun requestBuilder(url: HttpUrl): Request.Builder = Request.Builder()
        .url(url)
        .header("apikey", apiKey())
        .header("Accept", "application/json")
        .header("Cache-Control", "no-store")

    private fun authenticatedRequest(url: HttpUrl, token: String, body: okhttp3.RequestBody): Request =
        requestBuilder(url)
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()

    private fun endpoint(path: String): HttpUrl {
        val base = NetworkInputValidator.baseUrl(BuildConfig.SUPABASE_URL)
            ?: throw ClientRequestException("إعداد عنوان الخدمة غير صالح")
        return base.newBuilder().addPathSegments(path).build()
    }

    private fun apiKey(): String = NetworkInputValidator.headerSecret(BuildConfig.SUPABASE_ANON_KEY, MAX_ANON_KEY_LENGTH)
        ?: throw ClientRequestException("إعداد مفتاح الخدمة غير صالح")

    private fun tokenPairFrom(body: String): Pair<String, String>? = try {
        val response = responseObject(body)
        val source = response["session"]?.jsonObject ?: response
        val access = source["access_token"]?.jsonPrimitive?.contentOrNull?.let(NetworkInputValidator::token)
        val refresh = source["refresh_token"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.length in 8..512 && it.none(Char::isWhitespace) }
        if (access != null && refresh != null) access to refresh else null
    } catch (_: Exception) {
        null
    }

    private fun accessTokenFrom(body: String): String? {
        val response = try {
            responseObject(body)
        } catch (_: Exception) {
            return null
        }
        val token = try {
            response["session"]?.jsonObject?.get("access_token")?.jsonPrimitive?.contentOrNull
                ?: response["access_token"]?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            null
        }
        return token?.let(NetworkInputValidator::token)
    }

    private fun handleLicenseStatus(
        token: String,
        candidateDeviceId: String,
        body: String,
        requestStartedAt: Long
    ): Result<Boolean> {
        val status = parseLicenseStatus(body)
            ?: return Result.failure(ClientRequestException("استجابة حالة الترخيص غير صالحة"))
        if (!sessions.updateSubscriptionIfMatches(token, status)) return staleSessionFailure()
        // Every licence answer reaches the celebration layer, which celebrates what was gained.
        sessions.subscriptionSnapshot()?.let { s -> runCatching { subscriptionListener?.invoke(s) } }
        appUpdateRequired = status.minimumVersionCode?.let { it > BuildConfig.VERSION_CODE } == true
        appMinimumVersionCode = status.minimumVersionCode?.takeIf { it > BuildConfig.VERSION_CODE } ?: 0

        if (!status.state.canBindCandidateDevice) {
            app.sabbaq.Settings.subscriptionEndsAtMs = 1L
            sessions.invalidateLicenseIfMatches(token)
            return Result.failure(licenseStateFailure(status.state))
        }
        if (!sessions.bindDevice(token, candidateDeviceId)) return staleSessionFailure()

        return when (status.state) {
            LicenseState.PENDING, LicenseState.EXPIRED -> {
                app.sabbaq.Settings.subscriptionEndsAtMs = 1L
                sessions.invalidateLicenseIfMatches(token)
                Result.success(false)
            }
            LicenseState.ACTIVE, LicenseState.TRIAL -> {
                val valid = sessions.replaceLicenseIfMatches(
                    token = token,
                    status = status,
                    appVersionCode = BuildConfig.VERSION_CODE,
                    requestStartedAt = requestStartedAt
                ) ?: return staleSessionFailure()
                // Saved only from an answer the phone may run on (audit A4-02): an active account on a build below the
                // minimum keeps the saved period it had.
                if (valid) status.validUntil?.let { app.sabbaq.Settings.subscriptionEndsAtMs = it.toEpochMilli() }
                // H-04: the server's clock is the one trusted source that may move the tap gate's
                // newest-seen time back (a phone clock that was wrong and was then corrected).
                status.serverTime?.let {
                    app.sabbaq.Settings.newestSeenMs = it.toEpochMilli()
                    app.sabbaq.service.EngineGate.anchorServerTime(it.toEpochMilli())
                }
                if (valid) Result.success(true) else Result.failure(licenseResponseFailure(status))
            }
            else -> error("الحالة غير القابلة للربط فُحصت أعلاه")
        }
    }

    private fun parseLicenseStatus(body: String): LicenseStatus? {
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
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun JsonObject.instantOrNull(name: String): Instant? =
        this[name]?.jsonPrimitive?.contentOrNull?.let { raw ->
            // «Z» or an offset («+00:00», as PostgREST may write timestamptz): both read (audit A4-16).
            try {
                Instant.parse(raw)
            } catch (_: Exception) {
                runCatching { java.time.OffsetDateTime.parse(raw).toInstant() }.getOrNull()
            }
        }

    private fun licenseResponseFailure(status: LicenseStatus): ClientRequestException = when {
        status.minimumVersionCode == null || status.minimumVersionCode < 1 ->
            ClientRequestException("تعذر التحقق من اشتراكك الآن. حاول مجددًا.")
        BuildConfig.VERSION_CODE < status.minimumVersionCode ->
            ClientRequestException("يلزم تحديث التطبيق قبل استخدام الخدمة")
        status.serverTime == null || status.validUntil == null ->
            ClientRequestException("تعذر تأكيد مدة اشتراكك الآن. حاول مجددًا.")
        else -> ClientRequestException("الترخيص غير صالح أو انتهت صلاحيته")
    }

    private fun licenseStateFailure(state: LicenseState): LicenseStateException = when (state) {
        LicenseState.UNREGISTERED -> LicenseStateException(
            state,
            "حساب السائق غير مكتمل؛ أعد تسجيل الدخول أو تواصل مع الإدارة"
        )
        LicenseState.DEVICE_MISMATCH -> LicenseStateException(state, "الحساب مرتبط بجهاز آخر")
        LicenseState.BANNED, LicenseState.REJECTED ->
            LicenseStateException(state, "تم حظر أو رفض الحساب")
        else -> LicenseStateException(state, "اشتراكك غير متاح للاستخدام الآن. راجع صفحة حسابك.")
    }

    private fun responseObject(body: String): JsonObject {
        val element = try {
            json.parseToJsonElement(body)
        } catch (_: Exception) {
            throw ClientRequestException("تعذر إكمال هذه الخطوة. حاول مجددًا بعد قليل.")
        }
        return element.asResponseObject()
            ?: throw ClientRequestException("تعذر إكمال هذه الخطوة. حاول مجددًا بعد قليل.")
    }

    private fun JsonElement.asResponseObject(): JsonObject? = when (this) {
        is JsonObject -> this
        is JsonArray -> singleOrNull() as? JsonObject
        else -> null
    }

    private fun execute(request: Request, maxBytes: Int = MAX_RESPONSE_BYTES): HttpResponse = client.newCall(request).execute().use { response ->
        HttpResponse(code = response.code, body = readResponseBody(response.body, maxBytes), contentRange = response.header("Content-Range"))
    }

    private fun readResponseBody(body: ResponseBody?, maxBytes: Int): String {
        if (body == null) return ""
        if (body.contentLength() > maxBytes) {
            throw ResponseTooLargeException()
        }
        body.byteStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val bytesRead = input.read(buffer)
                if (bytesRead < 0) break
                if (output.size() + bytesRead > maxBytes) {
                    throw ResponseTooLargeException()
                }
                output.write(buffer, 0, bytesRead)
            }
            return output.toString(body.contentType()?.charset(Charsets.UTF_8)?.name() ?: Charsets.UTF_8.name())
        }
    }

    private fun httpFailure(operation: String, response: HttpResponse): Result<Nothing> {
        val providerCode = runCatching {
            json.parseToJsonElement(response.body).jsonObject["error_code"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val detail = serverErrorDetail(response.body)
        val message = CustomerErrorMessages.forResponse(response.code, providerCode, detail, operation)
        return Result.failure(ClientRequestException(message, response.code, providerCode, detail))
    }

    private fun serverErrorDetail(body: String): String? {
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

    private suspend fun <T> networkCall(block: () -> Result<T>): Result<T> = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ResponseTooLargeException) {
            Result.failure(ClientRequestException("تعذر إكمال هذه الخطوة. حاول مجددًا بعد قليل."))
        } catch (_: IOException) {
            Result.failure(ClientRequestException("تعذر الاتصال بالخدمة؛ تحقق من الشبكة وحاول لاحقًا", http = 0))
        } catch (error: ClientRequestException) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(ClientRequestException("تعذر إكمال العملية بسبب استجابة غير متوقعة"))
        }
    }

    private val loginReports = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastLoginReport = HashMap<String, Long>()

    /**
     * A failed sign-in step goes to the administration's «مشاكل الدخول» card (`report_login_failure`, 0054) without
     * a session: the step, the support code the driver saw, the status and Supabase's own words, never the number,
     * the code or a token. The same failure is sent once a minute at most; sending never delays or changes [this].
     */
    private fun <T> Result<T>.reportedAs(stage: String): Result<T> {
        val error = exceptionOrNull() ?: return this
        if (error is CancellationException) return this
        val request = error as? ClientRequestException
        val code = LoginFailureReport.code(error.message, request?.http ?: -1)
        val now = SystemClock.elapsedRealtime()
        synchronized(lastLoginReport) {
            val last = lastLoginReport["$stage/$code"]
            if (last != null && now - last < 60_000L) return this
            lastLoginReport["$stage/$code"] = now
        }
        val body = LoginFailureReport.body(stage, code, request?.http ?: -1, request?.providerCode, request?.detail,
            app.sabbaq.telemetry.TelemetryRepository.currentCorrelationId(), BuildConfig.VERSION_NAME,
            android.os.Build.MANUFACTURER, android.os.Build.VERSION.SDK_INT)
        loginReports.launch {
            runCatching { execute(requestBuilder(endpoint("rest/v1/rpc/report_login_failure")).post(body.toString().toRequestBody(jsonMediaType)).build()) }
        }
        return this
    }

    private fun <T> invalidInput(message: String): Result<T> = Result.failure(ClientRequestException(message))

    private fun <T> staleSessionFailure(): Result<T> =
        Result.failure(ClientRequestException("أعد تسجيل الدخول لإكمال هذه الخطوة."))

    private data class HttpResponse(val code: Int, val body: String, val contentRange: String? = null) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    /** [http] is the server's status (0: no answer, -1: refused on the phone); the rest is what Supabase said. */
    private class ClientRequestException(
        message: String,
        val http: Int = -1,
        val providerCode: String? = null,
        val detail: String? = null,
    ) : Exception(message)
    private class SessionExpiredException : Exception("انتهت الجلسة؛ جارٍ تجديدها")
    private class RefreshRefusedException : Exception("رفض الخادم تجديد الجلسة")
    private class ResponseTooLargeException : IOException()
}

/** تحقق محلي لا يكشف القيم الحساسة ولا يحوّلها إلى سجلات. */
/** طرق الدخول كما يعلنها `auth/v1/settings` العام. */
data class AuthProviders(val google: Boolean, val phone: Boolean)

internal object AuthSettingsParser {
    fun parse(body: String): AuthProviders? = runCatching {
        val external = Json.parseToJsonElement(body).jsonObject["external"]?.jsonObject ?: return null
        AuthProviders(
            google = external["google"]?.jsonPrimitive?.booleanOrNull == true,
            phone = external["phone"]?.jsonPrimitive?.booleanOrNull == true,
        )
    }.getOrNull()
}

/** يعرض ما يكفي ليتعرّف السائق على حسابه، دون كشف المعرّف كاملًا على الشاشة. */
internal object AccountIdentityMask {
    fun phone(raw: String?): String? {
        val digits = raw?.filter(Char::isDigit)?.takeIf { it.length >= 8 } ?: return null
        val local = if (digits.startsWith("966")) "0" + digits.drop(3) else digits
        return local.take(2) + "•".repeat(local.length - 5) + local.takeLast(3)
    }

    fun email(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val at = value.indexOf('@').takeIf { it > 0 && it == value.lastIndexOf('@') && it < value.length - 1 }
            ?: return null
        return value.first() + "•••" + value.substring(at)
    }
}

internal object NetworkInputValidator {
    fun baseUrl(raw: String): HttpUrl? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val url = value.toHttpUrlOrNull() ?: return null
        return url.takeIf {
            it.isHttps &&
                it.host.isNotBlank() &&
                it.username.isEmpty() &&
                it.password.isEmpty() &&
                it.querySize == 0 &&
                it.fragment == null
        }
    }

    fun token(raw: String?): String? = headerSecret(raw, 8 * 1024)

    fun headerSecret(raw: String?, maxLength: Int): String? = raw?.takeIf {
        it.length in 1..maxLength && it.none(::isHeaderControlCharacter) && it == it.trim()
    }

    fun email(raw: String): String? {
        val value = raw.trim()
        return value.takeIf {
            it.length in 3..254 && it.contains('@') && !it.any(::isControlCharacter)
        }
    }

    fun password(raw: String): String? = raw.takeIf { it.length in 1..(4 * 1024) }

    fun registrationName(raw: String): String? = normalizedText(raw, 160)

    fun phone(raw: String): String? = normalizedText(raw, 64)

    fun displayName(raw: String?): String? = raw?.let { normalizedText(it, 160) }

    fun googleWebClientId(raw: String?): String? = raw?.trim()?.takeIf {
        it.length in 1..512 && !it.any(::isControlCharacter)
    }

    /** يقبل كتابات سعودية مألوفة لكنه يخرج دائمًا E.164 السعودي فقط. */
    fun saudiE164(raw: String): String? {
        val compact = buildString {
            raw.trim().forEach { character ->
                when {
                    character in '0'..'9' || character == '+' -> append(character)
                    character in '\u0660'..'\u0669' -> append('0' + (character.code - '\u0660'.code))
                    character in '\u06f0'..'\u06f9' -> append('0' + (character.code - '\u06f0'.code))
                    character.isWhitespace() || character == '-' || character == '(' || character == ')' -> Unit
                    else -> return null
                }
            }
        }
        val national = when {
            SAUDI_E164.matches(compact) -> return compact
            SAUDI_INTL_PREFIX.matches(compact) -> compact.substring(2)
            SAUDI_COUNTRY_PREFIX.matches(compact) -> compact
            SAUDI_LOCAL_PREFIX.matches(compact) -> "966${compact.substring(1)}"
            SAUDI_BARE_PREFIX.matches(compact) -> "966$compact"
            else -> return null
        }
        return "+$national".takeIf(SAUDI_E164::matches)
    }

    /** A Saudi (+9665…) or Jordanian (+9627[789]…) mobile in E.164, the numbers the phone sign-in accepts (0060). */
    fun mobileE164(raw: String): String? {
        saudiE164(raw)?.let { return it }
        val compact = buildString {
            raw.trim().forEach { character ->
                when {
                    character in '0'..'9' || character == '+' -> append(character)
                    character in '٠'..'٩' -> append('0' + (character.code - '٠'.code))
                    character in '۰'..'۹' -> append('0' + (character.code - '۰'.code))
                    character.isWhitespace() || character == '-' || character == '(' || character == ')' -> Unit
                    else -> return null
                }
            }
        }
        val national = when {
            JORDAN_E164.matches(compact) -> return compact
            compact.startsWith("00962") -> compact.substring(2)
            compact.startsWith("962") -> compact
            compact.startsWith("07") -> "962${compact.substring(1)}"
            else -> return null
        }
        return "+$national".takeIf(JORDAN_E164::matches)
    }

    /** يطبع الأرقام العربية إلى ASCII ويرفض أي مسافة/محرف غير الرقم. */
    fun otpCode(raw: String): String? {
        val normalized = buildString {
            raw.trim().forEach { character ->
                when {
                    character in '0'..'9' -> append(character)
                    character in '\u0660'..'\u0669' -> append('0' + (character.code - '\u0660'.code))
                    character in '\u06f0'..'\u06f9' -> append('0' + (character.code - '\u06f0'.code))
                    else -> return null
                }
            }
        }
        return normalized.takeIf(OTP_CODE::matches)
    }

    fun httpsUrl(raw: String): Boolean {
        if (raw.length > 2_048 || raw.any(::isControlCharacter)) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        return url.isHttps && url.host.isNotBlank() && url.username.isEmpty() && url.password.isEmpty()
    }

    fun deviceId(raw: String?): String? = raw?.let { value ->
        val normalized = value.trim()
        normalized.takeIf {
            it.toByteArray(Charsets.UTF_8).size in 16..256 && !it.any(::isControlCharacter)
        }
    }

    fun activationCode(raw: String): String? = normalizedText(raw, 128)?.uppercase(Locale.ROOT)

    private fun normalizedText(raw: String, maxLength: Int): String? {
        val value = raw.trim()
        return value.takeIf { it.length in 1..maxLength && !it.any(::isControlCharacter) }
    }

    private fun isHeaderControlCharacter(character: Char): Boolean =
        character.code < 0x20 || character.code == 0x7f

    private fun isControlCharacter(character: Char): Boolean = character.code < 0x20 || character.code == 0x7f

    private val SAUDI_E164 = Regex("^\\+9665\\d{8}$")
    private val SAUDI_INTL_PREFIX = Regex("^009665\\d{8}$")
    private val SAUDI_COUNTRY_PREFIX = Regex("^9665\\d{8}$")
    private val SAUDI_LOCAL_PREFIX = Regex("^05\\d{8}$")
    private val SAUDI_BARE_PREFIX = Regex("^5\\d{8}$")
    private val JORDAN_E164 = Regex("^\\+9627[789]\\d{7}$")
    private val OTP_CODE = Regex("^\\d{6}$")
}

/** قيمة عابرة فقط: Google يتلقى SHA-256 hex وSupabase يتلقى الأصل لمطابقة nonce. */
internal data class GoogleNonceValue(val raw: String, val sha256: String)

internal object GoogleNonce {
    private val secureRandom = SecureRandom()

    fun create(): GoogleNonceValue {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        val raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return GoogleNonceValue(raw = raw, sha256 = sha256Hex(raw))
    }

    internal fun sha256Hex(raw: String): String = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

/** جلسة ومهلة ترخيص محميتان بالقفل نفسه، ولا تُحفظان خارج الذاكرة. */
internal class AuthSessionStore(
    private val clock: MonotonicClock = MonotonicClock { android.os.SystemClock.elapsedRealtime() }
) {
    private val lock = Any()
    private val licenseLease = LicenseLease(clock)
    private var generation = 0L
    private var session: SessionSnapshot? = null
    private var pendingPhoneOtp: PendingPhoneOtp? = null
    private var subscriptionSnapshot: SubscriptionSnapshot? = null

    fun beginAuthentication(): Long = synchronized(lock) {
        generation += 1
        session = null
        pendingPhoneOtp = null
        subscriptionSnapshot = null
        licenseLease.invalidate()
        generation
    }

    fun activate(attempt: Long, token: String): Boolean = synchronized(lock) {
        if (attempt != generation || session != null) return false
        session = SessionSnapshot(generation = generation, token = token, deviceId = null)
        pendingPhoneOtp = null
        subscriptionSnapshot = null
        licenseLease.invalidate()
        true
    }

    fun snapshot(): SessionSnapshot? = synchronized(lock) { session }

    fun isCurrentToken(token: String): Boolean = synchronized(lock) { session?.token == token }

    fun markPhoneOtpRequested(attempt: Long, phone: String): Boolean = synchronized(lock) {
        if (attempt != generation || session != null) return false
        pendingPhoneOtp = PendingPhoneOtp(attempt, phone)
        true
    }

    fun phoneOtpAttempt(phone: String): Long? = synchronized(lock) {
        pendingPhoneOtp?.takeIf { it.phone == phone && it.generation == generation }?.generation
    }

    fun monotonicNow(): Long = clock.nowMillis()

    fun hasValidLicense(): Boolean = synchronized(lock) { licenseLease.isValid() }

    fun subscriptionSnapshot(): SubscriptionSnapshot? = synchronized(lock) { subscriptionSnapshot }

    fun bindDevice(token: String, deviceId: String): Boolean = synchronized(lock) {
        val current = session ?: return false
        if (current.token != token) return false
        // The same device again (every periodic check) keeps the lease: only a new device waits for its answer
        // (audit A4-10: each check opened a moment with no valid licence).
        if (current.deviceId != deviceId) {
            session = current.copy(deviceId = deviceId)
            licenseLease.invalidate()
        }
        true
    }

    /** null تعني أن الجلسة تغيّرت قبل تطبيق الاستجابة. */
    fun replaceLicenseIfMatches(
        token: String,
        status: LicenseStatus,
        appVersionCode: Int,
        requestStartedAt: Long
    ): Boolean? = synchronized(lock) {
        if (session?.token != token) return@synchronized null
        licenseLease.replace(status, appVersionCode, requestStartedAt)
    }

    fun updateSubscriptionIfMatches(token: String, status: LicenseStatus): Boolean = synchronized(lock) {
        if (session?.token != token) return false
        subscriptionSnapshot = status.toSubscriptionSnapshot()
        true
    }

    fun invalidateLicenseIfMatches(token: String): Boolean = synchronized(lock) {
        if (session?.token != token) return@synchronized false
        licenseLease.invalidate()
        true
    }

    /** Renewed access token for the same session: device binding and license lease are kept. */
    fun replaceToken(oldToken: String, newToken: String): Boolean = synchronized(lock) {
        val current = session ?: return false
        if (current.token != oldToken) return false
        session = current.copy(token = newToken)
        true
    }

    /** True when [token]'s session was the one signed in, and is cleared now. */
    fun clearIfMatches(token: String): Boolean = synchronized(lock) {
        if (session?.token != token) return@synchronized false
        licenseLease.invalidate()
        session = null
        pendingPhoneOtp = null
        subscriptionSnapshot = null
        true
    }

    /** Bumped by every sign-in attempt and sign-out: what began before a change must not act after it. */
    fun generation(): Long = synchronized(lock) { generation }

    fun clear() = synchronized(lock) {
        generation += 1
        licenseLease.invalidate()
        session = null
        pendingPhoneOtp = null
        subscriptionSnapshot = null
    }

    private data class PendingPhoneOtp(val generation: Long, val phone: String)
}

internal data class SessionSnapshot(
    val generation: Long,
    val token: String,
    val deviceId: String?
)

private fun LicenseStatus.toSubscriptionSnapshot(): SubscriptionSnapshot = SubscriptionSnapshot(
    state = state,
    serverTime = serverTime,
    validUntil = validUntil,
    trialUntil = trialUntil,
    proUntil = proUntil,
    trialEligible = trialEligible,
    trialEnabled = trialEnabled,
    trialDays = trialDays,
    confirmedAccepts = confirmedAccepts,
)
