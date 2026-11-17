package app.sabbaq.fleet

import android.content.Context
import app.sabbaq.BuildConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.remote.EngineCodeSignature
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The remote engine's package on the phone (docs/REMOTE_ENGINE_CODE.md): downloaded once per version, kept in the app's
 * own files so it runs offline and from the first screen after a restart, and never used unless its SHA-256 is the one
 * the policy names and the publisher's key signed it ([EngineCodeSignature]). A package that fails is deleted.
 */
object RemoteEngineStore {
    private const val DIR = "engine_code"
    /** The engine compiled to JavaScript is a few megabytes; anything far larger is not ours. */
    private const val MAX_BYTES = 12L * 1024 * 1024
    private val client by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    private fun file(context: Context, ref: EnginePolicy.EngineCodeRef) = File(File(context.filesDir, DIR), "engine_${ref.version}_${ref.sha256.take(16)}.js")

    /** The verified package's bytes, from the phone or downloaded now; null with the reason when it cannot be used. */
    fun fetch(context: Context, ref: EnginePolicy.EngineCodeRef): Pair<ByteArray?, String?> {
        val cached = file(context, ref)
        if (cached.isFile) {
            val bytes = runCatching { cached.readBytes() }.getOrNull()
            if (bytes != null && verify(bytes, ref) == null) return bytes to null
            cached.delete()
        }
        val bytes = runCatching {
            client.newCall(Request.Builder().url(ref.url).build()).execute().use { response ->
                if (!response.isSuccessful) return null to "http_${response.code}"
                val body = response.body ?: return null to "empty"
                if (body.contentLength() > MAX_BYTES) return null to "too_large"
                body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        total += n; if (total > MAX_BYTES) return null to "too_large"
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }
        }.getOrElse { return null to "network" }
        verify(bytes, ref)?.let { return null to it }
        runCatching {
            cached.parentFile?.mkdirs()
            val tmp = File(cached.parentFile, cached.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(cached)) tmp.delete()
            // Older versions' packages go: one engine at a time on the phone.
            cached.parentFile?.listFiles()?.filter { it != cached }?.forEach { it.delete() }
        }
        return bytes to null
    }

    private fun verify(bytes: ByteArray, ref: EnginePolicy.EngineCodeRef): String? =
        EngineCodeSignature.problem(bytes, ref.version, ref.api, ref.sha256, ref.sig, BuildConfig.ENGINE_CODE_PUBLIC_KEY)
}
