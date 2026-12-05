package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The administration's network, in the administration app only (audit 23 C-05): its RPCs, its table reads, its access
 * check and the receipts, on the shared client's neutral transport. The drivers' app holds none of it, so nothing of the
 * administration is compiled, kept by R8 or shipped in the drivers' APK.
 */
object AdminNetwork {
    private val json = Json { ignoreUnknownKeys = true }
    /** An administration function or table: the names the server's require_admin() guards. */
    private val ADMIN_NAME = Regex("^[a-z_]{3,48}$")
    private val RECEIPT_PATH = Regex("""^[0-9a-f-]{36}/[0-9a-f-]{36}\.jpg$""")
    private const val MAX_RECEIPT_BYTES = 2 * 1024 * 1024

    /** An administration RPC; the server's require_admin() decides, the body comes back raw for the repository. */
    suspend fun adminRpc(function: String, body: JsonObject = buildJsonObject { }): Result<String> {
        if (!ADMIN_NAME.matches(function)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.rpcRaw(function, body, SupabaseClient.LARGE_RESPONSE_BYTES)
    }

    /** A read of an administration-visible table, with the exact count when asked so a capped page never passes for all. */
    suspend fun adminRead(table: String, select: String, order: String, limit: Int, offset: Int = 0,
                          filters: Map<String, String> = emptyMap(), exactCount: Boolean = false): Result<SupabaseClient.TablePage> =
        SupabaseClient.readTable(table, select, order, limit, offset, filters, exactCount)

    /**
     * Whether the signed-in account is an administrator now; an answer for a session that changed meanwhile is a session
     * failure, never another account's yes.
     */
    suspend fun access(): Result<Boolean> {
        val generation = SupabaseClient.sessionGeneration() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        return adminRpc("is_admin").mapCatching { body ->
            if (SupabaseClient.sessionGeneration() != generation) throw FeatureException(FeatureFailure.SESSION)
            json.parseToJsonElement(body).jsonPrimitive.booleanOrNull ?: throw FeatureException(FeatureFailure.UNAVAILABLE)
        }
    }

    /** The sign-in's own check: is the account of this just-issued [token] an administrator. */
    suspend fun isAdminToken(token: String): Result<Boolean> = SupabaseClient.rpcBooleanWithToken("is_admin", token)

    /** A receipt photo (the bucket's policy lets only administrators read others'). */
    suspend fun downloadReceipt(path: String): Result<ByteArray> {
        if (!RECEIPT_PATH.matches(path)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.downloadPrivateObject("receipts", path, "image/jpeg", MAX_RECEIPT_BYTES)
    }
}
