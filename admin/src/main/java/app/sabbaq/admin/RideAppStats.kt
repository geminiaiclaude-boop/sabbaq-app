package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** One ride app across the fleet (0059 admin_ride_app_stats). */
data class RideAppShare(
    val provider: String,
    val installed: Long,
    val unreadable: Long,
    val installedPaying: Long,
    val seeingOffers: Long,
    val seeingPaying: Long,
    val offers: Long,
    val taps: Long,
    val confirmed: Long,
    val versions: List<Pair<String, Long>>,
    /** Taps and confirmations from the builds that run only (0081); null from a server before it. */
    val tapsRunning: Long? = null,
    val confirmedRunning: Long? = null,
    val builds: List<RideAppBuild> = emptyList(),
)

/** One Sabbaq build's taps on a ride app (0081); [running] = at or above the forced minimum. */
data class RideAppBuild(val appVersion: String, val running: Boolean, val taps: Long, val confirmed: Long) {
    val rate: Int? get() = AdminMath.pct(confirmed, taps)
}

data class AdminRideAppStats(val days: Int, val reporting: Long, val active: Long, val multi: Long, val apps: List<RideAppShare>,
    /** The Sabbaq build these drivers run (0093), or null for the whole fleet. */
    val version: String? = null)

/**
 * «Which side to focus on» (owner, 2026-11-09): how many drivers have Jeeny, Bolt and Petra, how many see offers and get
 * accepts on each, and how many of them pay; [focus] turns it into one sentence the administration can act on.
 */
object RideAppStats {
    val PROVIDERS = listOf("jeeny" to "j", "bolt" to "b", "petra" to "p")

    fun name(provider: String): String = AdminFleet.appName(provider, LocaleManager.isArabic())

    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L

    fun parse(o: JsonObject): AdminRideAppStats {
    // One build's answer (0093) counts that build alone, stopped or not: its own taps decide its rate.
    val version = (o["version"] as? JsonPrimitive)?.contentOrNull
    return AdminRideAppStats(
        version = version,
        days = o.long("days").toInt(),
        reporting = o.long("reporting"),
        active = o.long("active"),
        multi = o.long("multi"),
        apps = (o["apps"] as? JsonArray).orEmpty().mapNotNull { e ->
            val a = e as? JsonObject ?: return@mapNotNull null
            RideAppShare(
                provider = (a["provider"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                installed = a.long("installed"), unreadable = a.long("unreadable"), installedPaying = a.long("installed_paying"),
                seeingOffers = a.long("seeing_offers"), seeingPaying = a.long("seeing_paying"),
                offers = a.long("offers"), taps = a.long("taps"), confirmed = a.long("confirmed"),
                tapsRunning = if (version != null) null else (a["taps_running"] as? JsonPrimitive)?.longOrNull,
                confirmedRunning = if (version != null) null else (a["confirmed_running"] as? JsonPrimitive)?.longOrNull,
                builds = (a["builds"] as? JsonArray).orEmpty().mapNotNull { b ->
                    val x = b as? JsonObject ?: return@mapNotNull null
                    RideAppBuild((x["app_version"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                        (x["running"] as? JsonPrimitive)?.contentOrNull != "false", x.long("taps"), x.long("confirmed"))
                },
                versions = (a["versions"] as? JsonArray).orEmpty().mapNotNull { v ->
                    val x = v as? JsonObject ?: return@mapNotNull null
                    ((x["version"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null) to x.long("drivers")
                },
            )
        }.sortedBy { s -> PROVIDERS.indexOfFirst { it.first == s.provider } },
    )
    }

    /** A driver counts once per app: installed (new versions report it) or, from older versions, seen working on it. */
    fun drivers(s: RideAppShare): Long = maxOf(s.installed, s.seeingOffers)

    /** The builds that run decide the rate: a build the forced update stopped does not make an app look broken. */
    fun taps(s: RideAppShare): Long = s.tapsRunning ?: s.taps
    fun confirmed(s: RideAppShare): Long = s.confirmedRunning ?: s.confirmed
    fun confirmRate(s: RideAppShare): Int? = AdminMath.pct(confirmed(s), taps(s))

    /** The confirmed-accepts row: its label says whether the stopped builds are out of it. */
    fun confirmedLabel(s: RideAppShare): String {
        val ar = LocaleManager.isArabic()
        return if (s.tapsRunning == null) (if (ar) "القبول المؤكد" else "Confirmed accepts")
            else if (ar) "القبول المؤكد (النسخ العاملة)" else "Confirmed accepts (running builds)"
    }

    fun confirmedValue(s: RideAppShare): String = "${confirmed(s)}/${taps(s)}" + (confirmRate(s)?.let { " ($it%)" } ?: "")

    /** One Sabbaq build's own row under the app. */
    fun buildLabel(b: RideAppBuild): String {
        val ar = LocaleManager.isArabic()
        return (if (ar) "النسخة ${b.appVersion}" else "Build ${b.appVersion}") +
            if (b.running) "" else if (ar) " (أوقفها التحديث الإجباري)" else " (stopped by the forced update)"
    }

    fun buildValue(b: RideAppBuild): String {
        val ar = LocaleManager.isArabic()
        return (if (ar) "قبول مؤكد " else "confirmed ") + "${b.confirmed}/${b.taps}" + (b.rate?.let { " ($it%)" } ?: "")
    }

    /** The sentence at the top: where the drivers are, and an app whose accepting is weak where they are. */
    fun focus(stats: AdminRideAppStats): String {
        val ar = LocaleManager.isArabic()
        val ranked = stats.apps.filter { drivers(it) > 0 }.sortedByDescending { drivers(it) }
        if (ranked.isEmpty()) return if (ar) "لا بيانات بعد: تصل من النسخة الجديدة كل 6 ساعات، ومن الطلبات التي يراها السائقون."
            else "No data yet: it comes from the new version every 6 hours, and from the offers drivers see."
        // The drivers who reported their apps, each once: a driver with two apps counted twice made the top app's share
        // smaller than it is (HIGH-05.4). The sum only when the reporting count is missing or smaller (an older server).
        val sum = ranked.sumOf { drivers(it) }
        val total = (if (stats.reporting >= ranked.maxOf { drivers(it) }) stats.reporting else sum).coerceAtLeast(1)
        val top = ranked.first()
        val share = AdminMath.pct(drivers(top), total) ?: 0
        val weak = ranked.firstOrNull { s -> confirmRate(s)?.let { it < AdminMath.CONFIRM_BAD && taps(s) >= AdminMath.MIN_TAPS } == true }
        val head = if (ar) "ركّز على ${name(top.provider)}: عليه ${drivers(top)} سائق (${share}% ممن نعرف تطبيقهم)، منهم ${maxOf(top.installedPaying, top.seeingPaying)} مشترك."
            else "Focus on ${name(top.provider)}: ${drivers(top)} drivers use it (${share}% of those we know), ${maxOf(top.installedPaying, top.seeingPaying)} of them paying."
        val tail = weak?.let { w ->
            if (ar) " وانتبه لـ${name(w.provider)}: ${confirmRate(w)}% فقط من نقراته تأكدت."
            else " Watch ${name(w.provider)}: only ${confirmRate(w)}% of its taps were confirmed."
        }.orEmpty()
        return head + tail
    }
}
