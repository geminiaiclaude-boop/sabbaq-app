package app.sabbaq.service.zones

import android.content.Context
import app.sabbaq.Settings
import app.sabbaq.core.engine.zones.SharedPlacesBox
import app.sabbaq.fleet.FleetRepository
import app.sabbaq.network.SupabaseClient

/**
 * Fetches the fleet's agreed places near the driver's active zones into the phone's address cache (0148, audit 31-09),
 * so a destination another driver's phone already placed is placed here offline, with no lookup while the offer waits.
 * Runs with each fleet refresh (every 6 hours and when Sabbaq opens); only what changed since the last fetch for the same
 * box comes down, a page of 2000 at a time, at most [MAX_PAGES] pages a run.
 */
object SharedPlacesSync {
    private const val PREFS = "sabbaq_shared_places"
    private const val MAX_PAGES = 5

    suspend fun run(context: Context) {
        val cfg = FleetRepository.effectiveConfig(Settings.engineConfig)
        val box = SharedPlacesBox.of(cfg, ZoneStore.driverLocation()) ?: return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // A new box (zones changed, another city) starts from nothing; the same box asks only for changes.
        var since = prefs.getString("since:${box.key}", null)
        repeat(MAX_PAGES) {
            val page = SupabaseClient.fetchZonePoiDelta(box.minLat, box.minLng, box.maxLat, box.maxLng, since) ?: return
            ZoneStore.addShared(page.places)
            if (page.until != null) {
                since = page.until
                prefs.edit().clear().putString("since:${box.key}", page.until).apply()
            }
            if (!page.more) return
        }
    }
}
