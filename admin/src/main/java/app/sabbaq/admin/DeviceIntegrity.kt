package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The driver's phone as Google Play Integrity judged it (0179; Gemini 279 #38). Sabbaq is an APK outside Google Play, so
 * Google always calls the app unlicensed and not recognised: only the device's own verdict means something here. A
 * signal for the administration, never a refusal (a rooted phone is no tampering).
 */
data class DeviceIntegrity(
    val checkedAt: String, val device: List<String>, val app: String?, val account: String?, val packageOk: Boolean,
    val problem: String?, val checks: Long, val failed: Long,
) {
    val meetsDevice: Boolean get() = "MEETS_DEVICE_INTEGRITY" in device
    val meetsBasic: Boolean get() = "MEETS_BASIC_INTEGRITY" in device

    companion object {
        private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

        /** Null when the server has no check of this driver yet (an older build, or none due). */
        fun parse(body: String): DeviceIntegrity? {
            val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            return DeviceIntegrity(
                checkedAt = s("checked_at") ?: return null,
                device = (o["device"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                app = s("app"), account = s("account"), packageOk = (o["package_ok"] as? JsonPrimitive)?.booleanOrNull == true,
                problem = s("problem"), checks = (o["checks"] as? JsonPrimitive)?.longOrNull ?: 0L,
                failed = (o["failed"] as? JsonPrimitive)?.longOrNull ?: 0L,
            )
        }

        /** The card's lines: the verdict in words first, then what it rests on. */
        fun lines(d: DeviceIntegrity?): List<String> {
            if (d == null) return listOf(t("لم يُفحص الجوال بعد (نسخة أقدم، أو لا فحص مستحق).", "The phone has not been checked yet (an older build, or none due)."))
            val verdict = when {
                d.problem != null -> t("جواب Google لا يخص هذا الحساب أو هذا التطبيق (${problemText(d.problem)}).", "Google's answer is not this account's or this app's (${problemText(d.problem)}).")
                d.meetsDevice -> t("جوال أندرويد حقيقي بنظام غير معدّل.", "A real Android phone with an unmodified system.")
                d.meetsBasic -> t("جوال أندرويد، لكن نظامه معدّل أو غير معتمد (root أو نظام مخصص): ليس سببًا لأي رفض.", "An Android phone whose system is modified or uncertified (root or a custom ROM): no reason for any refusal.")
                else -> t("لم يجتز الفحص الأساسي: محاكٍ أو جهاز معبوث به على الأرجح.", "Failed the basic check: most likely an emulator or a tampered device.")
            }
            return listOf(verdict,
                t("آخر فحص: ${d.checkedAt.take(16).replace('T', ' ')} · فحوص محفوظة ${d.checks}، لم يجتز فحص الجهاز منها ${d.failed}",
                    "Last check: ${d.checkedAt.take(16).replace('T', ' ')} · ${d.checks} checks kept, ${d.failed} below the device check"),
                t("التطبيق خارج Google Play، فيصفه Google «غير مرخّص» دائمًا؛ لا معنى لذلك هنا.",
                    "The app is outside Google Play, so Google always calls it unlicensed; that means nothing here."))
        }

        private fun problemText(p: String) = when (p) {
            "unknown_nonce" -> t("رمز غير معروف", "unknown nonce")
            "foreign_nonce" -> t("رمز حساب آخر", "another account's nonce")
            "old_nonce" -> t("رمز قديم", "an old nonce")
            "other_package" -> t("تطبيق آخر", "another app")
            else -> p
        }
    }
}
