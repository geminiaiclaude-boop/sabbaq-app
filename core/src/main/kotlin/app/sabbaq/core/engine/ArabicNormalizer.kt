package app.sabbaq.core.engine

/**
 * Arabic text as one form for matching (Gemini 279 #102): the presentation forms a text may carry (U+FE70–FEFC, the
 * lam-alef ligatures «ﻻ ﻷ ﻹ ﻵ» among them) as their letters, and for comparing only the letters written several ways
 * as one: alef with or without hamza or madda, taa marbuta as haa, alef maqsura as yaa. Values (a fare, minutes) are
 * never read from the unified text, only compared through it. No java.text: the engine also runs as JavaScript.
 */
object ArabicNormalizer {
    /** Each base letter and how many presentation forms it has, in Unicode's order from U+FE80. */
    private val FORMS_B: List<Pair<String, Int>> = listOf(
        "ء" to 1, "آ" to 2, "أ" to 2, "ؤ" to 2, "إ" to 2, "ئ" to 4, "ا" to 2, "ب" to 4, "ة" to 2, "ت" to 4, "ث" to 4,
        "ج" to 4, "ح" to 4, "خ" to 4, "د" to 2, "ذ" to 2, "ر" to 2, "ز" to 2, "س" to 4, "ش" to 4, "ص" to 4, "ض" to 4,
        "ط" to 4, "ظ" to 4, "ع" to 4, "غ" to 4, "ف" to 4, "ق" to 4, "ك" to 4, "ل" to 4, "م" to 4, "ن" to 4, "ه" to 4,
        "و" to 2, "ى" to 2, "ي" to 4, "لآ" to 2, "لأ" to 2, "لإ" to 2, "لا" to 2,
    )
    private val TABLE: Map<Char, String> = HashMap<Char, String>().also { map ->
        var code = 0xFE80
        for ((letters, count) in FORMS_B) repeat(count) { map[code.toChar()] = letters; code++ }
    }

    /** True when [s] holds a presentation form, so most text is returned as it is without a copy. */
    private fun hasForms(s: String): Boolean = s.any { it in '\uFE70'..'\uFEFC' }

    /** [s] with its presentation forms written as letters; the short vowels' forms (U+FE70–FE7F) dropped. */
    fun letters(s: String): String {
        if (!hasForms(s)) return s
        val out = StringBuilder(s.length + 4)
        for (c in s) {
            when {
                c in '\uFE70'..'\uFE7F' -> Unit
                else -> out.append(TABLE[c] ?: c.toString())
            }
        }
        return out.toString()
    }

    /** [s] for comparing: [letters], then each letter written several ways as one. */
    fun unify(s: String): String {
        val t = letters(s)
        if (t.none { it in UNIFIED }) return t
        val out = StringBuilder(t.length)
        for (c in t) out.append(when (c) {
            'أ', 'إ', 'آ', 'ٱ' -> 'ا'
            'ة' -> 'ه'
            'ى' -> 'ي'
            else -> c
        })
        return out.toString()
    }
    private const val UNIFIED = "أإآٱةى"
}
