package app.sabbaq.core.engine

/**
 * Jeeny can show the fare's number and its currency, or «ستربح», as separate views: the fare is the number
 * nearest them on screen, with a vertical step counting double since a row is wider than it is tall.
 */
object SplitFare {
    class Spot(val x: Int, val y: Int, val value: Double = 0.0)

    val EARNING = listOf("ستربح", "سوف تربح", "ارباحك", "أرباحك", "you'll earn", "you will earn")

    fun isEarning(lower: String, words: List<String> = EARNING): Boolean = words.any { it in lower }

    fun nearest(numbers: List<Spot>, units: List<Spot>, earnings: List<Spot>, screenHeight: Int): Double? =
        pick(numbers, units, screenHeight * 0.15, screenHeight * 0.10) ?: pick(numbers, earnings, screenHeight * 0.17, screenHeight * 0.15)

    private fun pick(numbers: List<Spot>, marks: List<Spot>, maxDx: Double, maxDy: Double): Double? {
        var best: Spot? = null
        var bestScore = Long.MAX_VALUE
        for (n in numbers) for (m in marks) {
            val dx = (n.x - m.x).toLong()
            val dy = (n.y - m.y).toLong()
            if (kotlin.math.abs(dx) > maxDx || kotlin.math.abs(dy) > maxDy) continue
            val score = dx * dx + 4 * dy * dy
            if (score < bestScore) { bestScore = score; best = n }
        }
        return best?.value
    }
}

/**
 * An address line that only says what it is near («قرب المسجد», «unnamed road») with the city on the next
 * line: left apart, the city alone would read as the whole destination.
 */
object SplitAddress {
    private val VAGUE_START = listOf("قرب ", "بالقرب من ", "near ", "unnamed road")
    private val CITY = BoltScreenReader.CITY
    private val JORDAN_CITY = PetraScreenReader.CITY
    // The Saudi cities in Latin letters: «Unnamed Road» then «Riyadh» is one address too (audit 08 UPG-09).
    private val LATIN_CITY = Rx("riyadh|jeddah|jiddah|makkah|mecca|madinah|medina|dammam|khobar|al khobar|taif|tabuk|buraidah|" +
        "abha|jubail|yanbu|najran|jazan|jizan|hail|qatif|al ahsa|hofuf|khamis mushait|arar|sakaka", true)

    fun join(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val next = lines.getOrNull(i + 1)
            if (next != null && isVague(line) && isCityOnly(next)) { out += "$line, $next"; i += 2 } else { out += line; i++ }
        }
        return out
    }

    private fun isVague(line: String): Boolean {
        val lower = line.trim().lowercase()
        return ',' !in lower && '،' !in lower && VAGUE_START.any { lower.startsWith(it) || lower == it.trim() }
    }

    private fun isCityOnly(line: String): Boolean = line.trim().let { it.length <= 24 && (CITY.startsWith(it) || JORDAN_CITY.startsWith(it) || LATIN_CITY.startsWith(it)) }
}
