package app.sabbaq.core.engine

/**
 * Arabic and English names of the same kind of place or city (owner, 2026-11-11: a driver who writes «المطار» must
 * also catch a Jeeny offer shown in English, «King Khalid International Airport», and the other way round).
 * A keyword or zone alias that is one of these terms also matches its other-language forms. Only terms long and
 * distinctive enough to be matched inside an address are listed: no «حي», «st» or «rd», which sit inside other words.
 */
object BilingualTerms {
    private val GROUPS: List<List<String>> = listOf(
        listOf("مطار", "airport"),
        listOf("مستشفى", "hospital"),
        listOf("سفارة", "embassy"),
        listOf("قنصلية", "consulate"),
        listOf("جامعة", "university"),
        listOf("فندق", "hotel"),
        listOf("مسجد", "mosque"),
        listOf("محطة", "station"),
        listOf("ميناء", "port"),
        listOf("كورنيش", "corniche", "kurnaysh"),
        listOf("الحرم", "haram"),
        listOf("مكة", "makkah", "mecca"),
        listOf("المدينة المنورة", "madinah", "medina"),
        listOf("جدة", "jeddah", "jiddah"),
        listOf("الرياض", "riyadh"),
        listOf("الدمام", "dammam"),
        listOf("الخبر", "khobar"),
        listOf("الظهران", "dhahran"),
        listOf("الطائف", "taif"),
        listOf("تبوك", "tabuk"),
        listOf("أبها", "abha"),
        listOf("ينبع", "yanbu"),
        listOf("الأحساء", "ahsa", "hofuf"),
        listOf("بريدة", "buraidah", "buraydah"),
        listOf("حائل", "hail"),
        listOf("جازان", "jazan", "jizan"),
        listOf("نجران", "najran"),
        // Audit 08 UPG-10: the cities and landmarks drivers write in both markets, Jordan's included. Matched as whole
        // words only, like every other-language form, so «park» never catches «parking» nor «salt» «basalt».
        listOf("الجبيل", "jubail"),
        listOf("القطيف", "qatif"),
        listOf("الدرعية", "diriyah"),
        listOf("خميس مشيط", "khamis mushait"),
        listOf("عمان", "amman"),
        listOf("إربد", "irbid"),
        listOf("الزرقاء", "zarqa"),
        listOf("العقبة", "aqaba"),
        listOf("مادبا", "madaba"),
        listOf("السلط", "salt"),
        listOf("مول", "mall"),
        listOf("سوق", "souq", "souk", "market"),
        listOf("حديقة", "park"),
        listOf("شاطئ", "beach"),
        listOf("برج", "tower"),
        listOf("ملعب", "stadium"),
        listOf("وزارة", "ministry"),
        listOf("محكمة", "court"),
        listOf("كلية", "college"),
        listOf("مدرسة", "school"),
    )

    /** The built-in groups alone. */
    val BUILT_IN = Dictionary(GROUPS)

    /** The built-in groups and [extra] ones a policy adds (schema 6, «decision.place_terms»). */
    fun withExtra(extra: List<List<String>>): Dictionary = if (extra.isEmpty()) BUILT_IN else Dictionary(GROUPS + extra)

    /** [BUILT_IN]'s [Dictionary.expand]. */
    fun expand(folded: String): Set<String> = BUILT_IN.expand(folded)

    /** Groups of the same place in both languages; a term in two groups takes both. */
    class Dictionary(groups: List<List<String>>) {
        private val index: Map<String, Set<String>> = HashMap<String, Set<String>>().also { m ->
            for (group in groups) {
                val folded = group.map { DecisionEngine.fold(it).trim() }.filter { it.isNotEmpty() }.toSet()
                for (term in folded) m[term] = m[term].orEmpty() + folded
            }
        }

        /**
         * [folded] and, when it is one of the terms (with or without the Arabic article «ال»), the same term in the
         * other language. Anything else comes back alone.
         */
        fun expand(folded: String): Set<String> {
            val key = folded.trim()
            val group = index[key] ?: (if (key.startsWith("ال")) index[key.removePrefix("ال")] else index["ال$key"])
            return if (group == null) setOf(key) else group + key
        }

        /**
         * A keyword of several words, every one of them a known term (audit 08 UPG-10): «مطار جدة» is in
         * «King Abdulaziz International Airport, Jeddah» when each part stands there as whole words in one of its
         * forms, in any order. A part that is not a known term (a proper name, «مطار الملك خالد») makes it false: the
         * keyword is then matched as the driver wrote it, never widened to «airport» alone. [spaced] is
         * " " + [words] + " " of the address; [keyword] is folded.
         */
        fun compoundIn(spaced: String, keyword: String): Boolean {
            val parts = words(keyword).split(' ').filter { it.isNotEmpty() && it !in CONNECTORS }
            if (parts.size < 2) return false
            var i = 0
            var terms = 0
            while (i < parts.size) {
                // The longest known phrase from here («خميس مشيط» is one term, not two words).
                val span = (minOf(3, parts.size - i) downTo 1).firstOrNull { n -> known(parts.subList(i, i + n).joinToString(" ")) } ?: return false
                val forms = expand(parts.subList(i, i + span).joinToString(" "))
                if (forms.none { wholeWordIn(spaced, it) }) return false
                terms++
                i += span
            }
            return terms >= 2
        }

        private fun known(term: String): Boolean = expand(term).size > 1
    }

    /** Words that join the parts of a place name without being one («مطار في جدة», «port of Jeddah»). */
    private val CONNECTORS = setOf("of", "in", "the", "at", "في", "قرب")

    private val SPACES = Regex("\\s+")

    /** [folded] with every character that is not a letter or a digit as one space. */
    fun words(folded: String): String =
        folded.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(SPACES, " ")

    /**
     * True when [term] stands as whole words in [spaced] (" " + [words] + " "), with or without the Arabic article
     * «ال». The other-language forms are matched this way only: «port» must not catch «airport», nor «haram» «Muharram».
     */
    fun wholeWordIn(spaced: String, term: String): Boolean {
        val w = words(term)
        if (w.length < 2) return false
        if (" $w " in spaced) return true
        return if (w.startsWith("ال")) " ${w.removePrefix("ال")} " in spaced else " ال$w " in spaced
    }
}
