package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import app.sabbaq.core.SharedLexicon
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 11 (self-repair, learning, timing tune) in the engine, each test failing on the code before its fix. */
class AuditReport11Test {
    private val profile = EnginePolicy.parse(Json.parseToJsonElement("""{"version":3,"body":{"schema":5,"profiles":[{"id":"ah_jeeny_24_9_0",
        "app":"jeeny","mode":"shadow","when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]}}]}}""") as JsonObject)
        .getOrThrow().profiles.first()
    private val button = FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(80, 2180, 1000, 2310))
    private val card = FakeNode(isClickable = true, rect = Bounds(0, 1000, 1080, 2400))

    // UPG-01: a repair of a version the built-in reader no longer reads «differed» on every screen and was dropped.
    @Test fun upg01_an_offer_the_built_in_reader_missed_is_recovered() {
        assertEquals("recover", RideApps.compare(ProfileRead(profile, accept = button, price = 25.5), null, "no_accept"))
        assertEquals("recover", RideApps.compare(ProfileRead(profile, accept = button, minutes = 4), null, "no_minutes"))
        assertTrue("a screen the built-in reader gave no reason for is no missed offer",
            RideApps.compare(ProfileRead(profile, accept = button, price = 25.5), null).startsWith("differ"))
        assertTrue("no fare and no minutes is no recovered offer",
            RideApps.compare(ProfileRead(profile, accept = button), null).startsWith("differ"))
    }

    @Test fun upg01_an_offer_on_a_trip_screen_is_a_false_offer() {
        assertEquals("differ:fp", RideApps.compare(ProfileRead(profile, accept = button, price = 25.5), ParsedRide(isActiveRide = true)))
        assertEquals("differ:fp", RideApps.compare(ProfileRead(profile, accept = button, price = 25.5), null, "not_offer_screen"))
    }

    @Test fun upg01_another_tap_target_is_named_and_still_agrees() {
        val built = ParsedRide(price = 25.5, minutes = 4, acceptNode = card)
        assertEquals("agree:tap", RideApps.compare(ProfileRead(profile, accept = button), built))
        assertEquals("agree", RideApps.compare(ProfileRead(profile, accept = card), built))
    }

    // UPG-04: the first word found took the screen; every word that completes it is credited.
    @Test fun upg04_every_shadow_word_that_completes_the_screen_is_reported() {
        val shadow = SharedLexicon(version = 4, time = listOf("دقايقة", "مينتات"))
        // Both words make the screen whole: both are credited.
        val hits = ShadowCheck.findAll(EngineConfig(), shadow, "no_minutes") { ParsedRide(price = 20.0, minutes = 4, acceptNode = button) }
        assertEquals(listOf(ShadowCheck.Hit(4, 't', 0), ShadowCheck.Hit(4, 't', 1)), hits)
        assertEquals("find keeps answering the first", ShadowCheck.Hit(4, 't', 0),
            ShadowCheck.find(EngineConfig(), shadow, "no_minutes") { ParsedRide(price = 20.0, minutes = 4, acceptNode = button) })
    }

    // UPG-08: a wait that ended without its field was not said; the tune saw only what came in time.
    @Test fun upg08_a_wait_that_ended_without_its_field_is_said() {
        val cut = WaitLog().hold(120L, 250L).arrived(ParsedRide(), 300L).detail(10L, 0L)
        assertTrue(cut, cut.endsWith(",pc=1,dc=1"))
        val came = WaitLog().hold(120L, 0L).arrived(ParsedRide(price = 20.0), 90L).detail(10L, 0L)
        assertTrue(came, came.endsWith(",pa=90") && "pc=" !in came)
        assertFalse("never waited, nothing said", WaitLog().detail(0L, 0L).contains("pc="))
    }

    // UPG-06: a Bolt or Petra trip screen went out word for word, the rider's name with it.
    @Test fun upg06_a_bolt_or_petra_trip_screen_is_masked() {
        for (trip in listOf(FakeNode(text = "قد وصل"), FakeNode(viewId = "ee.mtakso.driver:id/activeOrderTimerText", text = "02:10"),
                FakeNode(viewId = "com.petra.driver:id/rider_name", text = "محمد"))) {
            val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(trip, FakeNode(text = "عبدالله العتيبي", rect = Bounds(0, 100, 1080, 200))))
            val sample = ScreenSampler.capture(root, emptySet(), verbatim = true)
            assertTrue("the name is not sent as it is: ${sample.nodes.map { it.text }}", sample.nodes.none { it.text == "عبدالله العتيبي" })
        }
    }
}
