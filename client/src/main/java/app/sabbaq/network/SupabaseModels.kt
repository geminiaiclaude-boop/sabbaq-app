package app.sabbaq.network

import app.sabbaq.network.SupabaseWire.parsePublicOffer
import app.sabbaq.network.SupabaseWire.parseLicenseStatus
import app.sabbaq.network.SupabaseWire.licenseResponseFailure
import app.sabbaq.network.SupabaseWire.licenseStateFailure
import app.sabbaq.network.SupabaseWire.responseObject
import app.sabbaq.network.SupabaseWire.serverErrorDetail
import app.sabbaq.network.SupabaseWire.httpFailure
import app.sabbaq.network.SupabaseWire.HttpResponse
import app.sabbaq.network.SupabaseWire.ClientRequestException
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
