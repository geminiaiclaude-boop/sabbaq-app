package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient
import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.support.SupportConversation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The administration's stored files (0035, 0039, 0085, 0114): a receipt or support file deleted, a driver's files before
 * the account goes, and the daily orphan sweeps. Here, not in the drivers' shared code (audit 18 H3); the shared client
 * only carries neutral storage calls the server's policies decide.
 */
object AdminFiles {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * A receipt photo ([kind] "receipt", [id] the payment request) or a support photo / voice note ("support_image" /
     * "support_audio", [id] the message). The row forgets its path first, then the object goes (audit A6-04); repeating
     * after a failure is safe, since deleting an object that is already gone succeeds.
     */
    suspend fun deleteFile(kind: String, id: String, path: String): Result<Unit> {
        val bucket = if (kind == "receipt") "receipts" else "support"
        val pattern = if (kind == "receipt") SupabaseClient.receiptPath else SupportConversation.FILE_PATH
        if (kind !in setOf("receipt", "support_image", "support_audio") || !pattern.matches(path)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        val body = SupabaseClient.adminRpc("admin_clear_file", buildJsonObject { put("p_kind", kind); put("p_id", id) }).getOrElse { return Result.failure(it) }
        val ok = runCatching { (json.parseToJsonElement(body) as JsonObject)["ok"]?.jsonPrimitive?.booleanOrNull }.getOrNull() == true
        if (!ok) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        // A file left by a failed delete is no row's, so the daily orphan cleanup takes it.
        SupabaseClient.deleteStorageObjects(bucket, listOf(path))
        return Result.success(Unit)
    }

    /** A driver's receipts and support files, before the account is deleted (0039). */
    suspend fun deleteDriverFiles(driverId: String): Result<Unit> {
        SupabaseClient.deleteStorageFolder("receipts", driverId, SupabaseClient.receiptPath).onFailure { return Result.failure(it) }
        return SupabaseClient.deleteStorageFolder("support", driverId, SupportConversation.FILE_PATH)
    }

    /** Support files no message names any more (0085); the number deleted. Only support-shaped paths are ever deleted. */
    suspend fun deleteSupportOrphans(): Result<Int> = deleteOrphans("admin_support_orphans", "support", SupportConversation.FILE_PATH)

    /** Receipt photos no transfer request names, older than a day (0114). Only receipt-shaped names are ever deleted. */
    suspend fun deleteReceiptOrphans(): Result<Int> = deleteOrphans("admin_receipt_orphans", "receipts", SupabaseClient.receiptPath)

    /** The paths in an orphan listing that match [pattern]; anything else in the answer is ignored, never deleted. */
    fun orphanPaths(body: String, pattern: Regex): List<String> =
        runCatching { (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
            .getOrDefault(emptyList()).filter { pattern.matches(it) }.distinct()

    fun receiptOrphanPaths(body: String): List<String> = orphanPaths(body, SupabaseClient.receiptPath)

    private suspend fun deleteOrphans(function: String, bucket: String, pattern: Regex): Result<Int> {
        val body = SupabaseClient.adminRpc(function, buildJsonObject { put("p_limit", 500) }).getOrElse { return Result.failure(it) }
        val paths = orphanPaths(body, pattern)
        SupabaseClient.deleteStorageObjects(bucket, paths).onFailure { return Result.failure(it) }
        return Result.success(paths.size)
    }
}
