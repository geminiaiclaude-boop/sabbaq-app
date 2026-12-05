package app.sabbaq.admin

import app.sabbaq.admin.LoginHealth.Who
import app.sabbaq.network.LoginFailureReport
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The administration reads why a sign-in failed and who must act, without a developer (0054). */
class LoginHealthTest {
    // What Supabase answered on 2026-11-08 for a new number on a Twilio trial account.
    private val trial = "Error sending confirmation OTP to provider: The phone number is unverified. Trial accounts cannot send messages to unverified numbers; verify it at twilio.com/user/account/phone-numbers/verified More information: https://www.twilio.com/docs/errors/21608"

    @Test fun the_twilio_trial_account_is_named_and_the_owner_is_told_to_upgrade() {
        val e = LoginHealth.explain("otp_request", "SMS-FAIL", 422, "sms_send_failed", trial)
        assertEquals(Who.PROVIDER, e.who)
        assertTrue(e.cause, "Twilio" in e.cause && "تجريبي" in e.cause)
        assertTrue(e.action, "twilio.com" in e.action)
    }

    @Test fun the_database_refusing_a_new_account_goes_to_the_developer() {
        val e = LoginHealth.explain("otp_request", "SRV-500", 500, "unexpected_failure", "Database error saving new user")
        assertEquals(Who.SERVER, e.who)
    }

    @Test fun each_known_cause_names_who_must_act() {
        assertEquals(Who.DRIVER, LoginHealth.explain("otp_verify", "OTP-EXPIRED", 403, "otp_expired", null).who)
        assertEquals(Who.DRIVER, LoginHealth.explain("otp_request", "OTP-RATE-LIMIT", 429, "over_sms_send_rate_limit", null).who)
        assertEquals(Who.SETTINGS, LoginHealth.explain("otp_request", "PHONE-DISABLED", 400, "phone_provider_disabled", null).who)
        assertEquals(Who.DRIVER, LoginHealth.explain("google", "G-USER-CANCEL", 0, null, null).who)
        val noAccount = LoginHealth.explain("google", "G-PLAY-TYPE_NO_CREDENTIAL", 0, null, "NoCredentialException")
        assertEquals(Who.DEVICE, noAccount.who)
        assertTrue(noAccount.cause, "حساب Google" in noAccount.cause)
        assertEquals(Who.DEVICE, LoginHealth.explain("google", "G-PLAY-TYPE_UNKNOWN", 0, null, "GetCredentialUnknownException").who)
        assertEquals(Who.SETTINGS, LoginHealth.explain("google", "G-TOKEN-400", 400, "validation_failed", null).who)
        assertEquals(Who.DEVICE, LoginHealth.explain("otp_request", "NET", 0, null, null).who)
        assertEquals(Who.SERVER, LoginHealth.explain("google", "SRV-503", 503, null, null).who)
        assertEquals(Who.DRIVER, LoginHealth.explain("otp_request", "LOCAL", 0, null, null).who)
        assertEquals(Who.UNKNOWN, LoginHealth.explain("otp_request", "OTP-REQ-418", 418, null, null).who)
    }

    @Test fun phone_sign_in_that_never_worked_is_the_headline() {
        val health = AdminLoginHealth(
            listOf(LoginFailureGroup("otp_request", "SMS-FAIL", 422, "sms_send_failed", 9, 4, null, trial, null)),
            emptyList(), LoginSignins(17, 0, null, null, 0, 4))
        val headline = LoginHealth.headline(health)
        assertNotNull(headline)
        assertTrue(headline!!, "9" in headline)
    }

    @Test fun one_driver_mistyping_a_code_is_no_headline() {
        val health = AdminLoginHealth(
            listOf(LoginFailureGroup("otp_verify", "OTP-EXPIRED", 403, "otp_expired", 3, 3, null, null, null)),
            emptyList(), LoginSignins(17, 5, null, null, 0, 4))
        assertNull(LoginHealth.headline(health))
    }

    @Test fun a_report_carries_the_support_code_and_never_a_number_or_code() {
        assertEquals("SMS-FAIL", LoginFailureReport.code("لم نتمكن من إرسال الرسالة. [SMS-FAIL]", 422))
        assertEquals("NET", LoginFailureReport.code("تعذر الاتصال بالخدمة", 0))
        assertEquals("LOCAL", LoginFailureReport.code("أدخل رقم جوالك", -1))
        val detail = LoginFailureReport.detail("The 'To' number +966559212700 is not valid; code 123456, error (21608)")!!
        assertFalse(detail, Regex("[0-9]{6,}").containsMatchIn(detail))
        assertTrue(detail, "21608" in detail)
        // A number half spaced is masked whole (security review), and the provider's code beside a number stays.
        val mixed = LoginFailureReport.detail("call 055123 4567 now (21608)")!!
        assertFalse(mixed, "4567" in mixed || "055123" in mixed)
        assertTrue(mixed, "(21608)" in mixed)
        // Digits just before the brackets: a number, masked whole.
        assertFalse(LoginFailureReport.detail("055 123 (45678)")!!.contains("45678"))
        val body = LoginFailureReport.body("otp_request", "SMS-FAIL", 422, "sms_send_failed", trial,
            "a1b2c3d4e5f60718", "2.0.4-20261108.1200", "Samsung", 34)
        assertEquals("samsung", body["p_maker"]!!.jsonPrimitive.content)
        assertFalse(body.containsKey("p_phone"))
        val bad = LoginFailureReport.body("google", "G-X", -1, "Not Valid!", null, "NOT-HEX", null, null, 0)
        assertEquals(0, bad["p_http"]!!.jsonPrimitive.content.toInt())
        assertFalse(bad.containsKey("p_provider_code") || bad.containsKey("p_support_id") || bad.containsKey("p_sdk"))
    }
}
