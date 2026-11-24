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

    @Volatile private var resolved: Pair<String?, String?>? = null

    /** The phone's own handler for a map link and its home app, asked of the system once. */
    private fun handlers(context: Context): Pair<String?, String?> = resolved ?: run {
        val pm = context.packageManager
        fun of(intent: Intent) = runCatching {
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.takeIf { it != "android" }
        }.getOrNull()
        (of(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))) to of(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)))
            .also { resolved = it }
    }

    /** A navigation app: a known one, or the one the phone opens map links with. */
    fun isMap(context: Context, packageName: String): Boolean = packageName in KNOWN || packageName == handlers(context).first

    /** The phone's own screens: the system, its UI, the home app (by the system's answer, not by its name). */
    fun isSystem(context: Context, packageName: String): Boolean =
        packageName == "android" || "systemui" in packageName || "launcher" in packageName || packageName == handlers(context).second
}
