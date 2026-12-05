import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.util.Base64

// The release checks of every signed Sabbaq app, applied by :app (drivers) and :admin (administration): the backend
// settings, the signing key, and that the key's certificate is one the apps list (SIGNING_CERT_SHA256).
@Suppress("UNCHECKED_CAST")
val setting = rootProject.extra["sabbaqSetting"] as (String) -> String?
val supabaseUrl = setting("SUPABASE_URL").orEmpty()
val supabaseAnonKey = setting("SUPABASE_ANON_KEY").orEmpty()
val googleWebClientId = setting("GOOGLE_WEB_CLIENT_ID").orEmpty()
val releaseStoreFile = setting("SABBAQ_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }

val verifyReleaseConfiguration = tasks.register("verifyReleaseConfiguration") {
    group = "verification"
    description = "يتحقق من إعدادات الخدمة والتوقيع اللازمة قبل إنتاج حزمة release."

    doLast {
        val errors = buildList {
            val parsedSupabaseUrl = runCatching { URI(supabaseUrl) }.getOrNull()
            if (parsedSupabaseUrl?.scheme != "https" || parsedSupabaseUrl.host.isNullOrBlank() ||
                parsedSupabaseUrl.userInfo != null || parsedSupabaseUrl.query != null || parsedSupabaseUrl.fragment != null) {
                add("SUPABASE_URL يجب أن يكون رابط HTTPS كاملاً لإصدار release")
            }
            if (supabaseAnonKey.isBlank()) add("SUPABASE_ANON_KEY مطلوب لإصدار release")
            if (supabaseAnonKey.any { it.code < 0x20 || it.code == 0x7f } || supabaseAnonKey != supabaseAnonKey.trim()) {
                add("SUPABASE_ANON_KEY يحتوي محارف غير صالحة للترويسات")
            }
            val jwtPayload = supabaseAnonKey.split('.').getOrNull(1)?.let {
                runCatching { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }.getOrNull()
            }.orEmpty()
            if (supabaseAnonKey.startsWith("sb_secret_") || Regex("\"role\"\\s*:\\s*\"service_role\"").containsMatchIn(jwtPayload)) {
                add("مفتاح الخدمة الخاص لا يجوز تضمينه في تطبيق Android؛ استخدم anon/publishable فقط")
            }
            if (!Regex("^[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com$").matches(googleWebClientId)) {
                add("GOOGLE_WEB_CLIENT_ID مطلوب بصيغة Web OAuth client ID صحيحة للإصدار")
            }
            // Without the engine key every remote engine package is refused on the phones (audit A3-17).
            val engineKey = setting("ENGINE_CODE_PUBLIC_KEY").orEmpty()
            // One key or several, comma-separated (the phone accepts either: a second signing key since 2026-12-01, report
            // 10 UPG); every one must be an EC public key, and the list must not be empty.
            val engineKeys = engineKey.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val engineKeyOk = engineKeys.isNotEmpty() && engineKeys.all { k ->
                runCatching {
                    java.security.KeyFactory.getInstance("EC").generatePublic(java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(k)))
                }.isSuccess
            }
            if (!engineKeyOk) add("ENGINE_CODE_PUBLIC_KEY مطلوب: مفتاح EC عام واحد أو أكثر (X.509 base64، تفصلها فاصلة) للإصدار")

            if (releaseStoreFile == null) {
                add("SABBAQ_KEYSTORE مطلوب ويجب أن يشير إلى ملف keystore")
            } else {
                if (!releaseStoreFile.isFile) add("SABBAQ_KEYSTORE لا يشير إلى ملف موجود")
                if (!releaseStoreFile.canRead()) add("ملف SABBAQ_KEYSTORE غير قابل للقراءة")
            }

            listOf(
                "SABBAQ_KEYSTORE_PASSWORD" to setting("SABBAQ_KEYSTORE_PASSWORD"),
                "SABBAQ_KEY_ALIAS" to setting("SABBAQ_KEY_ALIAS"),
                "SABBAQ_KEY_PASSWORD" to setting("SABBAQ_KEY_PASSWORD")
            ).forEach { (name, value) ->
                if (value.isNullOrBlank()) add("$name مطلوب لإصدار release")
            }
        }

        if (errors.isNotEmpty()) {
            throw GradleException("فشل فحص ما قبل إصدار release:\n${errors.joinToString("\n") { " - $it" }}")
        }
        var certDigest = ""
        try {
            val store = KeyStore.getInstance(releaseStoreFile!!, setting("SABBAQ_KEYSTORE_PASSWORD")!!.toCharArray())
            val key = store.getKey(setting("SABBAQ_KEY_ALIAS"), setting("SABBAQ_KEY_PASSWORD")!!.toCharArray())
            if (key !is PrivateKey) throw GradleException("Alias التوقيع لا يحتوي مفتاحاً خاصاً")
            certDigest = MessageDigest.getInstance("SHA-256")
                .digest(store.getCertificate(setting("SABBAQ_KEY_ALIAS")).encoded).joinToString("") { "%02x".format(it) }
        } catch (e: GradleException) {
            // The check's own message (no private key under the alias) is the one to show (audit A3-17).
            throw e
        } catch (_: Exception) {
            throw GradleException("تعذر فتح مفتاح التوقيع؛ راجع نوع الملف وكلمات المرور والـ alias دون نشرها")
        }
        // A key the app does not list would stop every driver's taps, so such a release never builds.
        val pinnedCerts = setting("SIGNING_CERT_SHA256").orEmpty().lowercase().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val actualCert = certDigest
        if (actualCert !in pinnedCerts) {
            throw GradleException("شهادة التوقيع $actualCert غير مدرجة في SIGNING_CERT_SHA256")
        }
    }
}

val releaseArtifactTasks = setOf(
    "assembleRelease",
    "bundleRelease",
    "packageRelease",
    "signReleaseBundle",
    "validateSigningRelease"
)
tasks.configureEach {
    if (name in releaseArtifactTasks) dependsOn(verifyReleaseConfiguration)
}
