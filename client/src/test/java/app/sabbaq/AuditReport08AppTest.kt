package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit report 08, the app side: the address cache builds its spelling index off the offer's path. */
class AuditReport08AppTest {
    /** UPG-08: every new place index is warmed on the cache's own thread, so no offer waits for the spelling map. */
    @Test fun upg08_every_new_place_index_is_warmed_off_the_offer_path() {
        val s = File("src/main/java/app/sabbaq/service/zones/ZoneServices.kt").readText().replace("\r\n", "\n")
        val built = Regex("""index = PoiIndex\(""").findAll(s).count()
        assertEquals("each index made is warmed", built, Regex("""index = PoiIndex\([a-zA-Z]+\)\n\s*(\}\n\s*)?warm\(index\)""").findAll(s).count())
        assertTrue("diskExecutor.execute { runCatching { idx.warmSkeletons(" in s)
    }
}
