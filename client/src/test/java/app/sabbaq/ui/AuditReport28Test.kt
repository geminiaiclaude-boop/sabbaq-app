package app.sabbaq.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 28 (zones at run time, places, the map and its editor) in the shared client code. */
class AuditReport28Test {
    private fun src(path: String) = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/$path").replace("\r\n", "\n")

    @Test
    fun c01_the_city_pack_is_found_by_itself_not_by_the_arabic_city_name() {
        val store = src("service/zones/CityIndexStore.kt")
        val districts = store.substringAfter("private suspend fun ensureDistricts(").substringBefore("\n    }\n")
        assertFalse("«riyadh» was compared with «الرياض»", "takeIf { it.id == city }" in districts)
        assertTrue("val cityKey = pack?.id ?: city" in districts)
        assertTrue("stored under the pack's id", "encodeDistricts(cityKey" in districts)
        // M-05: only a file that came and did not match is refused.
        assertTrue("bodySha != null && bodySha != wanted" in districts)
    }

    @Test
    fun c03_a_cancelled_preparation_adds_nothing_to_the_next_account() {
        val activation = src("ui/ZoneActivation.kt")
        assertFalse("runCatching swallowed the cancellation", "runCatching { ZoneWarmer.warmAsync" in activation)
        assertTrue("catch (e: kotlinx.coroutines.CancellationException) { throw e }" in activation)
        assertTrue("if (mine != generation) return@launch" in activation)
        assertTrue("generation++" in activation.substringAfter("fun clear()"))
    }

    @Test
    fun h02_the_watch_has_its_context_from_the_app_start() {
        assertTrue("ExcludeZoneAlerts.init(this)" in src("App.kt"))
    }

    @Test
    fun h07_the_city_files_come_before_the_public_map_servers() {
        val refresh = src("service/zones/CityIndexStore.kt").substringAfter("suspend fun refresh(context: Context, force: Boolean)")
        val own = refresh.indexOf("ensureNames(context) and ensureDistricts(context, p.id")
        val overpass = refresh.indexOf("ZoneWarmer.overpassBody(CityIndex.overpassQuery(box)")
        assertTrue(own in 0 until overpass)
    }

    @Test
    fun h09_h11_retry_and_corridor() {
        assertTrue("MapPackStore.ensure(context, force = attempt > 0)" in src("ui/ZoneTools.kt"))
        assertTrue("if (!force && !app.sabbaq.service.ElapsedGate.due" in src("service/maps/MapPackStore.kt"))
        val corridor = src("service/zones/ZoneWarmer.kt")
        assertTrue("zonesWaiting.get() == 0 && !unanswered" in corridor)
    }

    @Test
    fun h03_the_offline_city_map_is_left_outside_the_city() {
        val map = src("ui/map/SabbaqMap.kt")
        assertTrue("takeIf { offlineAllowed && it.absolutePath != brokenPack }" in map)
        assertTrue("map.setOffline(context, !wholeMap)" in src("ui/ZonesPage.kt"))
        assertTrue("map.offlineFor(context, frame)" in src("ui/ZoneTools.kt"))
    }

    @Test
    fun h10_saving_and_deleting_use_the_conditions_as_they_are_now() {
        val page = src("ui/ZonesPage.kt")
        val save = page.substringAfter("onSave = { drawn, toExclude ->").substringBefore("deleting?.let")
        assertTrue("var next = latestDraft" in save)
        assertFalse("var next = draft\n" in save)
        assertTrue("var next = latestDraft.withZones(ref.exclude, current" in page)
        assertTrue("if (busy) Unit" in page)
    }

    @Test
    fun m11_the_map_opens_in_the_drivers_country() {
        assertEquals(MapStart.AMMAN, MapStart.countryCentre("someone@gmail.com", "JO"))
        assertEquals(MapStart.AMMAN, MapStart.countryCentre("0791234567"))
        assertEquals(MapStart.RIYADH, MapStart.countryCentre("0551234567"))
        assertEquals(MapStart.RIYADH, MapStart.countryCentre("phone-962799999999@users.sabbaq.invalid", "SA"))
        assertEquals(MapStart.AMMAN, MapStart.countryCentre("phone-962799999999@users.sabbaq.invalid"))
    }

    @Test
    fun f02_a_large_disk_cache_is_trimmed_even_with_nothing_in_memory() {
        val disk = Json.parseToJsonElement("""{"a":{},"b":{},"c":{},"d":{}}""").jsonObject
        val empty = Json.parseToJsonElement("{}").jsonObject
        assertEquals(listOf("c", "d"), app.sabbaq.service.zones.CacheMerge.loaded(disk, empty, 2).keys.toList())
        assertEquals(disk, app.sabbaq.service.zones.CacheMerge.loaded(disk, empty, 10))
    }

    @Test
    fun f06_a_broken_point_skips_that_zone_only() {
        val text = """[{"name":"a","points":[[24.1,46.1],[24.2,46.1],[24.2,46.2]]},
            {"name":"b","points":[[{"x":1},46.1],[24.2,46.1],[24.2,46.2],[24.3,46.3]]}]"""
        // The object where a number belongs threw, and the whole list was read as empty.
        assertEquals(listOf("a", "b"), ZoneJson.parse(text).map { it.name })
    }

    @Test
    fun m07_one_atomic_write_for_the_zone_cache() {
        val services = src("service/zones/ZoneServices.kt")
        assertFalse("\"\$CACHE_FILE.tmp\"" in services)
        assertTrue("FileWrites.writeAtomic(file, root.toString())" in services)
        val writes = src("service/maps/FileWrites.kt")
        assertTrue("File.createTempFile" in writes && "fd.sync()" in writes && "finally" in writes)
    }
}
