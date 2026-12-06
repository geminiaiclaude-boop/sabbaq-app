package app.sabbaq.fleet

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import app.sabbaq.core.AppRelease
import app.sabbaq.ui.PublicLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Runs one block at a time; a call made while one runs gets [run]'s busy answer at once instead of a second run. */
class SingleRun {
    private val mutex = kotlinx.coroutines.sync.Mutex()
    val busy: Boolean get() = mutex.isLocked

    suspend fun <T> run(busy: T, block: suspend () -> T): T {
        if (!mutex.tryLock()) return busy
        try { return block() } finally { mutex.unlock() }
    }

    /** [block] now, on the caller's thread, only while no run holds the lock; false when one does. */
    fun runNow(block: () -> Unit): Boolean {
        if (!mutex.tryLock()) return false
        try { block() } finally { mutex.unlock() }
        return true
    }
}

/**
 * Installs the published release: downloads the APK, checks its size, SHA-256, package name,
 * version code and that it is signed with the same certificate as the installed app, then hands
 * it to Android's installer (the driver confirms).
 */
object ApkUpdater {
    sealed interface State {
        data object Idle : State
        data class Downloading(val percent: Int) : State
        data class Ready(val file: File, val code: Long) : State
        data class Failed(val reason: String) : State
    }

    private val state = MutableStateFlow<State>(State.Idle)
    val progress: StateFlow<State> = state.asStateFlow()

    // No redirect is followed: the file comes from the address checked (audit A4-03), within a whole-call limit.
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES).followRedirects(false).followSslRedirects(false).build()
    }

    /**
     * The release file's address: Sabbaq's own storage (the project's «releases» bucket, docs/RELEASE_RUNBOOK.md), never
     * another host a changed setting could point at (audit A4-03).
     */
    internal fun trustedUrl(url: String, supabaseUrl: String = app.sabbaq.BuildConfig.SUPABASE_URL): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        val base = supabaseUrl.toHttpUrlOrNull() ?: return false
        // The segments themselves, the file name plain (audit 03 H-07): an encoded «%2e%2e» or «%2f» passed a prefix check
        // on the encoded path, and no user, query or fragment is part of a release address.
        return u.isHttps && u.host == base.host && u.port == base.port &&
            u.username.isEmpty() && u.password.isEmpty() && u.query == null && u.fragment == null &&
            u.encodedPathSegments.size == 6 && u.encodedPathSegments.take(5) == listOf("storage", "v1", "object", "public", "releases") &&
            RELEASE_FILE.matches(u.encodedPathSegments[5])
    }

    private val RELEASE_FILE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.apk$")

    private val single = SingleRun()

    /** The app's own scope for an update a screen starts and does not wait for: leaving the tab or the activity does not cut the download (audit A5-15). */
    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    /** Starts [update] with the application's context, not an activity's; a second start while one runs joins it (SingleRun). */
    fun start(context: Context, release: AppRelease) {
        val app = context.applicationContext
        appScope.launch { runCatching { update(app, release) } }
    }

    /**
     * Starts the update the way this build allows; returns false when nothing could be started. One at a time: a second
     * tap (the notice and the screen both start it) emptied the folder under the running download and failed it.
     */
    suspend fun update(context: Context, release: AppRelease): Boolean = single.run(busy = true) {
        if (!release.downloadable) {
            // No file to fetch: the permanent download page always has the newest APK.
            PublicLinks.open(context, PublicLinks.DOWNLOAD)
            return@run true
        }
        // A file downloaded before is checked again before it is handed to the installer: the cache can change meanwhile.
        // Hashed off the main thread (audit 03 M-02: tens of megabytes on Main froze the screen after the install permission).
        val ready = (state.value as? State.Ready)?.takeIf { it.code == release.latestCode && it.file.isFile &&
                withContext(Dispatchers.IO) { sha256Of(it.file) } == release.apkSha256 }
            ?: download(context, release) ?: return@run false
        install(context, ready.file, ready.code)
    }

    /**
     * After the new version runs, the APK it was installed from is waste in the cache: removes every downloaded APK of
     * this version or older (and any stray file) unless an update is under way.
     */
    fun cleanUpAfterUpdate(context: Context, installedCode: Long) {
        if (state.value is State.Downloading) return
        // Under the update's own lock (audit 03 M-02): checked, then deleting, a download that started between the two
        // lost its «.part» file.
        single.runNow {
            runCatching {
                val dir = File(context.cacheDir, UPDATES_DIR)
                val names = dir.list()?.toList().orEmpty()
                staleFiles(names, installedCode).forEach { File(dir, it).delete() }
            }
        }
    }

    const val UPDATES_DIR = "updates"

    /** The files of the updates folder that no install needs: an APK of [installedCode] or older, or not one of ours. */
    private val UPDATE_FILE = Regex("^sabbaq-(\\d+)\\.apk$")

    fun staleFiles(names: List<String>, installedCode: Long): List<String> = names.filter { name ->
        val code = UPDATE_FILE.find(name)?.groupValues?.get(1)?.toLongOrNull()
        code == null || code <= installedCode
    }

    private suspend fun download(context: Context, release: AppRelease): State.Ready? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "sabbaq-${release.latestCode}.apk")
        // Written beside and moved in place only once checked: no half or unchecked file under the install name.
        val part = File(dir, "sabbaq-${release.latestCode}.apk.part")
        state.value = State.Downloading(0)
        UpdateTelemetry.state("download_started", release.latestCode)
        if (!trustedUrl(release.apkUrl)) {
            state.value = State.Failed("untrusted_url")
            UpdateTelemetry.state("verify_failed:untrusted_url", release.latestCode)
            return@withContext null
        }
        val failure = runCatching {
            client.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { response ->
                // «status», not «http»: the telemetry contract redacts a reason with that word (audit A4-11).
                if (!response.isSuccessful) return@runCatching "status_${response.code}"
                val body = response.body ?: return@runCatching "empty"
                val digest = MessageDigest.getInstance("SHA-256")
                var read = 0L
                // The screen is told a new percent only (audit 03 I-02: a new state for every 64 KB block).
                var lastPct = 0
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            read += n
                            if (read > release.apkSize) return@runCatching "too_large"
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                            val pct = (read * 100 / release.apkSize).toInt().coerceIn(0, 100)
                            if (pct != lastPct) { lastPct = pct; state.value = State.Downloading(pct) }
                        }
                    }
                }
                when {
                    read != release.apkSize -> "size_mismatch"
                    digest.digest().joinToString("") { "%02x".format(it) } != release.apkSha256 -> "hash_mismatch"
                    else -> verifyPackage(context, part, release.latestCode)
                }
            }
        }.getOrElse { "network" }
            ?: if (part.renameTo(file)) null else "store"
        if (failure != null) {
            part.delete()
            file.delete()
            state.value = State.Failed(failure)
            UpdateTelemetry.state("verify_failed:$failure", release.latestCode)
            return@withContext null
        }
        UpdateTelemetry.state("downloaded", release.latestCode)
        State.Ready(file, release.latestCode).also { state.value = it }
    }

    /** Null when the APK is this app, the published version and signed by the same certificate. */
    private fun verifyPackage(context: Context, file: File, code: Long): String? {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: return "not_an_apk"
        if (archive.packageName != context.packageName) return "other_package"
        if (versionCode(archive) != code) return "version_mismatch"
        // Closed when the installed app or the file's signers cannot be read (audit A4-03: either passed the check).
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull() ?: return "installed_unreadable"
        if (versionCode(archive) <= versionCode(installed)) return "not_newer"
        val theirs = signers(archive)
        val ours = signers(installed)
        if (theirs.isEmpty()) {
            // Before Android 9 an archive's v2/v3 signers cannot be read (Sabbaq's release has no v1): the installer
            // checks them itself and refuses another key, so only there an unreadable signer is let through.
            return if (Build.VERSION.SDK_INT >= 28) "unsigned_apk" else null
        }
        // A rotated key passes when the release's own signing history holds the installed key (audit 03 I-04): Android
        // accepts that update by its v3 lineage, and comparing the current signers alone refused it.
        if (ours.isNotEmpty() && theirs != ours && !lineage(archive).containsAll(ours)) return "signature_mismatch"
        // The release's certificate is one the build pins (SIGNING_CERT_SHA256), as the tamper check reads it.
        val pins = app.sabbaq.BuildConfig.SIGNING_CERT_SHA256.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return if (pins.isNotEmpty() && theirs.none { it in pins }) "signature_unpinned" else null
    }

    private fun sha256Of(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    /** Every certificate in [info]'s signing history (Android 9+: the v3 rotation lineage); empty below it. */
    private fun lineage(info: PackageInfo): Set<String> {
        if (Build.VERSION.SDK_INT < 28) return emptySet()
        return info.signingInfo?.signingCertificateHistory.orEmpty().map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun signers(info: PackageInfo): Set<String> {
        val raw = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.let { si -> si.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: si.signingCertificateHistory }
        } else info.signatures
        return raw.orEmpty().map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    /** The driver was sent to allow installing updates; back in Sabbaq with it allowed, the install goes on by itself. */
    @Volatile var awaitingInstallPermission = false

    fun mayInstall(context: Context): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    private fun install(context: Context, file: File, code: Long): Boolean {
        if (!mayInstall(context)) {
            UpdateTelemetry.state("needs_install_permission", code)
            awaitingInstallPermission = true
            return runCatching {
                context.startActivity(app.sabbaq.ui.SettingsHighlight.forApp(context, Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        // The version being installed, as every other update step reports it (audit A4-25).
        UpdateTelemetry.state("install_started", code)
        awaitingInstallPermission = false
        UpdateNotifier.dismiss(context)
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
