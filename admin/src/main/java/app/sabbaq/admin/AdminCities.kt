package app.sabbaq.admin

import android.content.Context
import app.sabbaq.core.maps.MapPack
import app.sabbaq.service.maps.MapPackStore

/** Every city of the map list, for the administration's city choice (audit 23 A-13: moved from the drivers' code). */
object AdminCities {
    suspend fun all(context: Context): List<MapPack> = MapPackStore.storedOrFetchedManifest(context)?.packs.orEmpty()

    /**
     * The cities of the zones' country (audit 29 H-06: Jordan's list offered Saudi cities). The phone's own list when it
     * is that country's, else the country's list from the server; none while the country has no city maps yet.
     */
    suspend fun of(context: Context, country: String): List<MapPack> {
        val cc = country.lowercase()
        if (cc == MapPackStore.country()) return all(context)
        return MapPackStore.manifestOf(cc)?.packs.orEmpty()
    }
}
