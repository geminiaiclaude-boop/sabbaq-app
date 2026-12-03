package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine

/**
 * The district an offer's address names, from the city's district outlines on the phone (owner 2026-11-24: a place
 * written on the offer card that Sabbaq does not place is Sabbaq's defect). Jeeny writes «place, district» —
 * «Bosna Grill بوسنا جريل, As Salamah», «… ، حي المروة، جدة» — and a whole address is no name in the city's names
 * file, while its district is one of the city's outlines (PlaceReplay on the fleet's cards). A part of the address is
 * the district only when it is one of the district's own names (Arabic, or the Latin name the map gives it, a letter
 * apart per word at most) and of one district alone: a wrong district would reject a good offer, so a guess by
 * sound is never made (consonant matching named الغربية for «Al Ghurabi», 2026-11-24). The district is an area, not a
 * point: [relation] says whether it lies wholly inside a zone, wholly outside, or across its edge (then it decides
 * nothing).
 */
object DistrictMatch {
    // A comma, or a dash or slash with spaces round it: Jeeny writes «حي مدائن الفهد - Abbad Ibn Qays, JIMA3211», the
    // district and the street one part (audit 08 UPG-08). A name's own hyphen («Al-Olaya») has no spaces and stays.
    private val SPLIT = Regex("[,،|\\n]|\\s[-–—/]\\s")
    private val LATIN_ARTICLES = setOf("al", "el", "as", "ar", "at", "ad", "an", "az", "ash", "adh", "ath")
    private val LATIN_NOISE = setOf("district", "dist", "hayy", "hay", "hai", "near", "saudi", "arabia", "ksa", "jordan", "quarter",
        "neighborhood", "neighbourhood", "suburb", "area", "city", "kingdom",
        // The cities around the district are no part of its name (audit 27 H-02).
        "riyadh", "jeddah", "jiddah", "makkah", "mecca", "madinah", "medina", "dammam", "khobar", "dhahran", "taif",
        "tabuk", "abha", "buraidah", "hail", "jazan", "najran", "yanbu", "jubail", "hofuf", "qatif", "amman", "irbid",
        "zarqa", "aqaba", "salt", "madaba", "mafraq", "karak")
    private val ARABIC_NOISE = setOf("حي", "قرب", "بالقرب", "من", "منطقه", "مدينه")
    private val TASHKEEL = Regex("[ً-ٰٟـ]")
    // Invisible direction marks Android and the ride apps put into addresses (audit 08 UPG-06).
    private val BIDI = Regex("[\\u200B-\\u200F\\u061C\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")

    private class Keys(val list: List<CityIndex.District>, val arabic: Map<String, List<CityIndex.District>>,
                       val latin: List<Pair<List<String>, CityIndex.District>>)

    /** The keys of the city's districts, built once per list: an offer waits on [find], never on rebuilding them. */
    @app.sabbaq.core.Shared private var keys: Keys? = null

    private fun keysOf(districts: List<CityIndex.District>): Keys = keys?.takeIf { it.list === districts } ?: run {
        val arabic = HashMap<String, MutableList<CityIndex.District>>()
        val latin = ArrayList<Pair<List<String>, CityIndex.District>>()
        for (d in districts) for (n in listOf(d.name) + d.alt) {
            if (isArabic(n)) arabicKey(n).takeIf { it.isNotEmpty() }?.let { arabic.getOrPut(it) { ArrayList() } += d }
            else latinWords(n).takeIf { it.isNotEmpty() }?.let { latin += it to d }
        }
        Keys(districts, arabic, latin).also { keys = it }
    }

    /**
     * The one district named by a part of [address], or null when none or more than one is. A district (admin level
     * 10 and 11, a neighbourhood 12, or a level the map does not give) is preferred to a municipality (levels 1-9, or a
     * name that says «بلدية»/«municipality»), which is an area of many districts (audit 27 N-04): where a part or the
     * address names both, the district is the answer and the municipality is never the tie that made it none.
     */
    fun find(address: String, districts: List<CityIndex.District>): CityIndex.District? {
        if (districts.isEmpty()) return null
        val k = keysOf(districts)
        val found = LinkedHashMap<String, CityIndex.District>()
        for (part in parts(address)) {
            if (part.length < 3) continue
            val all = if (isArabic(part)) k.arabic[arabicKey(part)].orEmpty()
            else latinWords(part).takeIf { it.isNotEmpty() }?.let { w -> k.latin.filter { sameName(w, it.first) }.map { it.second } }.orEmpty()
            val hits = all.filterNot(::municipal).ifEmpty { all }
            // A name two different districts carry names neither.
            val names = hits.map { it.name }.distinct()
            if (names.size == 1) found[names[0]] = hits.sortedWith(compareByDescending<CityIndex.District> { depth(it) }.thenBy { area(it) }).first()
        }
        val districtsFound = found.values.filterNot(::municipal)
        return (districtsFound.ifEmpty { found.values.toList() }).singleOrNull()
    }

    // «بلدية العليا», «Al Aziziyah Municipality» (Riyadh's file, 2026-12-01). Not «البلدية» alone: a district of Hafr
    // Al Batin carries that name at level 10.
    private val MUNICIPALITY = Regex("^بلدي[ةه]\\s|(^|[^a-z])municipality([^a-z]|$)", RegexOption.IGNORE_CASE)

    /** A municipality: an administrative level above the districts, or a boundary named as one. */
    internal fun municipal(d: CityIndex.District): Boolean =
        d.level in 1..9 || (d.level !in 10..12 && (MUNICIPALITY.containsMatchIn(d.name) || d.alt.any { MUNICIPALITY.containsMatchIn(it) }))

    /** How deep a boundary lies: a level the map does not give counts as a district's. */
    private fun depth(d: CityIndex.District): Int = if (d.level == 0) 10 else d.level

    // «حي السلامة» inside an address written without commas, one or two words after «حي» (audit 27 H-02.6).
    private val AFTER_HAYY = Regex("(?<![ء-ي])حي\\s+([ء-ي]+(?:\\s+[ء-ي]+)?)")
    private val ARABIC_RUN = Regex("[\\u0600-\\u06FF][\\u0600-\\u06FF\\s]*")
    private val LATIN_RUN = Regex("[A-Za-z][A-Za-z\\s'-]*")

    /**
     * The parts of [address] that may each be a district's name: its comma parts; within a part that mixes the two
     * scripts («حي السلامة As Salamah»), each script's run (H-02.2); and, after «حي», one and two words (H-02.6).
     */
    private fun parts(address: String): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in address.split(SPLIT)) {
            val part = raw.trim()
            out += part
            if (isArabic(part) && part.any { it in 'a'..'z' || it in 'A'..'Z' }) {
                ARABIC_RUN.findAll(part).forEach { out += it.value.trim() }
                LATIN_RUN.findAll(part).forEach { out += it.value.trim() }
            }
        }
        for (m in AFTER_HAYY.findAll(DecisionEngine.fold(address))) {
            val words = m.groupValues[1].split(' ')
            out += words[0]
            if (words.size > 1) out += words.joinToString(" ")
        }
        return out.toList()
    }

    /**
     * 1 when [ring] lies inside a zone of [zonesJson], 0 when it touches none, -1 when it crosses an edge.
     *
     * A point on an edge (within [EDGE_DEG], about 11 cm) is neither inside nor outside (audit 27 C-01): a zone drawn
     * with «استخدم حدود الحي» is the district's own outline, so every corner lay on the zone's edge, ray casting called
     * half of them outside and the district was «across» its own zone; two districts sharing a border were «across» each
     * other's zone; a corner of a concave zone touching an edge counted as crossing it.
     */
    fun relation(ring: List<DoubleArray>, zonesJson: String): Int {
        val zones = ZoneGeo.polygons(zonesJson)
        if (zones.isEmpty() || ring.size < 3) return 0
        val lats = DoubleArray(ring.size) { ring[it][0] }
        val lngs = DoubleArray(ring.size) { ring[it][1] }
        val box = doubleArrayOf(lats.min(), lats.max(), lngs.min(), lngs.max())
        // The district's centre of area and the middles of its edges: points a ring with every corner on the zone's edge
        // must also hold for it to lie inside (a corner-only test passes a ring that runs outside between two corners).
        val (cLat, cLng) = ZoneGeo.areaCentre(lats, lngs)
        // Three points along each edge (Gemini 279 #227): an edge that leaves the zone between two corners on its edge
        // shows outside at one of them, and a ring wedged in with its corners on the zone's edge is held by none.
        val probes = (0 until ring.size).flatMap { i ->
            val j = (i + 1) % ring.size
            listOf(0.25, 0.5, 0.75).map { t -> doubleArrayOf(lats[i] + (lats[j] - lats[i]) * t, lngs[i] + (lngs[j] - lngs[i]) * t) }
        } + listOf(doubleArrayOf(cLat, cLng))
        var result = 0
        for (z in zones) {
            // The zone's box kept on it, not four scans of its corners per district (audit 08 UPG-11).
            if (box[1] < z.minLat - EDGE_DEG || box[0] > z.maxLat + EDGE_DEG ||
                box[3] < z.minLng - EDGE_DEG || box[2] > z.maxLng + EDGE_DEG) continue
            val corners = ring.map { side(it[0], it[1], z.lats, z.lngs) }
            val zoneInRing = z.lats.indices.any { side(z.lats[it], z.lngs[it], lats, lngs) == INSIDE }
            val crosses = edgesCross(lats, lngs, z.lats, z.lngs)
            val held = corners.none { it == OUTSIDE } && !zoneInRing && probes.all { side(it[0], it[1], z.lats, z.lngs) != OUTSIDE }
            // Edges that only run along the zone's own edge are no crossing: every probe inside or on it settles it.
            if (held && (!crosses || corners.all { it == ON_EDGE })) return 1
            if (corners.any { it == INSIDE } || zoneInRing || crosses) result = -1
        }
        return result
    }

    private const val EDGE_DEG = 1e-6
    private const val INSIDE = 1
    private const val ON_EDGE = 0
    private const val OUTSIDE = -1

    /** Where a point lies against a polygon: inside, on an edge (within [EDGE_DEG]), or outside. */
    private fun side(lat: Double, lng: Double, pLat: DoubleArray, pLng: DoubleArray): Int {
        var j = pLat.size - 1
        for (i in pLat.indices) {
            val ex = pLng[i] - pLng[j]; val ey = pLat[i] - pLat[j]
            val len2 = ex * ex + ey * ey
            val t = if (len2 <= 0.0) 0.0 else (((lng - pLng[j]) * ex + (lat - pLat[j]) * ey) / len2).coerceIn(0.0, 1.0)
            val dx = lng - (pLng[j] + ex * t); val dy = lat - (pLat[j] + ey * t)
            if (dx * dx + dy * dy <= EDGE_DEG * EDGE_DEG) return ON_EDGE
            j = i
        }
        return if (ZoneGeo.contains(lat, lng, pLat, pLng)) INSIDE else OUTSIDE
    }

    /** The district's centre and the distance in metres from it to its farthest corner. */
    fun centre(ring: List<DoubleArray>): Pair<DoubleArray, Double> {
        // The centre of area, as ZoneGeo takes a zone's (audit 08 UPG-11): the corners' average leaned to a side drawn
        // with many points, and the radius around it grew with that lean.
        // No corners, no centre (audit 27 M-01): a district parsed empty never throws out of a read.
        if (ring.isEmpty()) return doubleArrayOf(0.0, 0.0) to 0.0
        val (lat, lng) = ZoneGeo.areaCentre(DoubleArray(ring.size) { ring[it][0] }, DoubleArray(ring.size) { ring[it][1] })
        val radius = ring.maxOf { ZoneGeo.haversineKm(lat, lng, it[0], it[1]) } * 1000.0
        return doubleArrayOf(lat, lng) to radius
    }

    private fun isArabic(s: String) = s.any { it in '؀'..'ۿ' }

    private fun area(d: CityIndex.District) =
        (d.ring.maxOf { it[0] } - d.ring.minOf { it[0] }) * (d.ring.maxOf { it[1] } - d.ring.minOf { it[1] })

    private fun edgesCross(aLat: DoubleArray, aLng: DoubleArray, bLat: DoubleArray, bLng: DoubleArray): Boolean {
        for (i in aLat.indices) {
            val j = (i + 1) % aLat.size
            for (k in bLat.indices) {
                val l = (k + 1) % bLat.size
                if (segmentsCross(aLat[i], aLng[i], aLat[j], aLng[j], bLat[k], bLng[k], bLat[l], bLng[l])) return true
            }
        }
        return false
    }

    private fun segmentsCross(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        fun side(px: Double, py: Double, qx: Double, qy: Double, rx: Double, ry: Double) = (qx - px) * (ry - py) - (qy - py) * (rx - px)
        val d1 = side(cx, cy, dx, dy, ax, ay)
        val d2 = side(cx, cy, dx, dy, bx, by)
        val d3 = side(ax, ay, bx, by, cx, cy)
        val d4 = side(ax, ay, bx, by, dx, dy)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }

    // The patterns once, not on every call (audit 27 N-02).
    private val PARENS = Regex("\\([^)]*\\)")
    private val NUMBERS = Regex("[0-9()\\[\\]#.]+")
    private val ABD = Regex("(?<![ء-ي])عبد\\s+(?=[ء-ي])")
    private val SPACES = Regex("[\\s\\-]+")
    private val NOT_LATIN_LETTER = Regex("[^a-z]+")

    /** An Arabic district name without «حي», articles, diacritics and letter variants. */
    fun arabicKey(text: String): String = DecisionEngine.fold(text.replace(TASHKEEL, "").replace(BIDI, "").replace(PARENS, " "))
        // Digits, a post code or «(جدة)» beside the name are no part of it; «عبد العزيز» is «عبدالعزيز» (audit 27 H-02.3).
        .replace(NUMBERS, " ").replace(ABD, "عبد")
        .split(SPACES).filter { it.isNotEmpty() }
        .map { if (it.startsWith("ال") && it.length > 3) it.substring(2) else it }
        // The noise check after the article goes: «الحي» was kept as «حي».
        .filter { it !in ARABIC_NOISE }
        .joinToString(" ")

    /** A Latin district name's words, lower case, without articles, «district»-like words and numbers. */
    fun latinWords(text: String): List<String> =
        text.lowercase().split(NOT_LATIN_LETTER).filter { it.length >= 2 && it !in LATIN_ARTICLES && it !in LATIN_NOISE }

    /** The same name spelt as the map spells it: word for word, one letter apart in each word of 5+ letters. */
    private fun sameName(a: List<String>, b: List<String>): Boolean =
        (a.size == b.size && a.indices.all { i -> sameWord(a[i], b[i]) }) ||
            // A compound written as one word or two («Abdulrahman» / «Abdul Rahman», audit 27 H-02): the letters joined.
            (a.size != b.size && a.size + b.size <= 6 && sameWord(a.joinToString(""), b.joinToString("")))

    /**
     * One word spelt the map's way or the ride app's: equal; a letter apart from 4 letters («Quds»/«Qouds»,
     * «Malz»/«Malaz», «Safa»/«Safaa»; audit 27 H-02.5); two apart from 8 with the same consonants («Faisaliyyah»/
     * «Faisaliah»). Shorter words must be equal: a wrong district would reject a good offer.
     */
    private fun sameWord(x: String, y: String): Boolean {
        if (x == y) return true
        val shorter = minOf(x.length, y.length)
        if (shorter >= 4 && PoiIndex.withinEdits(1, x, y)) return true
        return shorter >= 8 && PoiIndex.withinEdits(2, x, y) && consonants(x) == consonants(y)
    }

    private fun consonants(w: String) = buildString { for (c in w) if (c !in "aeiouy" && (isEmpty() || last() != c)) append(c) }
}
