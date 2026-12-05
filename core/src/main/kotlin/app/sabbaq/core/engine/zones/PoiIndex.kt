package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/** `unit` (ResolvedCoords): the anchored point, the match kind and its precision. */
data class ResolvedCoords(
    val point: DoubleArray?,
    val matchType: String?,
    val precisionM: Double,
)

/**
 * The reference engine's address → point cache (`I70` + `item`). Keys are folded address texts; each value
 * is `{"lat","lng"}` or `{"points":[{"lat","lng"},…]}`. Lookup tries the exact key, the key with
 * its number-only words dropped, then fuzzy word matches, keeps candidates in the driver's
 * region or within the given distance, and anchors on the one nearest the driver.
 */
/** The street words a Latin name drops and the «son of» words it unifies; the engine policy may change both (schema 8). */
data class SkeletonWords(val drop: Set<String>, val son: Set<String>) {
    companion object {
        val BUILT_IN = SkeletonWords(PoiIndex.SKELETON_DROP, PoiIndex.SON)
    }
}

class PoiIndex(private val root: JsonObject) {
    private class Slice(val key: String, val tokens: List<String>, val distinct: String?)

    // A «not found» answer kept to stop asking again ({"points":[], "nf":…}) places nothing: it is no name to match
    // (audit 27 M-05.4: it was indexed and could win a near match over a real place).
    private val placed: List<String> = root.keys.filter { k -> (root[k] as? JsonObject)?.let { points(it).isNotEmpty() } == true }

    private val slices: List<Slice> = placed.mapNotNull { key ->
        val tokens = tokens(key)
        if (tokens.isEmpty()) null else Slice(key, tokens, distinctToken(tokens))
    }

    /** Every key by its Latin spelling skeleton ([latinSkeleton]), built on the phone for the words in force. */
    @app.sabbaq.core.Shared private var skeletons: Pair<SkeletonWords, Map<String, List<String>>>? = null

    private fun bySkeleton(words: SkeletonWords): Map<String, List<String>> {
        skeletons?.takeIf { it.first == words }?.let { return it.second }
        val map = placed.mapNotNull { k -> latinSkeleton(k, words)?.let { it to k } }.groupBy({ it.first }, { it.second })
        skeletons = words to map
        return map
    }

    /**
     * Builds the spelling index ahead, off the offer's path (audit 08 UPG-08): the first near match built it for every
     * name (41 635 in Riyadh) while an offer waited, and every new cached address made a new index to build again.
     */
    fun warmSkeletons(words: SkeletonWords) { bySkeleton(words); codesByPrefix.size }

    /**
     * The word-by-word match needs a shared specific word of 4+ letters (tokensMatch) or a near-equal distinct word
     * (nearSame): names are looked up by those instead of walking all of them (12 ms over Riyadh's 41 635 names).
     */
    private val byWord: Map<String, List<Slice>> = HashMap<String, MutableList<Slice>>().also { m ->
        for (s in slices) for (t in s.tokens.toSet()) if (t.length >= 4 && t !in GENERIC) m.getOrPut(t) { ArrayList() } += s
    }
    private val byDistinct: Map<String, List<Slice>> = HashMap<String, MutableList<Slice>>().also { m ->
        for (s in slices) s.distinct?.let { d -> m.getOrPut("${d[0]}${d.length}") { ArrayList() } += s }
    }

    val size: Int get() = root.size

    /** `item.listener`. */
    fun resolve(address: String, driverLat: Double, driverLng: Double, maxKm: Double, words: SkeletonWords = SkeletonWords.BUILT_IN): ResolvedCoords {
        val key = DecisionEngine.fold(address)
        class Hit(val kind: String, val key: String, val value: JsonObject)
        val hits = ArrayList<Hit>()
        (root[key] as? JsonObject)?.let { hits += Hit("exact", key, it) }
        val stripped = withoutNumberWords(key)
        var strippedHit = false
        if (hits.isEmpty() && stripped != key) {
            (root[stripped] as? JsonObject)?.let { hits += Hit("exact", stripped, it); strippedHit = true }
        }
        // The same street spelt another way: Jeeny writes Google's «Abdul Rahman Ibn Awf Rd», the city file has
        // «Abdul Rahman Bin Owf St» (2026-11-13: 283 offers rejected as «place unknown» for want of this match).
        // The skeleton drops every vowel, so «Mahmoud» and «Muhammad» share one: only a spelling close word by word
        // ([sameSpelling]) is the same name and a firm point; any other skeleton hit is a guess, treated as fuzzy (a
        // wrong-place guess must never reject, rule 1.5).
        if (hits.isEmpty()) latinSkeleton(key, words)?.let { sk ->
            bySkeleton(words)[sk]?.forEach { k ->
                (root[k] as? JsonObject)?.let { hits += Hit(if (sameSpelling(key, k, words)) "exact" else "fuzzy", k, it) }
            }
            // A same-spelt name is the place: the guesses that only share its skeleton are not mixed in (audit A2-04).
            if (hits.any { it.kind == "exact" }) hits.retainAll { it.kind == "exact" }
        }
        // The word-by-word scan walks every name (12 ms over Riyadh's 41 635 on a desktop, more on a phone, while the
        // offer waits): only when nothing above matched.
        val tokens = if (hits.isEmpty()) tokens(key) else emptyList()
        if (tokens.isNotEmpty()) {
            val distinct = distinctToken(tokens)
            val candidates = LinkedHashSet<Slice>()
            for (t in tokens) if (t.length >= 4 && t !in GENERIC) byWord[t]?.let(candidates::addAll)
            if (distinct != null) for (len in distinct.length - 1..distinct.length + 1) byDistinct["${distinct[0]}$len"]?.let(candidates::addAll)
            for (s in candidates) {
                if (s.key == key || (strippedHit && s.key == stripped)) continue
                if (tokensMatch(tokens, s.tokens) || nearSame(distinct, s.distinct)) {
                    (root[s.key] as? JsonObject)?.let { hits += Hit("fuzzy", s.key, it) }
                }
            }
        }
        if (hits.isEmpty()) return ResolvedCoords(null, null, 500.0)
        val points = ArrayList<DoubleArray>()
        val precision = ArrayList<Double>()
        // Each point keeps the kind of the hit it came from: the point chosen says how firm it is (audit A2-04).
        val kinds = ArrayList<String>()
        for (h in hits) {
            val pts = points(h.value)
            // A name's points cover its street: the destination is anywhere along it (Gemini 279 #104: a fixed 1500 m
            // called a six-kilometre road firmly outside a zone it crosses).
            val p = maxOf(precisionM(pts.size, h.kind, h.key), spreadM(pts))
            for (pt in pts) { points += pt; precision += p; kinds += h.kind }
        }
        if (points.isEmpty()) return ResolvedCoords(null, null, 500.0)
        val driverKnown = !(driverLat == 0.0 && driverLng == 0.0)
        val candidates: List<Int> = if (maxKm <= 0.0 || !driverKnown) {
            points.indices.toList()
        } else {
            val region = region(driverLat, driverLng)
            points.indices.filter { i ->
                (region >= 0 && region(points[i][0], points[i][1]) == region) ||
                    ZoneGeo.haversineKm(driverLat, driverLng, points[i][0], points[i][1]) <= maxKm
            // A name known only far from the driver places nothing here, and is no exact match that would bar the district
            // its address names (audit 27 H-01).
            }.ifEmpty { return ResolvedCoords(null, null, 500.0) }
        }
        val chosen = if (driverKnown) {
            candidates.minByOrNull { ZoneGeo.haversineKm(driverLat, driverLng, points[it][0], points[it][1]) } ?: candidates.first()
        } else candidates.first()
        return ResolvedCoords(points[chosen], kinds[chosen], precision[chosen])
    }

    /** `item.callback`: the point stored under a national short address, nearest the driver. */
    /**
     * The points of other national short addresses in the cache with [code]'s four letters (region, city, district):
     * the district a code names before its own building is known.
     */
    /** The cached national codes by their four letters, built once with the index (audit 27 H-07.4: a walk over every key). */
    private val codesByPrefix: Map<String, List<String>> by lazy {
        root.keys.filter { it.length == 8 && it.take(4).all(Char::isLetter) && it.drop(4).all(Char::isDigit) }.groupBy { it.take(4) }
    }

    fun nationalPrefix(code: String): List<DoubleArray> {
        if (code.length < 8) return emptyList()
        return codesByPrefix[code.substring(0, 4)].orEmpty().asSequence().filter { it != code && it.length == code.length }
            .flatMap { k -> (root[k] as? JsonObject)?.let { points(it) }.orEmpty().asSequence() }.take(20).toList()
    }

    fun nationalCode(code: String, driverLat: Double, driverLng: Double): DoubleArray? {
        val value = root[code] as? JsonObject ?: return null
        val pts = points(value)
        if (pts.isEmpty()) return null
        if (driverLat == 0.0 && driverLng == 0.0) return pts.first()
        return pts.minByOrNull { ZoneGeo.haversineKm(driverLat, driverLng, it[0], it[1]) }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val SPLIT = Regex("[\\s,.\\-]+")
        private val NOT_LATIN = Regex("[^a-z0-9]+")
        // Words as [tokens] gives them: folded, Arabic without its article («الشارع» is «شارع»). Both sets are folded
        // once here, so a word written as people write it («مستشفى») meets the folded address («مستشفي»; audit H-7).
        internal val GENERIC = setOf("street", "road", "ave", "avenue", "blvd", "boulevard", "circle", "square", "building", "tower",
            "near", "hwy", "highway", "dist", "district", "the",
            "شارع", "طريق", "دوار", "حي", "ميدان", "مبنى", "برج", "عماره", "مجمع", "مستشفى", "جامعه", "مركز").map(DecisionEngine::fold).toSet()
        // The cities of the reference engine's circles ([REGIONS]), in both languages (audit A2-09: three were known).
        internal val CITIES = setOf("amman", "عمان", "riyadh", "رياض", "jeddah", "jedda", "جده", "makkah", "mecca", "مكه",
            "madinah", "medina", "مدينه", "dammam", "دمام", "khobar", "خبر", "taif", "طايف", "طائف", "buraydah", "بريده",
            "tabuk", "تبوك", "abha", "ابها", "jazan", "jizan", "جازان", "hail", "حايل", "irbid", "اربد", "zarqa", "زرقاء",
            "زرقا", "aqaba", "عقبه",
            // More cities around the circles (audit 27 M-05).
            "dhahran", "ظهران", "jubail", "جبيل", "yanbu", "ينبع", "najran", "نجران", "ahsa", "احساء", "hofuf", "هفوف",
            "kharj", "خرج", "madaba", "مادبا", "salt", "سلط").map(DecisionEngine::fold).toSet()

        /** The reference engine's 14 city circles (`P20.process`: lat, lng, radius km): Saudi cities, then Jordan. */
        private val REGIONS = arrayOf(
            doubleArrayOf(24.71, 46.68, 60.0), doubleArrayOf(21.54, 39.19, 55.0), doubleArrayOf(21.42, 39.83, 30.0),
            doubleArrayOf(24.47, 39.61, 40.0), doubleArrayOf(26.42, 50.09, 60.0), doubleArrayOf(21.27, 40.42, 35.0),
            doubleArrayOf(26.33, 43.97, 40.0), doubleArrayOf(28.38, 36.57, 35.0), doubleArrayOf(18.22, 42.51, 40.0),
            doubleArrayOf(16.89, 42.57, 30.0), doubleArrayOf(27.51, 41.69, 30.0), doubleArrayOf(31.95, 35.93, 45.0),
            doubleArrayOf(32.55, 35.85, 30.0), doubleArrayOf(29.53, 35.01, 25.0),
        )

        fun parse(cacheJson: String?): PoiIndex? = cacheJson?.takeIf { it.isNotBlank() }
            ?.let { runCatching { PoiIndex(json.parseToJsonElement(it).jsonObject) }.getOrNull() }

        /** `P20.provider`: index of the nearest city circle containing the point, or -1. */
        fun region(lat: Double, lng: Double): Int {
            var best = -1
            var bestKm = Double.MAX_VALUE
            for (i in REGIONS.indices) {
                val km = ZoneGeo.haversineKm(lat, lng, REGIONS[i][0], REGIONS[i][1])
                if (km <= REGIONS[i][2] && km < bestKm) { best = i; bestKm = km }
            }
            return best
        }

        /** Street kinds, side words and articles that Latin spellings add or drop for the same street. */
        val SKELETON_DROP = setOf("st", "street", "rd", "road", "ave", "av", "avenue", "blvd", "boulevard", "dist",
            "district", "branch", "near", "service", "hwy", "highway", "expy", "expressway", "fwy", "ln", "lane", "dr", "drive",
            "al", "el", "ar", "as", "an", "at", "ad", "az", "ash", "ath", "adh", "the", "of")
        val SON = setOf("ibn", "bin", "bn", "ben", "ebn")

        /**
         * The consonants of a Latin street name, without the words above: «Abdul Rahman Ibn Awf Rd», «Abdul Rahman Bin
         * Owf St» and «Abdulrahman Bin Owf» are all «bdlrhmnbnwf». Vowels and y differ between spellings of one Arabic
         * name; q is k, doubled letters are one. Null for a name with Arabic letters or under 5 consonants.
         */
        fun latinSkeleton(text: String, words: SkeletonWords = SkeletonWords.BUILT_IN): String? {
            if (text.any { it in '\u0600'..'\u06FF' }) return null
            val sb = StringBuilder()
            for (raw in text.lowercase().split(NOT_LATIN)) {
                if (raw.isEmpty() || raw.all { it.isDigit() } || raw in words.drop) continue
                val letters = raw.filter { it.isLetter() }
                // A closing «h» after a vowel is the Arabic «ة»: «Rawdah» and «Rawda» are one name (audit 27 M-05.1).
                val word = if (raw in words.son) "bn"
                    else if (letters.length > 3 && letters.last() == 'h' && letters[letters.length - 2] in "aeiou") letters.dropLast(1) else letters
                for (c in word) {
                    val k = if (c == 'q') 'k' else c
                    if (k in "aeiouy") continue
                    if (sb.isNotEmpty() && sb[sb.length - 1] == k) continue
                    sb.append(k)
                }
            }
            return sb.takeIf { it.length >= 5 }?.toString()
        }

        /**
         * Whether two Latin names whose skeletons agree are one name spelt two ways: the words [latinSkeleton] keeps,
         * «son of» unified, compared word by word (two edits, one for a word of 4 letters or fewer: «Awf»/«Owf»,
         * «Naqib»/«Naqeeb»), or as one run of letters within two edits when the words were split differently
         * («Abdulrahman»/«Abdul Rahman»). «Mahmoud»/«Muhammad» is not.
         */
        fun sameSpelling(a: String, b: String, words: SkeletonWords = SkeletonWords.BUILT_IN): Boolean {
            fun kept(text: String) = text.lowercase().split(NOT_LATIN)
                .filter { it.isNotEmpty() && !it.all(Char::isDigit) && it !in words.drop }
                .map { if (it in words.son) "bin" else it }
            val x = kept(a)
            val y = kept(b)
            if (x.isEmpty() || y.isEmpty()) return false
            if (x.size == y.size) return x.indices.all { i -> withinEdits(if (maxOf(x[i].length, y[i].length) <= 4) 1 else 2, x[i], y[i]) }
            return withinEdits(2, x.joinToString(""), y.joinToString(""))
        }

        /** Equal, or one change apart: a letter changed, added, dropped, or two neighbours swapped. */
        private fun withinOne(a: String, b: String): Boolean {
            if (a == b) return true
            if (a.length == b.length) {
                var i = 0
                while (i < a.length && a[i] == b[i]) i++
                var j = a.length - 1
                while (j > i && a[j] == b[j]) j--
                return j == i || (j == i + 1 && a[i] == b[j] && a[j] == b[i])
            }
            val (s, l) = if (a.length < b.length) a to b else b to a
            var i = 0
            while (i < s.length && s[i] == l[i]) i++
            return s.regionMatches(i, l, i + 1, s.length - i)
        }

        /** `item.observer`: words of 3+ characters that are not only digits. */
        fun tokens(text: String): List<String> =
            text.split(SPLIT).filter { w -> w.length >= 3 && w.any { !it.isDigit() } }.map(::withoutArticle)

        /**
         * An Arabic word without its article: one source writes «العليا», another «عليا» (audit A2-09: the first-letter and
         * word matches never met). Kept when what is left is under three letters («الم»).
         */
        fun withoutArticle(w: String): String =
            if (w.length >= 5 && w.startsWith("ال") && w[2] in '؀'..'ۿ') w.substring(2) else w

        /** `item.provider`: the single word that is neither generic nor a city, else null. */
        fun distinctToken(tokens: List<String>): String? {
            var found: String? = null
            for (t in tokens) {
                if (t in GENERIC || t in CITIES) continue
                if (found != null) return null
                found = t
            }
            return found
        }

        /** `item.controller`: drop the number-only words when the key has digits. */
        fun withoutNumberWords(key: String): String {
            if (key.none { it.isDigit() }) return key
            // A comma beside a number is no part of the name (M-05.3: «ali ibn al naqib, 4119» kept «naqib,»).
            val words = key.replace(',', ' ').replace('،', ' ').split(' ').filter { it.isNotEmpty() }
            val kept = words.filter { w -> w.isEmpty() || w.any { !it.isDigit() } }
            if (kept.size == words.size || kept.isEmpty()) return key
            return kept.joinToString(" ").trim()
        }

        /**
         * `item.dispatch`: every word of the shorter list (≥ 2 words) is in the other, or a typo
         * of one (same first letter, 1 edit up to 6 letters, 2 above 4 letters… as the reference engine), at
         * least one shared word is a specific 4+ letter word, and at most half the words are typos.
         */
        fun tokensMatch(a: List<String>, b: List<String>): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            val (small, large) = if (a.size <= b.size) a to b else b to a
            if (small.size < 2) return false
            var misses = 0
            var strong = false
            for (s in small) {
                if (s in large) {
                    if (s.length >= 4 && s !in GENERIC) strong = true
                    continue
                }
                misses++
                val typo = large.any { t ->
                    when {
                        s == t -> true
                        s.isEmpty() || t.isEmpty() || s[0] != t[0] -> false
                        else -> {
                            val m = maxOf(s.length, t.length)
                            val k = if (m <= 4) 0 else if (m <= 6) 1 else 2
                            k > 0 && withinEdits(k, s, t)
                        }
                    }
                }
                if (!typo) return false
            }
            if (!strong) return false
            return misses <= maxOf(1, small.size / 2)
        }

        /** `item.manager`: equal, or 5+ letters with the same first letter and one edit apart. */
        fun nearSame(a: String?, b: String?): Boolean {
            if (a == null || b == null) return false
            if (a == b) return true
            return a.length >= 5 && b.length >= 5 && a[0] == b[0] && withinEdits(1, a, b)
        }

        /** `item.builder`: optimal string alignment distance (adjacent swaps count once) ≤ [k]. */
        fun withinEdits(k: Int, a: String, b: String): Boolean {
            if (kotlin.math.abs(a.length - b.length) > k) return false
            // One edit, the common case, without the three rows (audit 27 N-02.3).
            if (k == 1) return withinOne(a, b)
            val n = a.length
            val m = b.length
            var prev2 = IntArray(m + 1)
            var prev = IntArray(m + 1) { it }
            var cur = IntArray(m + 1)
            for (i in 1..n) {
                cur[0] = i
                var rowMin = i
                for (j in 1..m) {
                    var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, prev2[j - 2] + 1)
                    cur[j] = v
                    if (v < rowMin) rowMin = v
                }
                if (rowMin > k) return false
                val t = prev2; prev2 = prev; prev = cur; cur = t
            }
            return prev[m] <= k
        }

        /** `item.process`: the `points` list, else the single lat/lng. */
        fun points(value: JsonObject): List<DoubleArray> {
            val arr = value["points"] as? JsonArray
            if (arr != null && arr.isNotEmpty()) {
                val out = arr.mapNotNull { p ->
                    val o = p as? JsonObject ?: return@mapNotNull null
                    val lat = o["lat"]?.asPrimitive?.doubleOrNull
                    val lng = o["lng"]?.asPrimitive?.doubleOrNull
                    if (lat == null || lng == null || lat.isNaN() || lng.isNaN()) null else doubleArrayOf(lat, lng)
                }
                if (out.isNotEmpty()) return out
            }
            val lat = value["lat"]?.asPrimitive?.doubleOrNull
            val lng = value["lng"]?.asPrimitive?.doubleOrNull
            return if (lat == null || lng == null || lat.isNaN() || lng.isNaN()) emptyList() else listOf(doubleArrayOf(lat, lng))
        }

        /** `item.execute`: street-like or multi-point matches are broad. */
        // Names of a whole street, square or district, not one building (audit A2-09: «دوار», «ميدان» and «avenue» were not).
        private val BROAD_START = listOf("طريق ", "شارع ", "حي ", "دوار ", "ميدان ", "الطريق ", "الشارع ", "الحي ", "الدوار ", "الميدان ")
        private val BROAD_END = listOf(" street", " road", " rd", " st", " avenue", " ave", " highway", " hwy", " district")
        private val BROAD_WORDS = setOf("street", "road", "rd", "avenue", "ave", "highway", "hwy", "district", "طريق", "شارع", "حي", "دوار", "ميدان")

        /** Half the diagonal of [pts]'s box in metres, at most 10 km; 0 for one point. */
        fun spreadM(pts: List<DoubleArray>): Double {
            if (pts.size < 2) return 0.0
            var minLat = 90.0; var maxLat = -90.0; var minLng = 180.0; var maxLng = -180.0
            for (p in pts) {
                minLat = minOf(minLat, p[0]); maxLat = maxOf(maxLat, p[0]); minLng = minOf(minLng, p[1]); maxLng = maxOf(maxLng, p[1])
            }
            return (ZoneGeo.haversineKm(minLat, minLng, maxLat, maxLng) * 1000.0 / 2.0).coerceAtMost(10_000.0)
        }

        fun precisionM(pointCount: Int, kind: String, key: String): Double {
            // A street word anywhere, not only at the end (M-05.2: «king fahd road, riyadh» ends with its city).
            val broad = BROAD_START.any { key.startsWith(it) } || BROAD_END.any { key.endsWith(it) } || pointCount > 1 ||
                key.split(' ', ',', '،').any { it in BROAD_WORDS }
            return when {
                kind == "exact" && !broad -> 120.0
                kind == "exact" -> 1500.0
                broad -> 2500.0
                else -> 500.0
            }
        }
    }
}
