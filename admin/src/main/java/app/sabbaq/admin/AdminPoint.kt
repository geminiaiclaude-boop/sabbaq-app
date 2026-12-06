package app.sabbaq.admin

/**
 * A place for the administration's road alert (0219), read from what the owner can copy on a phone: the coordinates
 * Google Maps shows on a long press («24.7136, 46.6753»), or a maps link carrying them (…/@24.71,46.67,15z, ?q=24.71,46.67,
 * ?ll=…, ?query=24.71%2C46.67). A short share link (maps.app.goo.gl/…) holds no coordinates and is refused with its reason.
 */
object AdminPoint {
    data class Point(val lat: Double, val lng: Double)

    private val PAIR = Regex("""(-?\d{1,2}(?:\.\d+)?)\s*(?:,|%2C|%2c)\s*(-?\d{1,3}(?:\.\d+)?)""")
    private val AT = Regex("""@(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)""")
    private val QUERY = Regex("""[?&](?:q|ll|query|center|destination)=(-?\d{1,2}\.\d+)(?:,|%2C|%2c)(-?\d{1,3}\.\d+)""")

    fun parse(text: String): Point? {
        val t = text.trim().replace('٫', '.').replace('،', ',').map { c -> if (c in '٠'..'٩') '0' + (c - '٠') else c }.joinToString("")
        if (t.isEmpty()) return null
        val m = AT.find(t) ?: QUERY.find(t) ?: if (!t.contains("://")) PAIR.matchEntire(t) ?: PAIR.find(t) else null
        val lat = m?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val lng = m.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null
        return Point(lat, lng)
    }

    /** A share link that hides the coordinates: the owner is told to copy them instead. */
    fun isShortLink(text: String): Boolean = Regex("""(maps\.app\.goo\.gl|goo\.gl/maps)/""").containsMatchIn(text)
}
