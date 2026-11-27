package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Instant

/** One cause of failed sign-ins over the period (`admin_login_health`, 0054). */
data class LoginFailureGroup(
    val stage: String, val code: String, val http: Int, val providerCode: String?, val count: Int, val devices: Int,
    val lastAt: Instant?, val detail: String?, val appVersion: String?,
)

data class LoginFailure(
    val at: Instant?, val stage: String, val code: String, val http: Int, val providerCode: String?, val detail: String?,
    val supportId: String?, val appVersion: String?, val maker: String?, val sdk: Int?,
)

data class LoginSignins(
    val googleUsers: Int, val phoneUsers: Int, val lastGoogle: Instant?, val lastPhone: Instant?, val new24h: Int, val signins24h: Int,
)

/**
 * What the number sign-in met in the last day (0137, audit 14 §8.8): each answer counted, the senders, those the server
 * already limited, and the passwords set with the administration's code. A guessing or number-listing run shows here.
 */
data class PhoneAccessDay(val byOutcome: Map<String, Int>, val senders: Int, val limitedSenders: Int, val resetsUsed: Int) {
    val failures get() = listOf("wrong_password", "wrong_reset", "not_registered", "check_unknown", "taken", "blocked").sumOf { byOutcome[it] ?: 0 }
}

data class AdminLoginHealth(val groups: List<LoginFailureGroup>, val recent: List<LoginFailure>, val signins: LoginSignins,
                            val phoneAccess: PhoneAccessDay? = null)

/**
 * Turns each failure into what the administration can act on: who must act (the driver, the phone, a setting,
 * the SMS provider or the developer), why, and what to do. Supabase's own words decide before the status code.
 */
object LoginHealth {
    enum class Who { DRIVER, DEVICE, SETTINGS, PROVIDER, SERVER, UNKNOWN }

    data class Explanation(val who: Who, val cause: String, val action: String)

    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

    fun stageLabel(stage: String): String = when (stage) {
        "google" -> t("الدخول بـGoogle", "Google sign-in")
        "otp_request" -> t("طلب رمز الجوال", "Phone code request")
        "otp_verify" -> t("إدخال رمز الجوال", "Phone code entry")
        "phone_access" -> t("الدخول برقم الجوال", "Phone number sign-in")
        else -> stage
    }

    fun whoLabel(who: Who): String = when (who) {
        Who.DRIVER -> t("من السائق", "The driver")
        Who.DEVICE -> t("من جوال السائق", "The driver's phone")
        Who.SETTINGS -> t("إعداد في Supabase", "A Supabase setting")
        Who.PROVIDER -> t("مزوّد الرسائل Twilio", "The SMS provider, Twilio")
        Who.SERVER -> t("الخادم: أرسل التفاصيل للمطوّر", "The server: send the details to the developer")
        Who.UNKNOWN -> t("غير معروف: أرسل التفاصيل للمطوّر", "Unknown: send the details to the developer")
    }

    fun explain(stage: String, code: String, http: Int, providerCode: String?, detail: String?): Explanation {
        val d = detail.orEmpty().lowercase()
        val p = providerCode.orEmpty()
        return when {
            "21608" in d || "trial account" in d || "unverified" in d -> Explanation(Who.PROVIDER,
                t("حساب Twilio تجريبي: لا يرسل الرسائل إلا لأرقام وثّقتها في لوحته، فلا يصل الرمز لأي سائق جديد.",
                    "The Twilio account is a trial: it sends only to numbers verified in its console, so no new driver gets a code."),
                t("رقِّ حساب Twilio إلى مدفوع من twilio.com (Upgrade) وأضف رصيدًا، ثم جرّب الدخول بالجوال.",
                    "Upgrade the Twilio account at twilio.com and add credit, then try phone sign-in."))
            "20003" in d || "authenticate" in d -> Explanation(Who.SETTINGS,
                t("بيانات ربط Twilio في Supabase مرفوضة.", "Supabase's Twilio credentials are refused."),
                t("انسخ Account SID و Auth Token و Verify Service SID من Twilio إلى Supabase ← Authentication ← Providers ← Phone.",
                    "Copy the Account SID, Auth Token and Verify Service SID from Twilio to Supabase → Authentication → Providers → Phone."))
            "20429" in d || "60203" in d || "max send attempts" in d -> Explanation(Who.DRIVER,
                t("طلب الرقم رموزًا كثيرة فأوقفه Twilio مؤقتًا.", "The number asked for too many codes and Twilio paused it."),
                t("ينتظر السائق 10 دقائق ثم يطلب رمزًا واحدًا.", "The driver waits 10 minutes, then asks for one code."))
            "21211" in d || "60200" in d || "invalid parameter" in d || "not a valid phone" in d -> Explanation(Who.DRIVER,
                t("رفض Twilio الرقم لأنه غير صالح.", "Twilio refused the number as invalid."),
                t("يتأكد السائق من رقمه (05 ثم 8 أرقام)، أو يدخل بـGoogle.", "The driver checks the number (05 then 8 digits) or uses Google."))
            "database error" in d || "password_signup" in d -> Explanation(Who.SERVER,
                t("قاعدة البيانات رفضت إنشاء الحساب أو حفظه.", "The database refused to create or save the account."),
                t("أرسل نص التفاصيل للمطوّر؛ لا يحلها السائق.", "Send the details text to the developer; the driver cannot fix it."))
            p == "sms_send_failed" || code == "SMS-FAIL" || ("sending" in d && "otp" in d) -> Explanation(Who.PROVIDER,
                t("مزوّد الرسائل رفض إرسال الرمز.", "The SMS provider refused to send the code."),
                t("افتح Twilio Console ← Monitor ← Logs واقرأ سبب الرفض، أو أرسل التفاصيل للمطوّر.",
                    "Open Twilio Console → Monitor → Logs for the reason, or send the details to the developer."))
            p.startsWith("over_") || http == 429 || code == "OTP-RATE-LIMIT" || code == "REQ-429" -> Explanation(Who.DRIVER,
                t("محاولات كثيرة في وقت قصير.", "Too many attempts in a short time."),
                t("ينتظر السائق ساعة. إن ظهر عند كثيرين معًا فارفع الحد من Supabase ← Authentication ← Rate Limits.",
                    "The driver waits an hour. If many drivers hit it at once, raise it in Supabase → Authentication → Rate Limits."))
            p == "otp_expired" || code == "OTP-EXPIRED" -> Explanation(Who.DRIVER,
                t("الرمز المكتوب خاطئ أو انتهت صلاحيته.", "The code typed is wrong or expired."),
                t("يطلب السائق رمزًا جديدًا ويكتب آخر رمز وصله خلال دقائق.", "The driver asks for a new code and types the latest one within minutes."))
            p.endsWith("provider_disabled") || code == "PHONE-DISABLED" || code == "AUTH-PROVIDER-DISABLED" -> Explanation(Who.SETTINGS,
                t("طريقة الدخول هذه مطفأة في Supabase.", "This sign-in method is off in Supabase."),
                t("شغّلها من Supabase ← Authentication ← Providers.", "Turn it on in Supabase → Authentication → Providers."))
            p == "user_banned" || code == "AUTH-BANNED" -> Explanation(Who.DRIVER,
                t("الحساب محظور، فيُرفض دخوله.", "The account is blocked, so sign-in is refused."),
                t("إن كان الحظر خطأ فارفعه من صفحة السائق.", "If the block is a mistake, lift it from the driver's page."))
            code == "G-USER-CANCEL" -> Explanation(Who.DRIVER,
                t("أغلق السائق نافذة اختيار حساب Google بنفسه.", "The driver closed Google's account chooser."),
                t("لا شيء، إلا إن تكرر كثيرًا: اسأل السائق ماذا رأى.", "Nothing, unless it repeats a lot: ask the driver what they saw."))
            code.startsWith("G-PLAY") && ("no_credential" in code.lowercase() || "nocredential" in d) -> Explanation(Who.DEVICE,
                t("لا يوجد حساب Google على جوال السائق.", "There is no Google account on the driver's phone."),
                t("يضيف السائق حساب Google من إعدادات الجوال ← الحسابات، أو يدخل برقم الجوال.",
                    "The driver adds a Google account in phone settings → Accounts, or uses the phone number."))
            code.startsWith("G-PLAY") || code == "G-INIT-FAIL" -> Explanation(Who.DEVICE,
                t("خدمات Google في جوال السائق لم تعطِ الهوية.", "Google services on the driver's phone gave no identity."),
                t("يحدّث السائق «خدمات Google Play» من المتجر ويعيد تشغيل الجوال، أو يدخل برقم الجوال.",
                    "The driver updates Google Play services and restarts the phone, or uses the phone number."))
            code.startsWith("G-TOKEN") || code == "G-INVALID-GRANT" || code == "G-TOKEN-INVALID" -> Explanation(Who.SETTINGS,
                t("Supabase رفض هوية Google.", "Supabase refused the Google identity."),
                t("تأكد أن Client ID في Supabase ← Authentication ← Providers ← Google هو نفسه معرّف التطبيق، وأرسل التفاصيل للمطوّر.",
                    "Check that the Client ID in Supabase → Authentication → Providers → Google is the app's own, and send the details to the developer."))
            code.startsWith("G-PROFILE") || code == "DRIVER-PROFILE-FAIL" || code == "COMMERCIAL-MISSING" -> Explanation(Who.SERVER,
                t("دخل السائق لكن إعداد ملفه في الخادم فشل.", "The driver signed in but setting up their profile failed on the server."),
                t("أرسل التفاصيل للمطوّر.", "Send the details to the developer."))
            code == "NET" || code.startsWith("NET-") || http == 0 && code != "LOCAL" -> Explanation(Who.DEVICE,
                t("لم يصل جوال السائق إلى الخادم.", "The driver's phone did not reach the server."),
                t("يتأكد السائق من الإنترنت. إن ظهر عند كثيرين في الوقت نفسه فالخادم متوقف: أرسل للمطوّر.",
                    "The driver checks the internet. If many drivers see it at the same time, the server is down: tell the developer."))
            http >= 500 || code.startsWith("SRV-") -> Explanation(Who.SERVER,
                t("خطأ في الخادم أثناء ${stageLabel(stage)}.", "A server error during ${stageLabel(stage)}."),
                t("أرسل نص التفاصيل للمطوّر.", "Send the details text to the developer."))
            code == "LOCAL" -> Explanation(Who.DRIVER,
                t("رفض التطبيق الطلب قبل إرساله (رقم بصيغة خاطئة مثلًا).", "The app refused the request before sending it (a malformed number, for example)."),
                t("يتأكد السائق مما كتبه.", "The driver checks what they typed."))
            else -> Explanation(Who.UNKNOWN,
                t("سبب لم يُصنَّف بعد.", "A cause not classified yet."),
                t("أرسل الرمز والتفاصيل للمطوّر.", "Send the code and details to the developer."))
        }
    }

    /**
     * The one-line state of sign-in, worst first: a whole method that never worked, then whatever failed most
     * recently for more than one device. Null when nothing needs attention.
     */
    fun headline(health: AdminLoginHealth): String? {
        val phoneFailures = health.groups.filter { it.stage == "otp_request" }.sumOf { it.count }
        if (health.signins.phoneUsers == 0 && phoneFailures > 0)
            return t("لم ينجح أي دخول برقم الجوال حتى الآن، و$phoneFailures محاولة طلب رمز فشلت. السبب في أول سطر أدناه.",
                "No phone sign-in has ever succeeded, and $phoneFailures code requests failed. The cause is in the first line below.")
        val wide = health.groups.filter { it.devices >= 2 && explain(it.stage, it.code, it.http, it.providerCode, it.detail).who !in setOf(Who.DRIVER) }
            .maxByOrNull { it.count } ?: return null
        return t("${wide.devices} أجهزة فشل دخولها بالسبب نفسه: ${explain(wide.stage, wide.code, wide.http, wide.providerCode, wide.detail).cause}",
            "${wide.devices} devices failed with the same cause: ${explain(wide.stage, wide.code, wide.http, wide.providerCode, wide.detail).cause}")
    }
}
