package app.sabbaq.admin

import app.sabbaq.LocaleManager

/**
 * The administration's input rules, pure so they are unit tested: Arabic and Persian digits are
 * accepted, money is parsed from text into halalas without floating point, and CSV fields are
 * neutralised against spreadsheet formula injection. Same rules as the server.
 */
object AdminInputs {
    /** An account id as the server writes it (any UUID, either case); the one pattern the administration checks with (audit 19 N-06). */
    val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    private val ar: Boolean get() = LocaleManager.isArabic()

    const val MIN_MINOR = 1L
    const val MAX_MINOR = 100_000_000L
    private const val MAX_CONTACT_URL_BYTES = 2048
    val WHATSAPP = Regex("^[1-9]\\d{7,14}$")

    /**
     * The digits of what was typed, Arabic-Indic and Persian ones read as Latin (audit 05 N-01: isDigit kept «٢٠» on
     * screen, then toIntOrNull read it as nothing and a discount became 0).
     */
    fun digits(value: String): String = normalizeDigits(value).filter { it in '0'..'9' }

    fun normalizeDigits(value: String): String = buildString(value.length) {
        for (char in value) append(
            when (char) {
                in '٠'..'٩' -> '0' + (char - '٠')
                in '۰'..'۹' -> '0' + (char - '۰')
                else -> char
            }
        )
    }

    /** A whole number in [minimum, maximum] typed in any digit script; null when it is anything else. */
    fun boundedInt(raw: String, minimum: Int, maximum: Int): Int? {
        val normalized = normalizeDigits(raw.trim())
        if (normalized.isEmpty() || normalized.any { it !in '0'..'9' }) return null
        val canonical = normalized.trimStart('0').ifEmpty { "0" }
        if (canonical.length > maximum.toString().length) return null
        return canonical.toInt().takeIf { it in minimum..maximum }
    }

    /** "18.75" → 1875 halalas; at most two decimals, accepts «٫» and «,» as the separator. */
    fun sarToMinor(raw: String): Long? {
        val normalized = normalizeDigits(raw.trim()).replace('٫', '.').replace(',', '.')
        val match = Regex("^(\\d+)(?:\\.(\\d{1,2}))?$").matchEntire(normalized) ?: return null
        val whole = match.groupValues[1].trimStart('0').ifEmpty { "0" }
        if (whole.length > 7) return null
        val fraction = match.groupValues[2].padEnd(2, '0')
        val minor = whole.toLong() * 100 + fraction.toLong()
        return minor.takeIf { it in MIN_MINOR..MAX_MINOR }
    }

    fun minorToSar(minor: Long): String =
        if (minor !in MIN_MINOR..MAX_MINOR) "" else "${minor / 100}.${(minor % 100).toString().padStart(2, '0')}"

    sealed interface Whatsapp {
        data object Empty : Whatsapp
        data class Valid(val digits: String) : Whatsapp
        data object Invalid : Whatsapp
    }

    /**
     * wa.me digits: 05XXXXXXXX becomes 9665XXXXXXXX, a Jordanian 07[789]XXXXXXX becomes 9627…, a 00 prefix is dropped,
     * and a mobile typed without its leading 0 (5XXXXXXXX, 7[789]XXXXXXX) gets its country (review admin #34). Any
     * other number of 9–10 digits has no country code and is refused rather than sent to a stranger abroad.
     */
    fun whatsapp(raw: String): Whatsapp {
        var digits = normalizeDigits(raw).filterNot { it.isWhitespace() || it in "()+-" }
        if (digits.isEmpty()) return Whatsapp.Empty
        if (Regex("^05\\d{8}$").matches(digits)) digits = "966" + digits.substring(1)
        else if (Regex("^07[789]\\d{7}$").matches(digits)) digits = "962" + digits.substring(1)
        else if (Regex("^00[1-9].*").matches(digits)) digits = digits.substring(2)
        else if (Regex("^5\\d{8}$").matches(digits)) digits = "966$digits"
        else if (Regex("^7[789]\\d{7}$").matches(digits)) digits = "962$digits"
        else if (digits.length <= 10) return Whatsapp.Invalid
        return if (WHATSAPP.matches(digits)) Whatsapp.Valid(digits) else Whatsapp.Invalid
    }

    /** A WhatsApp chat with [digits] (from [whatsapp]) opening on [text]. */
    fun whatsappLink(digits: String, text: String): String =
        "https://wa.me/$digits?text=" + java.net.URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    // A real https address: a host, no user part to disguise it, no control marks (audit A6-18: «https://» alone passed).
    // The server's limit, in bytes (0004: octet_length <= 2048; audit 05 M-06: 300 characters here refused a longer
    // valid link, and a stored one made the whole offer policy unreadable).
    fun isHttpsContact(value: String): Boolean =
        value.toByteArray(Charsets.UTF_8).size <= MAX_CONTACT_URL_BYTES && value.none { it.isWhitespace() || it.isISOControl() || it in '\u200b'..'\u200f' || it in '\u202a'..'\u202e' } &&
            runCatching { java.net.URI(value) }.getOrNull()?.let { it.scheme == "https" && it.rawUserInfo == null && !it.host.isNullOrBlank() } == true

    /**
     * ISO 13616 mod-97: the country and check digits moved to the end, letters as 10–35, the number mod 97 is 1. The
     * same rule as private.iban_ok (0115).
     */
    fun ibanChecksumOk(raw: String): Boolean {
        val iban = raw.filterNot(Char::isWhitespace).uppercase()
        if (!Regex("^[A-Z]{2}[0-9]{2}[0-9A-Z]{10,30}$").matches(iban)) return false
        var rem = 0
        for (c in iban.substring(4) + iban.substring(0, 4)) {
            val v = if (c.isDigit()) c - '0' else c - 'A' + 10
            rem = if (v >= 10) (rem * 100 + v) % 97 else (rem * 10 + v) % 97
        }
        return rem == 1
    }

    /** A quoted CSV field; a value a spreadsheet would run as a formula gets a leading quote. */
    fun csvField(value: Any?): String {
        val text = (value?.toString() ?: "").replace("\u0000", "")
        val safe = if (Regex("^[\\u0000-\\u0020\\uFEFF]*[=+\\-@].*", RegexOption.DOT_MATCHES_ALL).matches(text)) "'$text" else text
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }

    /** One CSV line of [csvField]s. */
    fun csvLine(row: List<Any?>): String = row.joinToString(",", transform = ::csvField)

    /** UTF-8 with a byte-order mark so spreadsheet apps read the Arabic header correctly. */
    fun codesCsv(rows: List<AdminExportCode>): String = codesCsvHead() + codesCsvLines(rows)

    fun codesCsvHead(): String =
        "\uFEFF" + csvLine(if (ar) listOf("الكود", "المدة (أيام)", "الدفعة") else listOf("Code", "Duration (days)", "Batch"))

    /** Each code as a line break and its line, so pages append into one file (Gemini 279 #197). */
    fun codesCsvLines(rows: List<AdminExportCode>): String = rows.joinToString("") { "\r\n" + csvLine(listOf(it.code, it.days, it.batch)) }

    fun androidRelease(api: Int?): String? {
        api ?: return null
        val releases = mapOf(26 to "8", 27 to "8.1", 28 to "9", 29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15", 36 to "16")
        return releases[api] ?: "API $api"
    }
}
