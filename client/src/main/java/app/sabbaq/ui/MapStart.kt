package app.sabbaq.ui

import android.content.Context
import app.sabbaq.network.SupabaseClient
import app.sabbaq.service.maps.MapPackStore
import app.sabbaq.service.zones.ZoneStore
import app.sabbaq.ui.map.GeoPoint

/**
 * Where a map opens when it has nothing of its own to show: the driver's position, else the centre of the driver's
 * city map, else the capital of the account's country. Three maps opened on Riyadh, so a Jordanian driver with no
 * position fix (and no city box, the map packs being Saudi) started in the wrong country.
 */
internal object MapStart {
    val RIYADH = GeoPoint(24.7136, 46.6753)
    val AMMAN = GeoPoint(31.9539, 35.9106)

    /** The account's phone (+962…, or the phone sign-in's phone-962…@ address) says Jordan; anything else Saudi. */
    fun countryCentre(accountLabel: String?): GeoPoint {
        val digits = accountLabel?.substringBefore('@')?.filter { it.isDigit() }.orEmpty()
        return if (digits.startsWith("962") || digits.startsWith("00962")) AMMAN else RIYADH
    }

    fun pick(fix: GeoPoint?, cityCentre: GeoPoint?, accountLabel: String?): GeoPoint = fix ?: cityCentre ?: countryCentre(accountLabel)

    fun initial(context: Context): GeoPoint = pick(
        ZoneStore.driverLocation()?.let { GeoPoint(it[0], it[1]) },
        runCatching { MapPackStore.currentCity(context) }.getOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) },
        runCatching { SupabaseClient.accountLabel() }.getOrNull(),
    )
}
