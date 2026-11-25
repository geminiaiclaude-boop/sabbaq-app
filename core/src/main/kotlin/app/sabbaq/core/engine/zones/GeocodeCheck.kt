package app.sabbaq.core.engine.zones

/**
 * Whether a search service's answer is the place the offer names (owner 2026-11-24). Photon answers «Al Taoubah,
 * Jeddah» with a railway station and «Sharahil Al Manqarah» with a medical centre, and a phone's geocoder answers an
 * unknown street with its city's centre: each was kept as the destination's point when only its distance from the
 * driver was checked, and a wrong point is a wrong zone verdict. An answer is the place only when one of its names
 * shares a specific word of the address (4+ letters; one letter apart for 5+), city, street and district words aside.
 */
object GeocodeCheck {
    private val GENERIC = setOf(
        "street", "st", "road", "rd", "avenue", "ave", "highway", "hwy", "lane", "branch", "near", "district", "dist",
        "saudi", "arabia", "ksa", "kingdom", "al", "el", "as", "ar", "at", "ad", "an", "az", "ash", "bin", "ibn", "bint",
        "abu", "abd", "abdul", "king", "prince", "princess", "sheikh", "imam",
        "jeddah", "jiddah", "riyadh", "makkah", "mecca", "madinah", "medina", "dammam", "khobar", "taif", "tabuk",
        "شارع", "طريق", "حي", "قرب", "بالقرب", "من", "فرع", "الملك", "الامير", "الاميره", "بن", "بنت", "ابو", "عبد",
        "جده", "الرياض", "مكه", "المدينه", "المنوره", "الدمام", "الخبر", "الطائف", "تبوك", "السعوديه", "المملكه",
    )
    private val TASHKEEL = Regex("[ً-ٰٟـ]")

    /** The specific words of [text]: lower case, Arabic letters unified and «ال» dropped, numbers and generic words out. */
    fun words(text: String): Set<String> = text.lowercase().replace(TASHKEEL, "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
        .split(Regex("[^a-zء-ي]+"))
        .filter { it.isNotEmpty() && it !in GENERIC }
        .map { if (it.startsWith("ال") && it.length > 4) it.substring(2) else it }
        .filter { it.length >= 4 && it !in GENERIC }
        .toSet()

    /** True when one of [names] (every name the service gives the answer) shares a specific word of [address]. */
    fun sameName(address: String, names: List<String>): Boolean {
        val wanted = words(address)
        if (wanted.isEmpty()) return false
        val got = names.flatMap { words(it) }.toSet()
        return wanted.any { w -> w in got || (w.length >= 5 && got.any { g -> g.length >= 5 && PoiIndex.withinEdits(1, w, g) }) }
    }
}
