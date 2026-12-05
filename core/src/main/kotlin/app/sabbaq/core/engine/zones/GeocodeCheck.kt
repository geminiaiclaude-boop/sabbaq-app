package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.BilingualTerms
import app.sabbaq.core.engine.DecisionEngine

/**
 * Whether a search service's answer is the place the offer names (owner 2026-11-24). Photon answers «Al Taoubah,
 * Jeddah» with a railway station and «Sharahil Al Manqarah» with a medical centre, and a phone's geocoder answers an
 * unknown street with its city's centre: each was kept as the destination's point when only its distance from the
 * driver was checked, and a wrong point is a wrong zone verdict. An answer is the place only when one of its names
 * shares a specific word of the address's own place (before its district and city), a letter apart for 5+ letters.
 *
 * Audit 27: a specific Arabic word is 3 letters and up (C-02: «فهد», «شفا», «ملز» were dropped, so «طريق الملك فهد» and
 * «حي الشفا» never matched even themselves); cities of both countries and kinds of place are no match alone (C-04:
 * «Amman, Jordan», «Medical Center», «مطعم» matched any answer of the same kind or city); the district or city part of
 * the address is no match for the place (C-04.3); an Arabic word matches its Latin spelling by its consonants and a
 * known term its other language (M-10: «فهد»/«Fahd», «مطار»/«airport»), and «Abdul Rahman» is «Abdulrahman».
 */
object GeocodeCheck {
    private val GENERIC = setOf(
        // Kinds of way, title and filler words.
        "street", "st", "road", "rd", "avenue", "ave", "highway", "hwy", "lane", "branch", "near", "district", "dist",
        "saudi", "arabia", "ksa", "kingdom", "al", "el", "as", "ar", "at", "ad", "an", "az", "ash", "bin", "ibn", "bint",
        "abu", "abd", "abdul", "king", "prince", "princess", "sheikh", "imam", "jordan", "hashemite", "unnamed", "unknown",
        "شارع", "طريق", "حي", "قرب", "بالقرب", "من", "فرع", "ملك", "امير", "اميره", "بن", "بنت", "ابو", "عبد", "شيخ", "امام",
        "سعوديه", "مملكه", "اردن", "اردنيه", "هاشميه",
        // Kinds of place: shared by every mall, hospital or restaurant of a city, never a name by themselves.
        "mall", "hotel", "hospital", "medical", "center", "centre", "clinic", "restaurant", "cafe", "coffee", "school",
        "mosque", "market", "pharmacy", "bank", "station", "tower", "park", "plaza", "complex", "company", "office",
        "مول", "فندق", "مستشفي", "طبي", "طبيه", "مركز", "عياده", "مطعم", "مقهي", "كافيه", "مدرسه", "مسجد", "جامع", "سوق",
        "صيدليه", "بنك", "مصرف", "محطه", "برج", "حديقه", "مجمع", "شركه", "مكتب",
        // Cities of both countries, Latin and Arabic (without «ال»).
        "riyadh", "jeddah", "jiddah", "jedda", "makkah", "mecca", "madinah", "medina", "dammam", "khobar", "dhahran",
        "taif", "tabuk", "abha", "khamis", "mushait", "buraidah", "buraydah", "qassim", "hail", "jazan", "jizan",
        "najran", "yanbu", "jubail", "ahsa", "hofuf", "qatif", "kharj", "baha", "arar", "sakaka", "unaizah",
        "amman", "irbid", "zarqa", "aqaba", "salt", "madaba", "mafraq", "karak", "jerash", "ajloun", "tafilah", "maan",
        "رياض", "جده", "مكه", "مدينه", "منوره", "دمام", "خبر", "ظهران", "طايف", "تبوك", "ابها", "خميس", "مشيط",
        "بريده", "قصيم", "حايل", "جازان", "جيزان", "نجران", "ينبع", "جبيل", "احسا", "هفوف", "قطيف", "خرج", "باحه",
        "عرعر", "سكاكا", "عنيزه", "عمان", "اربد", "زرقا", "عقبه", "سلط", "مادبا", "مفرق", "كرك", "جرش", "عجلون",
        "طفيله", "معان",
    )
    private val PARTS = Regex("[,،|]")
    private val NOT_LETTER = Regex("[^a-zء-ي]+")
    // «Abdul Rahman», «Abd al-Aziz», «عبد الله»: one name, written as one word before comparing.
    private val ABD_LATIN = Regex("(?<![a-z0-9])abd(?:\\s*-?\\s*(?:ul|al|el|ur|ar|as))?[\\s-]+(?=[a-z])")
    private val ABD_ARABIC = Regex("(?<![ء-ي])عبد\\s+(?=[ء-ي])")

    private fun isArabic(w: String) = w.any { it in 'ء'..'ي' }

    /** The specific words of [text]: folded, «ال» dropped, numbers, generic words and short words out. */
    fun words(text: String): Set<String> = DecisionEngine.fold(text)
        .replace(ABD_LATIN, "abdul").replace(ABD_ARABIC, "عبد")
        .split(NOT_LETTER)
        .map { if (it.startsWith("ال") && it.length >= 5) it.substring(2) else it }
        .filter { it.isNotEmpty() && it !in GENERIC && it.length >= (if (isArabic(it)) 3 else 4) }
        .toSet()

    /** The words of a name with every known term's other language beside it (BilingualTerms). */
    private fun withTerms(ws: Set<String>): Set<String> = ws.flatMapTo(HashSet()) { w -> BilingualTerms.expand(w) + w }

    /**
     * True when one of [names] (every name the service gives the answer) shares a specific word of [address]'s own
     * place: the part before its first comma, or, when that part has no specific word, the whole address.
     */
    fun sameName(address: String, names: List<String>): Boolean {
        val own = words(address.split(PARTS).first())
        val wanted = own.ifEmpty { words(address) }
        if (wanted.isEmpty()) return false
        val got = withTerms(names.flatMap { words(it) }.toSet())
        return withTerms(wanted).any { w ->
            w in got || got.any { g ->
                (w.length >= 5 && g.length >= 5 && isArabic(w) == isArabic(g) && PoiIndex.withinEdits(1, w, g)) ||
                    (isArabic(w) != isArabic(g) && sameSound(w, g))
            }
        }
    }

    /** An Arabic word and a Latin one with the same consonants: «فهد»/«fahd», «محمد»/«mohammed», «عوف»/«awf». */
    private fun sameSound(a: String, b: String): Boolean {
        val ar = if (isArabic(a)) a else b
        val la = if (isArabic(a)) b else a
        val x = arabicConsonants(ar)
        return x.length >= 3 && x == latinConsonants(la)
    }

    private val ARABIC_SOUND = mapOf(
        'ب' to "b", 'ت' to "t", 'ث' to "th", 'ج' to "j", 'ح' to "h", 'خ' to "kh", 'د' to "d", 'ذ' to "dh", 'ر' to "r",
        'ز' to "z", 'س' to "s", 'ش' to "sh", 'ص' to "s", 'ض' to "d", 'ط' to "t", 'ظ' to "z", 'غ' to "gh", 'ف' to "f",
        'ق' to "k", 'ك' to "k", 'ل' to "l", 'م' to "m", 'ن' to "n", 'ه' to "h", 'و' to "w",
    )

    private fun arabicConsonants(w: String): String = collapse(w.mapNotNull { ARABIC_SOUND[it] }.joinToString(""))

    private fun latinConsonants(w: String): String = collapse(w.filter { it.isLetter() && it !in "aeiouy" }.replace('q', 'k'))

    private fun collapse(s: String): String = buildString { for (c in s) if (isEmpty() || last() != c) append(c) }
}
