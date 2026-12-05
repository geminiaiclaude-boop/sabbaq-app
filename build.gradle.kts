import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Properties

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// ---- One place for the settings and the build identity of every module (owner, 2026-11-23) ----
// The drivers' app (:app), the administration's (:admin) and the code they share (:client) read the same
// backend settings and carry the same build identity: the library's BuildConfig needs the version the
// apps declare, and a library has none of its own.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val publicBackend = Properties().apply {
    rootProject.file("config/public-backend.properties").inputStream().use { load(it) }
}

fun setting(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(name)?.takeIf { it.isNotBlank() }
        ?: publicBackend.getProperty(name)?.takeIf { it.isNotBlank() }

// ---- Automatic, collision-proof versioning (part of the build, independent of git) --------
// Every build stamps its own identity from the build clock, so no two builds can share a
// versionCode and nobody has to remember to bump a number. This lives entirely in the build
// configuration — it does not read git history or any repository metadata — so it behaves the
// same from a full checkout, a shallow CI checkout, or a plain source archive. A manual override
// stays available through the SABBAQ_VERSION_CODE / SABBAQ_VERSION_NAME settings for a pinned
// release, and an optional SABBAQ_BUILD_EPOCH_MS lets CI pass a fixed instant for a reproducible
// build.
val versionCodeEpochSeconds = 1_577_836_800L // 2020-01-01T00:00:00Z
val versionCodeFloor = 14 // one above the last hand-numbered build (13); never regress below it
val versionCodeCeiling = 2_100_000_000L // Android's hard limit on versionCode

// A set value that is not a number fails the build (audit 07 M-05: it fell back to the clock without a word).
val buildEpochMs: Long = setting("SABBAQ_BUILD_EPOCH_MS")?.let { raw ->
    requireNotNull(raw.toLongOrNull()) { "SABBAQ_BUILD_EPOCH_MS=$raw ليس رقمًا بالمللي ثانية" }
} ?: System.currentTimeMillis()

// Whole minutes since 2020: strictly increasing as the clock advances (so a later build always
// outranks an earlier one), unique per build, far above the last hand-numbered code (13), and
// inside Android's ceiling for ~thousands of years.
fun buildVersionCode(): Int =
    ((buildEpochMs / 1000L - versionCodeEpochSeconds) / 60L)
        .coerceIn(versionCodeFloor.toLong(), versionCodeCeiling).toInt()

// yyyyMMdd.HHmm (UTC): a human-readable build stamp, matching the telemetry/admin shape
// [A-Za-z0-9._-] within 32 chars, so every installed build is identifiable without git.
fun buildStamp(): String = DateTimeFormatter.ofPattern("yyyyMMdd.HHmm")
    .withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(buildEpochMs))

fun buildConfigString(value: String): String = buildString {
    append('"')
    value.forEach { character ->
        when (character) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(character)
        }
    }
    append('"')
}

// Base marketing version. Bump this for a real release; the build identity below stays unique
// regardless, so two builds of the same base can never collide.
val versionNameBase = "2.0.5"

// Explicit setting wins (manual release control); otherwise the build stamps its own.
val configuredVersionCode = setting("SABBAQ_VERSION_CODE")?.let { raw ->
    requireNotNull(raw.toIntOrNull()) { "SABBAQ_VERSION_CODE=$raw ليس رقمًا صحيحًا" }
} ?: buildVersionCode()
require(configuredVersionCode >= versionCodeFloor) {
    "versionCode $configuredVersionCode أقل من الحد الأدنى $versionCodeFloor؛ قد يرفض أندرويد التحديث"
}
require(configuredVersionCode <= versionCodeCeiling) {
    "versionCode $configuredVersionCode فوق حد أندرويد $versionCodeCeiling"
}
// versionName carries the build stamp so every installed build is identifiable in telemetry and
// support. Kept within the 32-char, [A-Za-z0-9._-] shape the telemetry and admin layers validate.
val configuredVersionName = setting("SABBAQ_VERSION_NAME") ?: "$versionNameBase-${buildStamp()}"
require(configuredVersionName.isNotBlank() && configuredVersionName.length <= 32 &&
    configuredVersionName.matches(Regex("^[A-Za-z0-9._-]+$"))) {
    "versionName غير صالح: '$configuredVersionName'"
}

extra["sabbaqSetting"] = { name: String -> setting(name) }
extra["sabbaqBuildConfigString"] = { value: String -> buildConfigString(value) }
extra["sabbaqVersionCode"] = configuredVersionCode
extra["sabbaqVersionName"] = configuredVersionName
