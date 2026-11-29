package app.sabbaq.admin

import android.content.Context
import app.sabbaq.core.maps.MapPack
import app.sabbaq.service.maps.MapPackStore

/** Every city of the map list, for the administration's city choice (audit 23 A-13: moved from the drivers' code). */
object AdminCities {
    suspend fun all(context: Context): List<MapPack> = MapPackStore.storedOrFetchedManifest(context)?.packs.orEmpty()
}
