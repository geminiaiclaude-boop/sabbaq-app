package app.sabbaq.network


import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/** يعرض ما يكفي ليتعرّف السائق على حسابه، دون كشف المعرّف كاملًا على الشاشة. */
internal object AccountIdentityMask {
    fun phone(raw: String?): String? {
        val digits = raw?.filter(Char::isDigit)?.takeIf { it.length >= 8 } ?: return null
        val local = if (digits.startsWith("966")) "0" + digits.drop(3) else digits
        return local.take(2) + "•".repeat(local.length - 5) + local.takeLast(3)
    }

    fun email(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val at = value.indexOf('@').takeIf { it > 0 && it == value.lastIndexOf('@') && it < value.length - 1 }
            ?: return null
        return value.first() + "•••" + value.substring(at)
    }
}

internal object NetworkInputValidator {
    fun baseUrl(raw: String): HttpUrl? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val url = value.toHttpUrlOrNull() ?: return null
        return url.takeIf {
            it.isHttps &&
                it.host.isNotBlank() &&
                it.username.isEmpty() &&
                it.password.isEmpty() &&
                it.querySize == 0 &&
                it.fragment == null
        }
    }

    fun token(raw: String?): String? = headerSecret(raw, 8 * 1024)

    fun headerSecret(raw: String?, maxLength: Int): String? = raw?.takeIf {
        it.length in 1..maxLength && it.none(::isHeaderControlCharacter) && it == it.trim()
    }

    fun displayName(raw: String?): String? = raw?.let { normalizedText(it, 160) }

    fun googleWebClientId(raw: String?): String? = raw?.trim()?.takeIf {
        it.length in 1..512 && !it.any(::isControlCharacter)
    }

    /** يقبل كتابات سعودية مألوفة لكنه يخرج دائمًا E.164 السعودي فقط. */
    fun saudiE164(raw: String): String? {
        val compact = buildString {
            raw.trim().forEach { character ->
                when {
                    character in '0'..'9' || character == '+' -> append(character)
                    character in '\u0660'..'\u0669' -> append('0' + (character.code - '\u0660'.code))
                    character in '\u06f0'..'\u06f9' -> append('0' + (character.code - '\u06f0'.code))
                    character.isWhitespace() || character == '-' || character == '(' || character == ')' -> Unit
                    else -> return null
                }
            }
        }
        val national = when {
            SAUDI_E164.matches(compact) -> return compact
            SAUDI_INTL_PREFIX.matches(compact) -> compact.substring(2)
            SAUDI_COUNTRY_PREFIX.matches(compact) -> compact
            SAUDI_LOCAL_PREFIX.matches(compact) -> "966${compact.substring(1)}"
            SAUDI_BARE_PREFIX.matches(compact) -> "966$compact"
            else -> return null
        }
        return "+$national".takeIf(SAUDI_E164::matches)
    }

    /** A Saudi (+9665…) or Jordanian (+9627[789]…) mobile in E.164, the numbers the phone sign-in accepts (0060). */
    fun mobileE164(raw: String): String? {
        saudiE164(raw)?.let { return it }
        val compact = buildString {
            raw.trim().forEach { character ->
                when {
                    character in '0'..'9' || character == '+' -> append(character)
                    character in '٠'..'٩' -> append('0' + (character.code - '٠'.code))
                    character in '۰'..'۹' -> append('0' + (character.code - '۰'.code))
                    character.isWhitespace() || character == '-' || character == '(' || character == ')' -> Unit
                    else -> return null
                }
            }
        }
        val national = when {
            JORDAN_E164.matches(compact) -> return compact
            compact.startsWith("00962") -> compact.substring(2)
            compact.startsWith("962") -> compact
            compact.startsWith("07") -> "962${compact.substring(1)}"
            else -> return null
        }
        return "+$national".takeIf(JORDAN_E164::matches)
    }

    fun httpsUrl(raw: String): Boolean {
        if (raw.length > 2_048 || raw.any(::isControlCharacter)) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        return url.isHttps && url.host.isNotBlank() && url.username.isEmpty() && url.password.isEmpty()
    }

    fun deviceId(raw: String?): String? = raw?.let { value ->
        val normalized = value.trim()
        normalized.takeIf {
            it.toByteArray(Charsets.UTF_8).size in 16..256 && !it.any(::isControlCharacter)
        }
    }

    fun activationCode(raw: String): String? = normalizedText(raw, 128)?.uppercase(Locale.ROOT)

    private fun normalizedText(raw: String, maxLength: Int): String? {
        val value = raw.trim()
        return value.takeIf { it.length in 1..maxLength && !it.any(::isControlCharacter) }
    }

    private fun isHeaderControlCharacter(character: Char): Boolean =
        character.code < 0x20 || character.code == 0x7f

    private fun isControlCharacter(character: Char): Boolean = character.code < 0x20 || character.code == 0x7f

    private val SAUDI_E164 = Regex("^\\+9665\\d{8}$")
    private val SAUDI_INTL_PREFIX = Regex("^009665\\d{8}$")
    private val SAUDI_COUNTRY_PREFIX = Regex("^9665\\d{8}$")
    private val SAUDI_LOCAL_PREFIX = Regex("^05\\d{8}$")
    private val SAUDI_BARE_PREFIX = Regex("^5\\d{8}$")
    private val JORDAN_E164 = Regex("^\\+9627[789]\\d{7}$")
}

internal object GoogleNonce {
    private val secureRandom = SecureRandom()

    fun create(): GoogleNonceValue {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        val raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return GoogleNonceValue(raw = raw, sha256 = sha256Hex(raw))
    }

    internal fun sha256Hex(raw: String): String = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(Locale.ROOT, byte.toInt() and 0xff) }
}
