package app.sabbaq.ui

import app.sabbaq.LocaleManager
import java.util.Locale

/** تحقّق محلي محدود قبل أي طلب شبكة؛ لا يفرض سياسة خادم غير مؤكدة. */
internal object UiFormValidation {
    fun activationCodeError(code: String): String? = when {
        code.trim().isEmpty() -> (if (LocaleManager.isArabic()) "أدخل رمز التفعيل أولًا." else "Enter the activation code first.")
        !Regex("^[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){3}$").matches(normalizeActivationCode(code)) &&
            !Regex("^[0-9A-HJKMNP-TV-Z]{16}$").matches(normalizeActivationCode(code)) -> (if (LocaleManager.isArabic()) "أدخل رمزًا صحيحًا من 16 حرفًا ورقمًا." else "Enter a valid 16-character code.")
        else -> null
    }

    /**
     * The code as the server generates it (0001: alphabet 0-9 and A-Z without I, L, O, U): Arabic-Indic digits read as
     * Latin, and the letters a driver confuses with digits read as the digit, since the alphabet has no O, I or L.
     */
    fun normalizeActivationCode(value: String): String = buildString {
        for (ch in value.trim().uppercase(Locale.ROOT)) append(
            when (ch) {
                in '٠'..'٩' -> '0' + (ch - '٠')
                in '۰'..'۹' -> '0' + (ch - '۰')
                'O' -> '0'
                'I', 'L' -> '1'
                else -> ch
            }
        )
    }
}
