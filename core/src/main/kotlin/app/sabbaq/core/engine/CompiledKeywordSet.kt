package app.sabbaq.core.engine

/**
 * A driver's keyword list made ready once (audit 33-02, Gemini 279 #262): split, folded and de-duplicated, with each
 * word's spaced form, instead of on every offer frame. The last few lists are kept by their text, so the include and
 * exclude lists of the settings in force stay ready; a changed list is made ready once, at its first offer.
 */
class CompiledKeywordSet private constructor(val words: List<String>) {
    /** Each word with a hyphen, underscore or slash read as a space (audit 08 UPG-06). */
    val spacedWords: List<String> = words.map(DecisionEngine::spacedForm)
    /** A word holds such a separator: the spaced comparison is needed whatever the address. */
    val anySeparator: Boolean = words.any { k -> k.any(DecisionEngine::isSeparator) }

    companion object {
        private const val KEPT = 4
        // One immutable list written whole: a thread that sees an older one only prepares a list again.
        private var kept: List<Pair<String, CompiledKeywordSet>> = emptyList()

        fun of(csv: String): CompiledKeywordSet {
            val now = kept
            for ((text, set) in now) if (text === csv || text == csv) return set
            val set = CompiledKeywordSet(DecisionEngine.keywords(csv))
            kept = (listOf(csv to set) + now).take(KEPT)
            return set
        }
    }
}

/**
 * The reference engine's text folding without a new string when there is nothing to fold (audit 33-02, Gemini 279 #262):
 * an address seen again on the next frame, or a Latin one, is usually folded already, and every frame built a copy.
 * The same rules as [DecisionEngine.fold], one pass to check, one to build only when needed.
 */
object FastTextNorm {
    fun fold(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val text = ArabicNormalizer.letters(raw)
        if (alreadyFolded(text)) return text
        return DecisionEngine.foldLetters(text)
    }

    /** True when folding would give [text] back unchanged. */
    internal fun alreadyFolded(text: String): Boolean {
        if (text.isEmpty()) return true
        var previousSpace = true
        for (ch in text) {
            if (ch == ' ') { if (previousSpace) return false; previousSpace = true; continue }
            previousSpace = false
            if (ch.isWhitespace() || ch.lowercaseChar() != ch || DecisionEngine.foldChanges(ch)) return false
        }
        return !previousSpace
    }
}
