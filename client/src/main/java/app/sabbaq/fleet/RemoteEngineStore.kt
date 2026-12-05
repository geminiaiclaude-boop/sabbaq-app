package app.sabbaq.fleet

import android.content.Context
import app.sabbaq.BuildConfig
import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.remote.EngineCodeSignature
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * The remote engine's package on the phone (docs/REMOTE_ENGINE_CODE.md): downloaded once per version, kept in the app's
 * own files so it runs offline and from the first screen after a restart, and never used unless its SHA-256 is the one
 * the policy names and the publisher's key signed it ([EngineCodeSignature]). A package that fails is deleted.
 *
 * The package streams to its file and is checked as it streams (audit 10 UPG-08): no copy of its megabytes is held in
 * memory to check it, and the sandbox reads it from the file where the WebView can. The package that last ran well stays
 * on the phone until a newer one has loaded and passed its self-test ([keepOnly], audit 10 UPG-09).
 */
object RemoteEngineStore {
    private const val DIR = "engine_code"
    /** The engine compiled to JavaScript is a few megabytes; anything far larger is not ours. */
    private const val MAX_BYTES = 12L * 1024 * 1024
    // No redirect is followed: the package comes from Sabbaq's own storage or not at all (audit A2-02).
    private val client by lazy {
        // A whole-call limit too (audit 03 M-03): a link trickling bytes held the one loader thread without end.
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(3, TimeUnit.MINUTES)
            .followRedirects(false).followSslRedirects(false).build()
    }

    /** Where a package may come from: the public «engine» bucket of this app's backend, under the publisher's file name. */
    private val origin: String get() = BuildConfig.SUPABASE_URL.trimEnd('/') + "/storage/v1/object/public/engine/"
    private val PACKAGE_NAME = Regex("^engine_[0-9]{1,7}_[0-9a-f]{16}\\.js$")

    /** Null when [url] is a package link of Sabbaq's own storage; a broken-into server cannot send the fleet elsewhere. */
    fun originProblem(url: String, origin: String = this.origin): String? =
        if (origin.startsWith("https://") && url.startsWith(origin) && PACKAGE_NAME.matches(url.removePrefix(origin))) null else "origin"

    private fun dir(context: Context) = File(context.filesDir, DIR)
    private fun file(context: Context, ref: EnginePolicy.EngineCodeRef) = File(dir(context), name(ref))

    /** The package's file name on the phone: its version and digest, as the publisher names it. */
    fun name(ref: EnginePolicy.EngineCodeRef) = "engine_${ref.version}_${ref.sha256.take(16)}.js"

    /** The verified package's file, from the phone or downloaded now; null with the reason when it cannot be used. */
    fun fetchFile(context: Context, ref: EnginePolicy.EngineCodeRef): Pair<File?, String?> {
        val cached = file(context, ref)
        if (cached.isFile) {
            val digest = runCatching { cached.inputStream().use { digestOf(it, MAX_BYTES) } }.getOrNull()
            if (digest != null && verify(digest, ref) == null) return cached to null
            cached.delete()
        }
        originProblem(ref.url)?.let { return null to it }
        val target = dir(context).apply { mkdirs() }
        // Its own name per download: a download cut by a restart never leaves half a file under the name another reads.
        val tmp = runCatching { File.createTempFile("eng_", ".tmp", target) }.getOrElse { return null to "storage" }
        try {
            val problem = runCatching {
                client.newCall(Request.Builder().url(ref.url).build()).execute().use { response ->
                    if (!response.isSuccessful) return@runCatching "http_${response.code}"
                    val body = response.body ?: return@runCatching "empty"
                    if (body.contentLength() > MAX_BYTES) return@runCatching "too_large"
                    val digest = body.byteStream().use { input ->
                        java.io.FileOutputStream(tmp).use { out ->
                            digestOf(input, MAX_BYTES) { buf, n -> out.write(buf, 0, n) }.also { out.fd.sync() }
                        }
                    } ?: return@runCatching "too_large"
                    verify(digest, ref)
                }
            }.getOrElse { "network" }
            if (problem != null) return null to problem
            if (!tmp.renameTo(cached)) return null to "storage"
            return cached to null
        } finally {
            tmp.delete()
        }
    }

    /**
     * The SHA-256 of [input] as it is read, each chunk handed to [sink] too; null past [max] bytes. 64 KB at a time: the
     * memory a check takes is the buffer, not the package.
     */
    internal fun digestOf(input: InputStream, max: Long, sink: (ByteArray, Int) -> Unit = { _, _ -> }): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf); if (n < 0) break
            total += n; if (total > max) return null
            md.update(buf, 0, n)
            sink(buf, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Once a package passed its self-test: it and the one that ran before it ([previous]) are kept, every other file
     * goes. The previous one is the package the policy goes back to when the new one is withdrawn, and it then loads at
     * once even with no network.
     */
    fun keepOnly(context: Context, current: EnginePolicy.EngineCodeRef, previous: EnginePolicy.EngineCodeRef?) {
        val keep = setOfNotNull(name(current), previous?.let(::name))
        runCatching { dir(context).listFiles()?.filter { it.name !in keep }?.forEach { it.delete() } }
    }

    private fun verify(digest: String, ref: EnginePolicy.EngineCodeRef): String? =
        EngineCodeSignature.problemOfDigest(digest, ref.version, ref.api, ref.mode, ref.sha256, ref.sig, BuildConfig.ENGINE_CODE_PUBLIC_KEY)
}
