package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini 279 #35, #39 and #41, built after the owner's word (2026-12-02): «if it does not harm and may help, build it». */
class Gemini279RebuiltItemsTest {
    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":3,"body":$body}""") as JsonObject)

    /** #35: warmed again after the idle time and on unlock, never twice in a row, and never with the policy's 0. */
    @Test fun n35_rewarm_after_quiet_and_on_unlock() {
        assertTrue(ReWarm.idleDue(now = 400_000, lastRideEvent = 50_000, lastWarm = 0, idle = 300_000))
        assertFalse("the ride app spoke lately", ReWarm.idleDue(400_000, 200_000, 0, 300_000))
        assertFalse("warmed lately", ReWarm.idleDue(400_000, 0, 200_000, 300_000))
        assertFalse("off", ReWarm.idleDue(400_000, 0, 0, 0))
        assertTrue(ReWarm.unlockDue(now = 100_000, lastWarm = 0, idle = 300_000))
        assertFalse("an unlock right after a warm-up", ReWarm.unlockDue(100_000, 90_000, 300_000))
        assertFalse("off", ReWarm.unlockDue(100_000, 0, 0))
    }

    /** #35: the aim memo serves the same offer at the same point inside its time only. */
    @Test fun n35_aim_memo_same_offer_same_point_only() {
        val memo = TouchAim.Memo()
        memo.put(500, 2200, identity = 7, nowMs = 1_000, point = 520 to 2210)
        assertEquals(520 to 2210, memo.get(500, 2200, 7, 1_200, 300))
        assertNull("too old", memo.get(500, 2200, 7, 1_300, 300))
        assertNull("another point", memo.get(501, 2200, 7, 1_100, 300))
        assertNull("another offer", memo.get(500, 2200, 8, 1_100, 300))
        assertNull("switched off", memo.get(500, 2200, 7, 1_100, 0))
        memo.put(500, 2200, identity = 0, nowMs = 1_000, point = 520 to 2210)
        assertNull("no decided offer is never remembered", memo.get(500, 2200, 0, 1_100, 300))
        memo.put(500, 2200, identity = 7, nowMs = 1_000, point = null)
        assertNull("no touch is never remembered", memo.get(500, 2200, 7, 1_100, 300))
    }

    /** #35 #39: schema 17 keys, their defaults, and older packages going without them. */
    @Test fun n35_n39_schema_17() {
        val d = EnginePolicy.DEFAULT
        assertEquals(ReWarm.IDLE_MS, d.timing.rewarmIdleMs)
        assertEquals(EnginePolicy.AIM_MEMO_MS, d.timing.aimMemoMs)
        assertFalse("the id path is off by default", d.switches.directIdPath)
        assertTrue("every other switch still on", d.switches.turbo)
        val on = policy("""{"schema":17,"switches":{"direct_id_path":true},"timing":{"rewarm_idle_ms":0,"aim_memo_ms":100}}""").getOrThrow()
        assertTrue(on.switches.directIdPath)
        assertEquals(0L, on.timing.rewarmIdleMs)
        assertEquals(100L, on.timing.aimMemoMs)
        assertTrue("a schema-17 key needs schema 17", policy("""{"schema":16,"switches":{"direct_id_path":true}}""").isFailure)
        assertEquals(17, EnginePolicy.requiredSchema(Json.parseToJsonElement("""{"timing":{"aim_memo_ms":100}}""") as JsonObject))
        val raw = """{"version":3,"body":{"schema":17,"switches":{"direct_id_path":true},"timing":{"rewarm_idle_ms":0}}}"""
        val older = EnginePolicy.forPackage(raw, 16)
        assertFalse("an older package goes without the phone-only keys", "direct_id_path" in older || "rewarm_idle_ms" in older)
        assertTrue(EnginePolicy.parse(Json.parseToJsonElement(older) as JsonObject).isSuccess)
    }

    private val pkg = "com.petra.driver"
    private fun id(name: String) = "$pkg:id/$name"
    private fun petraCard(trip: Boolean = false): FakeNode {
        val accept = FakeNode(text = "قبول", viewId = id("accept_button"), isClickable = true, rect = Bounds(60, 2136, 1020, 2280))
        val kids = mutableListOf(
            FakeNode(text = "3.50 د.أ", viewId = id("estimated_trip_price"), rect = Bounds(60, 1500, 500, 1560)),
            FakeNode(text = "5 دقائق", viewId = id("estimated_time_to_pick_up"), rect = Bounds(60, 1600, 500, 1660)),
            accept,
        )
        if (trip) kids += FakeNode(text = "Call", viewId = id("call_rider_button"), rect = Bounds(60, 1800, 500, 1860))
        return FakeNode(rect = Bounds(0, 0, 1080, 2400), children = kids)
    }

    /** #39: Petra's card by its ids: fare, minutes and the button, no walk; a trip screen's id leaves it to the walk. */
    @Test fun n39_petra_by_ids() {
        val ride = DirectIdRead.read(RideApp.PETRA, petraCard(), pkg, 2400, EngineConfig())
        assertNotNull(ride)
        assertEquals(3.5, ride!!.price!!, 1e-9)
        assertEquals(5, ride.minutes)
        assertTrue(ride.fromFastIds)
        assertNull("a trip screen is the walk's", DirectIdRead.read(RideApp.PETRA, petraCard(trip = true), pkg, 2400, EngineConfig()))
        assertFalse("off unless the policy turns it on", DirectIdRead.on(RideApp.PETRA, EngineConfig(), 0L))
        assertFalse("a rule the ids cannot read needs the walk", DirectIdRead.usable(EngineConfig(profitOn = true), 0L))
        val walk = PetraScreenReader().read(petraCard(), 2400)
        assertEquals("agree", DirectIdRead.compare(walk!!, ride))
        assertEquals("none", DirectIdRead.compare(walk, null))
    }

    /** #39: Jeeny's offer screen tag is found by climbing from the button. */
    @Test fun n39_under_jeeny_offer_screen() {
        val accept = FakeNode(text = "تأكيد", isClickable = true)
        FakeNode(description = JeenyScreenReader.OFFER_SCREEN, children = listOf(FakeNode(children = listOf(accept))))
        assertTrue(OfferRootLocator.underJeenyOffer(accept))
        val alone = FakeNode(text = "تأكيد", isClickable = true)
        FakeNode(children = listOf(alone))
        assertFalse(OfferRootLocator.underJeenyOffer(alone))
    }

    /** #272: Petra back online by its own «go online»; Jeeny only once the policy names its word. */
    @Test fun n272_back_online_after_the_trip() {
        val goOnline = FakeNode(text = "انتقل إلى وضع الإتاحة", isClickable = true)
        val offline = FakeNode(children = listOf(FakeNode(text = "أنا غير متاح"), goOnline))
        val tap = TripMode.petraOnlineStep(offline)
        assertTrue(tap is TripStep.Tap && tap.node === goOnline)
        val online = FakeNode(children = listOf(FakeNode(text = "انتقل إلى وضع عدم الإتاحة", isClickable = true)))
        assertTrue("the online screen is done", TripMode.petraOnlineStep(online) is TripStep.Done)
        assertTrue(TripMode.canRearm(RideApp.PETRA))
        assertFalse("no built-in word for Jeeny", TripMode.canRearm(RideApp.JEENY))
        assertFalse(TripMode.canRearm(RideApp.BOLT))
        val named = policy("""{"schema":17,"lists":{"trip.jeeny_go_online":{"add":["متاح"]}}}""").getOrThrow()
        assertTrue(TripMode.canRearm(RideApp.JEENY, named))
    }

    /** #273: a city start only where the fleet's cards measured it. */
    @Test fun n273_city_start_from_measured_cards() {
        val jeddah = CityStarterPacks.forCity("jeddah")!!
        assertTrue(jeddah.samples >= CityStarterPacks.MIN_SAMPLES && jeddah.minFare > 0.0 && jeddah.maxPickupMinutes > 0)
        assertNull("no Amman cards yet", CityStarterPacks.forCity("amman"))
        assertNull(CityStarterPacks.forCity(null))
    }

    /** #141: a golden sample read as confirmed passes; read otherwise, the gate names it. */
    @Test fun n141_golden_gate() {
        val nodes = Json.parseToJsonElement("""[
            {"c":"View","v":"","b":[0,0,1080,2400],"k":false,"e":true,"d":0,"p":-1},
            {"c":"TextView","v":"","b":[60,1000,1020,1060],"k":false,"e":true,"t":"يبعد 4 دقائق","d":1,"p":0},
            {"c":"TextView","v":"","b":[60,1070,1020,1130],"k":false,"e":true,"t":"25.50 ر.س","d":1,"p":0},
            {"c":"Button","v":"","b":[60,2136,1020,2280],"k":true,"e":true,"t":"قبول العرض","d":1,"p":0}]""") as kotlinx.serialization.json.JsonArray
        val root = SampleReplay.tree(SampleReplay.nodesOf(nodes))!!
        val right = GoldenGate.Golden(1, "jeeny", null, root, offer = true, price = 25.5, minutes = 4, trip = false)
        var t = 0L
        val ok = GoldenGate.evaluate(listOf(right), EngineConfig()) { t += 1_000_000; t }
        assertTrue(ok.passes)
        assertEquals(1.0, ok.recall, 1e-9)
        val wrong = GoldenGate.Golden(2, "jeeny", null, root, offer = true, price = 30.0, minutes = 4, trip = false)
        val bad = GoldenGate.evaluate(listOf(wrong), EngineConfig()) { 0L }
        assertFalse(bad.passes)
        assertEquals("price", bad.misses.single().what)
    }

    /** #41: a fare written with its earnings label and no currency is read; the coin marks are noise. */
    @Test fun n41_labelled_fare_and_coin_marks() {
        var top = 1000
        fun line(text: String) = FakeNode(text = text, rect = Bounds(60, top, 1020, top + 60).also { top += 70 })
        val accept = FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(60, 2136, 1020, 2280))
        val card = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("ستربح 25.50"), line("يبعد 4 دقائق"), line("حي النرجس"), accept))
        val read = JeenyScreenReader(EngineConfig()) { 0L }.read(card, 2400, minutesSettled = true)
        assertEquals(25.5, read!!.price!!, 1e-9)
        assertEquals(" 25.50 ر.س", JeenyLexicon.latinDigits("🪙 25.50 ر.س"))
        assertEquals("25.50", JeenyLexicon.latinDigits("💰25.50"))
    }
}
