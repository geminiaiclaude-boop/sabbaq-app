package app.sabbaq.core.engine

/**
 * A text pattern that reads the same on the phone's JVM and in the remote engine's interpreter (QuickJS, owner
 * 2026-11-17: «المحرك يصلح عن بعد في جميع الجوانب»). Built on kotlin.text.Regex with only the syntax both engines agree
 * on: no `\Q…\E` ([quote] escapes the syntax characters alone, valid in a Unicode JS pattern), no `\p{IsArabic}`
 * ([ARABIC]), no inline `(?i)` (the [ignoreCase] option), and no `\b`, whose letters differ between the two engines
 * ([WORD_START] / [WORD_END] are Unicode letters and digits on both).
 */
class Rx(pattern: String, ignoreCase: Boolean = false) {
    private val regex = Regex(pattern, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())

    /** Whether the pattern occurs anywhere in [text] (java.util.regex `Matcher.find()`). */
    fun found(text: CharSequence): Boolean = regex.containsMatchIn(text)

    /** Whether the whole of [text] matches (`Matcher.matches()`). */
    fun matches(text: CharSequence): Boolean = regex.matches(text)

    /** Whether a match starts at the beginning of [text] (`Matcher.lookingAt()`): the leftmost match, at 0. */
    fun startsWith(text: CharSequence): Boolean = anchored.containsMatchIn(text)
    // Anchored once (Gemini 279 #107): find() walked the whole text when the first match was not at its start.
    private val anchored: Regex by lazy { Regex("^(?:" + regex.pattern + ")", regex.options) }

    /** The first match in [text], whole (`Matcher.group()`), or null. */
    fun first(text: CharSequence): String? = regex.find(text)?.value

    /** The first of [groups] that took part in the first match in [text] (`group(1) ?: group(2)`), or null. */
    fun group(text: CharSequence, vararg groups: Int): String? {
        val m = regex.find(text) ?: return null
        // A group the pattern does not have is no group, never an exception on the reading path (audit 08 UPG-12).
        for (g in groups) if (g in 0 until m.groups.size) m.groups[g]?.value?.let { return it }
        return null
    }

    /** The first match's group [first], or the next ones when it is blank or absent (`group(1)?.takeIf(isNotBlank) ?: group(2)`). */
    fun groupNotBlank(text: CharSequence, vararg groups: Int): String? {
        val m = regex.find(text) ?: return null
        for (g in groups) if (g in 0 until m.groups.size) m.groups[g]?.value?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    /** [text] with every match replaced by [replacement], taken literally. */
    fun replaceAll(text: CharSequence, replacement: String): String = regex.replace(text, Regex.escapeReplacement(replacement))

    companion object {
        /** A pattern that matches nothing: no words, no match (an empty alternation matched every text). */
        val NOTHING = Rx("(?!)")

        /** Arabic letters, the blocks Java's `\p{IsArabic}` covers on screen text. */
        const val ARABIC = "[\\u0600-\\u06FF\\u0750-\\u077F\\u08A0-\\u08FF\\uFB50-\\uFDFF\\uFE70-\\uFEFF]"

        /** Not after / not before a Unicode letter or digit: a whole word on both engines. */
        const val WORD_START = "(?<![\\p{L}\\p{N}_])"
        const val WORD_END = "(?![\\p{L}\\p{N}_])"

        /** [word] as literal text inside a pattern: only the syntax characters escaped, as a Unicode JS pattern requires. */
        fun quote(word: String): String = buildString(word.length + 8) {
            for (c in word) {
                if (c in SYNTAX) append('\\')
                append(c)
            }
        }

        private const val SYNTAX = "\\^$.|?*+()[]{}/"
    }
}
