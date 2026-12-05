package app.sabbaq.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The anonymous report of one failed sign-in step (`report_login_failure`, 0054). Built from what the driver was
 * shown and what Supabase answered; the server checks every field again, so this only avoids sending what it drops.
 */
object LoginFailureReport {
    private val SUPPORT_CODE = Regex("""\[([A-Za-z0-9_-]{2,48})]""")
    // Phone numbers and six-digit codes go; Twilio's five-digit error codes (21608) stay.
    private val DIGIT_RUN = Regex("[0-9+]{6,}")
    // A number written with spaces or dashes («+966 55 123 4567»), an address, a token (audit 03 N-02): the server
    // drops none of them, so they never leave the phone.
    private val SPACED_NUMBER = Regex("""\+?[0-9](?:[ .()-]*[0-9]){5,}""")
    private val EMAIL = Regex("""[^\s@]+@[^\s@]+""")
    private val TOKEN = Regex("""[A-Za-z0-9_-]{24,}(?:\.[A-Za-z0-9_-]+)*""")
    private val CONTROL = Regex("\\p{Cntrl}")
    // The provider's own error code as it writes it, «(21608)»: kept aside while numbers are masked, so a number written
    // just before it never takes it along, and a number is always masked whole (security review: masking a six-digit
    // run first left «055123 4567»'s last four digits). Digits right before or after make it part of a number, never a code (the code travels in its own field).
    private val PROVIDER_CODE = Regex("""(?<![0-9][ .()+-]{0,3})\(([0-9]{5})\)(?![ .()+-]*[0-9])""")
    private const val MARK = '\u0001'

    /** The support code in the driver's message («… [SMS-FAIL]»); else NET (no answer) or LOCAL (refused on the phone). */
    fun code(message: String?, http: Int): String =
        message?.let { SUPPORT_CODE.find(it)?.groupValues?.get(1) } ?: when {
            http == 0 -> "NET"
            http > 0 -> "HTTP-$http"
            else -> "LOCAL"
        }

    /** Supabase's words without anything that can be a phone number, code or token. */
    fun detail(raw: String?): String? {
        val text = raw?.replace(CONTROL, " ")?.replace(EMAIL, "@")?.replace(TOKEN, "*") ?: return null
        val codes = PROVIDER_CODE.findAll(text).map { it.groupValues[1] }.toList()
        // Each code becomes a mark with no digit (control characters are already gone), and comes back after.
        var i = 0
        val kept = PROVIDER_CODE.replace(text) { "$MARK" + ('a' + i++) + "$MARK" }
        val masked = kept.replace(SPACED_NUMBER, "#").replace(DIGIT_RUN, "#")
        val back = codes.foldIndexed(masked) { k, s, code -> s.replace("$MARK" + ('a' + k) + "$MARK", "($code)") }
        return back.trim().take(200).takeIf { it.isNotEmpty() }
    }

    fun body(
        stage: String, code: String, http: Int, providerCode: String?, detail: String?,
        supportId: String?, appVersion: String?, maker: String?, sdk: Int,
    ): JsonObject = buildJsonObject {
        put("p_stage", stage)
        put("p_code", code.take(48))
        put("p_http", http.coerceIn(0, 599))
        providerCode?.takeIf { PROVIDER_CODE_FIELD.matches(it) }?.let { put("p_provider_code", it) }
        detail(detail)?.let { put("p_detail", it) }
        supportId?.takeIf { SUPPORT_ID.matches(it) }?.let { put("p_support_id", it) }
        appVersion?.filter { it.isLetterOrDigit() && it.code < 128 || it in "._-" }?.take(32)?.takeIf { it.isNotEmpty() }?.let { put("p_app_version", it) }
        maker?.lowercase()?.filter { it in 'a'..'z' || it in '0'..'9' || it in " ._-" }?.take(24)?.takeIf { it.isNotBlank() }?.let { put("p_maker", it) }
        if (sdk in 1..99) put("p_sdk", sdk)
    }

    // Built once, not on every report (audit 03 I-01).
    private val PROVIDER_CODE_FIELD = Regex("^[a-z0-9_]{1,48}$")
    private val SUPPORT_ID = Regex("^[a-f0-9]{16,64}$")
}
