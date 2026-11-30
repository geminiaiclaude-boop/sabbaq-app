package app.sabbaq.service.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * What the app in front is after an accept: a navigation app, or the phone itself (home screen, system UI). Shared by
 * trip mode and the package's host (audit A3-15: «launcher» in the name missed Xiaomi's com.miui.home, so a home screen,
 * a keyboard or a chat was taken for the map and opened again after the trip-mode steps).
 */
object MapApps {
    /** The navigation apps a driver opens after an accept. */
    val KNOWN = setOf("com.google.android.apps.maps", "com.waze", "com.here.app.maps", "com.sygic.aura", "net.osmand",
        "app.organicmaps", "com.mapswithme.maps.pro", "com.huawei.maps.app", "ru.yandex.yandexnavi", "ru.yandex.yandexmaps")

    private class Resolved(val map: String?, val home: String?, val atMs: Long, val maps: Set<String> = emptySet())
    @Volatile private var resolved: Resolved? = null

    /**
     * The phone's own handler for a map link and its home app, asked of the system again after [FRESH_MS]: a driver who
     * changes the default map or home app was judged by the old ones until the process restarted (audit 09 P1-6).
     */
    private fun handlers(context: Context): Pair<String?, String?> {
        val now = android.os.SystemClock.elapsedRealtime()
        resolved?.takeIf { now - it.atMs in 0 until FRESH_MS }?.let { return it.map to it.home }
        val pm = context.packageManager
        fun of(intent: Intent) = runCatching {
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.takeIf { it != "android" }
        }.getOrNull()
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
        val map = of(geo)
        val home = of(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        // Every app that opens map links (audit 28 F-04: with no default chosen the system answers its chooser, so a
        // map app outside the known list was never one).
        val maps = runCatching {
            pm.queryIntentActivities(geo, PackageManager.MATCH_DEFAULT_ONLY).mapNotNull { it.activityInfo?.packageName }
                // A ride app that also opens map links is never the map.
                .filter { it != "android" && it != context.packageName && !app.sabbaq.core.engine.RideApps.isListed(it) }.toSet()
        }.getOrDefault(emptySet())
        resolved = Resolved(map, home, now, maps)
        return map to home
    }

    private const val FRESH_MS = 10 * 60_000L

    /** A navigation app: a known one, or the one the phone opens map links with. */
    fun isMap(context: Context, packageName: String): Boolean =
        packageName in KNOWN || packageName == handlers(context).first || packageName in resolved?.maps.orEmpty()

    /** The phone's own screens: the system, its UI, the home app (by the system's answer, not by its name). */
    fun isSystem(context: Context, packageName: String): Boolean =
        packageName == "android" || "systemui" in packageName || "launcher" in packageName || packageName == handlers(context).second
}
