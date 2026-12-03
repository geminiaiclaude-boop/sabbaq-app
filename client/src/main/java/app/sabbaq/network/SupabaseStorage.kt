package app.sabbaq.network

import app.sabbaq.network.SupabaseClient.FeatureException
import app.sabbaq.network.SupabaseClient.FeatureFailure
import app.sabbaq.network.SessionExpiredException
import app.sabbaq.support.SupportConversation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * The storage calls of the signed-in account (Gemini 279 #68: SupabaseClient was one 1,950-line object): receipt photos,
 * support photos and voice notes, and the cleanup of a driver's folders. The session, the renewal and the transport are
 * SupabaseClient's; SupabaseClient keeps the public names and hands them here.
 */
internal object SupabaseStorage {
    /**
     * Uploads a receipt photo (JPEG, at most 2 MB) into the driver's own folder of the private
     * «receipts» bucket (0029) and returns its path for the payment request.
     */
    suspend fun uploadReceipt(jpeg: ByteArray): Result<String> {
        if (jpeg.isEmpty() || jpeg.size > SupabaseClient.MAX_RECEIPT_BYTES) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        val folder = SupabaseClient.accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        val path = "$folder/${java.util.UUID.randomUUID()}.jpg"
        val body = jpeg.toRequestBody("image/jpeg".toMediaType())
        return SupabaseClient.featureCall({ token ->
            SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/receipts/$path"))
                .header("Authorization", "Bearer $token").header("x-upsert", "false").post(body).build()
        }) { response -> if (response.isSuccessful) Result.success(path) else Result.failure(FeatureException.fromStatus(response.code)) }
    }

    /**
     * Deletes every receipt photo in the driver's own folder; called before the account is deleted,
     * since deleting database rows does not remove stored files. Success when there is none.
     */
    suspend fun deleteMyReceipts(): Result<Unit> = deleteMyFiles("receipts", SupabaseClient.RECEIPT_PATH)

    /**
     * Deletes one receipt photo of the driver's own folder that no payment request uses (a photo replaced or removed
     * before sending, ReceiptOnce). A path outside the signed-in account's folder is refused here.
     */
    suspend fun deleteReceipt(path: String): Result<Unit> {
        val folder = SupabaseClient.accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        if (!SupabaseClient.RECEIPT_PATH.matches(path) || !path.startsWith("$folder/")) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return SupabaseClient.featureCall({ token ->
            SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/receipts/$path")).header("Authorization", "Bearer $token").delete().build()
        }) { response ->
            // Already gone is the outcome asked for.
            if (response.isSuccessful || response.code == 404) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code))
        }
    }

    /**
     * Uploads the driver's support photo (JPEG) or voice note (AAC in MP4) into their own folder of the private «support»
     * bucket (0033) and returns its path for the message (audit 23 C-03: the folder was the caller's to choose).
     */
    suspend fun uploadSupportFile(bytes: ByteArray, audio: Boolean): Result<String> {
        val folder = SupabaseClient.accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        return uploadSupportObject(folder, bytes, audio)
    }

    /**
     * The same upload into [folder], which the bucket's policy decides the account may write (0033, 0124): the
     * administration app's into a driver's folder goes through here, the drivers' app never names one.
     */
    suspend fun uploadSupportObject(folder: String, bytes: ByteArray, audio: Boolean): Result<String> {
        if (bytes.isEmpty() || bytes.size > SupabaseClient.MAX_SUPPORT_BYTES || !SupabaseClient.RECEIPT_FOLDER.matches(folder)) {
            return Result.failure(FeatureException(FeatureFailure.REJECTED))
        }
        val path = "$folder/${java.util.UUID.randomUUID()}.${if (audio) "m4a" else "jpg"}"
        val body = bytes.toRequestBody((if (audio) "audio/mp4" else "image/jpeg").toMediaType())
        return SupabaseClient.featureCall({ token ->
            SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/support/$path"))
                .header("Authorization", "Bearer $token").header("x-upsert", "false").post(body).build()
        }) { response -> if (response.isSuccessful) Result.success(path) else Result.failure(FeatureException.fromStatus(response.code)) }
    }

    /** A photo or voice note of a support conversation: the driver's own, or any for the administration. */
    suspend fun downloadSupportFile(path: String): Result<ByteArray> {
        if (!SupportConversation.FILE_PATH.matches(path)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        return downloadObject("support", path, if (path.endsWith(".m4a")) "audio/mp4" else "image/jpeg", SupabaseClient.MAX_SUPPORT_BYTES)
    }

    /** Deletes some of the driver's own support files (a message dropped after its file was uploaded). */
    suspend fun deleteSupportFiles(paths: List<String>): Result<Unit> {
        val folder = SupabaseClient.accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        val own = paths.filter { SupportConversation.FILE_PATH.matches(it) && it.startsWith("$folder/") }
        if (own.isEmpty()) return Result.success(Unit)
        val deleteBody = buildJsonObject { put("prefixes", JsonArray(own.map { JsonPrimitive(it) })) }.toString().toRequestBody(SupabaseClient.jsonMediaType)
        return SupabaseClient.featureCall({ token ->
            SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/support")).header("Authorization", "Bearer $token").delete(deleteBody).build()
        }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
    }

    /** Deletes the driver's support photos and voice notes; called before the account is deleted. */
    suspend fun deleteMySupportFiles(): Result<Unit> = deleteMyFiles("support", SupportConversation.FILE_PATH)

    /**
     * Deletes every file in the driver's own folder of [bucket] whose path matches [pattern]; stored
     * files do not go with the account's rows. Lists in pages of 100 until the folder is empty.
     */
    private suspend fun deleteMyFiles(bucket: String, pattern: Regex): Result<Unit> {
        val folder = SupabaseClient.accountId() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
        return deleteFolderFiles(bucket, folder, pattern)
    }

    /**
     * Deletes [paths] from [bucket], a hundred per request; the server's storage policies decide what this account may
     * delete. The administration app's file cleanup uses it (audit 18 H3: its functions left the shared code).
     */
    suspend fun deleteStorageObjects(bucket: String, paths: List<String>): Result<Unit> {
        if (!SupabaseClient.BUCKET.matches(bucket)) return Result.failure(FeatureException(FeatureFailure.REJECTED))
        for (chunk in paths.chunked(100)) {
            val deleteBody = buildJsonObject { put("prefixes", JsonArray(chunk.map { JsonPrimitive(it) })) }.toString().toRequestBody(SupabaseClient.jsonMediaType)
            SupabaseClient.featureCall({ token ->
                SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/$bucket")).header("Authorization", "Bearer $token").delete(deleteBody).build()
            }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
                .onFailure { return Result.failure(it) }
        }
        return Result.success(Unit)
    }

    /** Every file of [folder] in [bucket] whose path matches [pattern], deleted page by page (the storage policies decide). */
    suspend fun deleteStorageFolder(bucket: String, folder: String, pattern: Regex): Result<Unit> = deleteFolderFiles(bucket, folder, pattern)

    private suspend fun deleteFolderFiles(bucket: String, folder: String, pattern: Regex): Result<Unit> {
        // Entries kept (not ours to delete) stay at the head of the listing: the next page starts past them, and the
        // listing ends on its own count, not on how many matched (audit A4-04).
        // Pages of 100 (audit 03 H-04): a page of 1000 entries passed the 256 KB answer bound past ~450 files and the
        // deletion failed whole; each page is deleted in one request of at most 100 paths, as the orphan sweep does.
        var offset = 0
        repeat(FOLDER_PAGES) {
            val listBody = buildJsonObject { put("prefix", folder); put("limit", FOLDER_PAGE); put("offset", offset) }.toString().toRequestBody(SupabaseClient.jsonMediaType)
            val page = SupabaseClient.featureCall({ token -> SupabaseClient.authenticatedRequest(SupabaseClient.endpoint("storage/v1/object/list/$bucket"), token, listBody) }) { response ->
                when {
                    response.code == 400 || response.code == 404 -> Result.success(0 to emptyList<String>())
                    !response.isSuccessful -> Result.failure(FeatureException.fromStatus(response.code))
                    else -> runCatching {
                        val raw = (SupabaseClient.json.parseToJsonElement(response.body) as? JsonArray).orEmpty()
                        raw.size to raw.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
                            .map { "$folder/$it" }.filter { pattern.matches(it) }
                    }
                }
            }.getOrElse { return Result.failure(it) }
            val (rawCount, names) = page
            offset += rawCount - names.size
            if (names.isEmpty()) {
                if (rawCount < FOLDER_PAGE) return Result.success(Unit)
                return@repeat
            }
            val deleteBody = buildJsonObject { put("prefixes", JsonArray(names.map { JsonPrimitive(it) })) }.toString().toRequestBody(SupabaseClient.jsonMediaType)
            SupabaseClient.featureCall({ token ->
                SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/$bucket")).header("Authorization", "Bearer $token").delete(deleteBody).build()
            }) { response -> if (response.isSuccessful) Result.success(Unit) else Result.failure(FeatureException.fromStatus(response.code)) }
                .onFailure { return Result.failure(it) }
            if (rawCount < FOLDER_PAGE) return Result.success(Unit)
        }
        return Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
    }

    private const val FOLDER_PAGE = 100
    private const val FOLDER_PAGES = 500

    /** One private object, read in chunks and refused past [maxBytes]. */
    internal suspend fun downloadObject(bucket: String, path: String, accept: String, maxBytes: Int): Result<ByteArray> {
        SupabaseClient.renewIfDue()
        // A 401 renews the token once and asks again, as every other call does (audit 03 M-01: a receipt or a voice note
        // failed an hour after sign-in while the refresh token was good).
        repeat(2) { attempt ->
            val session = SupabaseClient.sessions.snapshot() ?: return Result.failure(FeatureException(FeatureFailure.SESSION))
            val result = withContext(Dispatchers.IO) {
                try {
                    // Built here: a bad address fails this call, it never throws out of it.
                    val request = SupabaseClient.requestBuilder(SupabaseClient.endpoint("storage/v1/object/authenticated/$bucket/$path"))
                        .header("Authorization", "Bearer ${session.token}").header("Accept", accept).get().build()
                    SupabaseClient.client.newCall(request).execute().use { response ->
                        val body = response.body
                        when {
                            response.code == 401 -> Result.failure(SessionExpiredException())
                            !response.isSuccessful -> Result.failure(FeatureException.fromStatus(response.code))
                            body == null || body.contentLength() > maxBytes -> Result.failure(FeatureException(FeatureFailure.REJECTED))
                            else -> {
                                // InputStream.readNBytes needs Android 13; read in chunks, never a byte past the limit.
                                var tooLarge = false
                                val bytes = body.byteStream().use { input ->
                                    val out = ByteArrayOutputStream()
                                    val buffer = ByteArray(16 * 1024)
                                    while (true) {
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        if (out.size() + n > maxBytes) { tooLarge = true; break }
                                        out.write(buffer, 0, n)
                                    }
                                    out.toByteArray()
                                }
                                if (tooLarge) Result.failure(FeatureException(FeatureFailure.REJECTED)) else Result.success(bytes)
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    Result.failure(FeatureException(FeatureFailure.OFFLINE))
                } catch (_: Exception) {
                    Result.failure(FeatureException(FeatureFailure.UNAVAILABLE))
                }
            }
            if (result.exceptionOrNull() !is SessionExpiredException) return result
            if (attempt > 0 || SupabaseClient.refreshToken == null || !SupabaseClient.renewAccessToken()) return Result.failure(FeatureException(FeatureFailure.SESSION))
        }
        return Result.failure(FeatureException(FeatureFailure.SESSION))
    }
}
