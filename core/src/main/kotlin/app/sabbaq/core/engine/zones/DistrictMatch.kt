package app.sabbaq.core.engine.zones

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
    private val SPLIT = Regex("[,،|]|\\s[-–—/]\\s")
    private val LATIN_ARTICLES = setOf("al", "el", "as", "ar", "at", "ad", "an", "az", "ash", "adh", "ath")
    private val LATIN_NOISE = setOf("district", "dist", "hayy", "hay", "hai", "near", "saudi", "arabia", "ksa")
    private val ARABIC_NOISE = setOf("حي", "حى", "قرب", "بالقرب", "من")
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

    /** The one district named by a part of [address], or null when none or more than one is. */
    fun find(address: String, districts: List<CityIndex.District>): CityIndex.District? {
        if (districts.isEmpty()) return null
        val k = keysOf(districts)
        val found = LinkedHashMap<String, CityIndex.District>()
        for (raw in address.split(SPLIT)) {
            val part = raw.trim()
            if (part.length < 3) continue
            val hits = if (isArabic(part)) k.arabic[arabicKey(part)].orEmpty()
            else latinWords(part).takeIf { it.isNotEmpty() }?.let { w -> k.latin.filter { sameName(w, it.first) }.map { it.second } }.orEmpty()
            // A name two different districts carry names neither.
            val names = hits.map { it.name }.distinct()
            if (names.size == 1) found[names[0]] = hits.minBy { area(it) }
        }
        return found.values.singleOrNull()
    }

    /** 1 when [ring] lies inside a zone of [zonesJson], 0 when it touches none, -1 when it crosses an edge. */
    fun relation(ring: List<DoubleArray>, zonesJson: String): Int {
        val zones = ZoneGeo.polygons(zonesJson)
        if (zones.isEmpty() || ring.size < 3) return 0
        val lats = DoubleArray(ring.size) { ring[it][0] }
        val lngs = DoubleArray(ring.size) { ring[it][1] }
        var result = 0
        for (z in zones) {
            val inside = ring.count { ZoneGeo.contains(it[0], it[1], z.lats, z.lngs) }
            val zoneInRing = z.lats.indices.any { ZoneGeo.contains(z.lats[it], z.lngs[it], lats, lngs) }
            val crosses = edgesCross(lats, lngs, z.lats, z.lngs)
            if (inside == ring.size && !zoneInRing && !crosses) return 1
            if (inside > 0 || zoneInRing || crosses) result = -1
        }
        return result
    }

    /** The district's centre and the distance in metres from it to its farthest corner. */
    fun centre(ring: List<DoubleArray>): Pair<DoubleArray, Double> {
        // The centre of area, as ZoneGeo takes a zone's (audit 08 UPG-11): the corners' average leaned to a side drawn
        // with many points, and the radius around it grew with that lean.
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

    /** An Arabic district name without «حي», articles, diacritics and letter variants. */
    fun arabicKey(text: String): String = text.replace(TASHKEEL, "").replace(BIDI, "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
        .split(Regex("[\\s\\-]+")).filter { it.isNotEmpty() && it !in ARABIC_NOISE }
        .joinToString(" ") { if (it.startsWith("ال") && it.length > 3) it.substring(2) else it }

    /** A Latin district name's words, lower case, without articles, «district»-like words and numbers. */
    fun latinWords(text: String): List<String> =
        text.lowercase().split(Regex("[^a-z]+")).filter { it.length >= 2 && it !in LATIN_ARTICLES && it !in LATIN_NOISE }

    /** The same name spelt as the map spells it: word for word, one letter apart in each word of 5+ letters. */
    private fun sameName(a: List<String>, b: List<String>): Boolean =
        a.size == b.size && a.indices.all { i -> a[i] == b[i] || (minOf(a[i].length, b[i].length) >= 5 && PoiIndex.withinEdits(1, a[i], b[i])) }
}
