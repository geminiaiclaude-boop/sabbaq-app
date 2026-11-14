package app.sabbaq.core.engine

import app.sabbaq.core.engine.zones.PoiIndex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema 8 (owner 2026-11-13: «الاصلاح عن بعد مفترض يعالج»): what was added that day is tuned or taken back from the
 * administration, with no app update.
 */
class EnginePolicySchema8Test {
    private fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":9,"body":$body}""") as JsonObject)
    private fun errors(body: String) = (parse(body).exceptionOrNull() as? EnginePolicy.Invalid)?.errors.orEmpty()
    private val accept = FakeNode(isClickable = true)

    @Test fun no_value_is_the_built_in_behaviour() {
        val d = EnginePolicy.DEFAULT.decision
        assertEquals(PartialFrame.ZONE_HOLD_MS, d.zoneHoldMs)
        assertEquals(PartialFrame.ZONE_HOLDS, d.zoneHolds)
        assertTrue(d.unreadPricePasses && d.weakAcceptNotOffer)
        assertEquals(PoiIndex.SKELETON_DROP, EnginePolicy.DEFAULT.skeletonWords.drop)
    }

    @Test fun the_parts_need_schema_8_and_stay_in_bounds() {
        assertTrue("schema_needs_8" in errors("""{"schema":7,"decision":{"zone_hold_ms":300}}"""))
        assertTrue("schema_needs_8" in errors("""{"schema":7,"lists":{"zones.son_words":{"add":["bint"]}}}"""))
        assertTrue("decision:zone_hold_ms" in errors("""{"schema":8,"decision":{"zone_hold_ms":900}}"""))
        assertTrue("decision:zone_holds" in errors("""{"schema":8,"decision":{"zone_holds":9}}"""))
    }

    @Test fun the_administration_takes_a_rule_back() {
        val p = parse("""{"schema":8,"decision":{"zone_hold_ms":100,"zone_holds":1,"unread_price_passes":false,"weak_accept_not_offer":false}}""").getOrThrow()
        assertEquals(100L, PartialFrame.zoneHoldMs("dest_exclude_zone_unknown_reject", 0, p.decision.zoneHoldMs, p.decision.zoneHolds))
        assertEquals(0L, PartialFrame.zoneHoldMs("dest_exclude_zone_unknown_reject", 1, p.decision.zoneHoldMs, p.decision.zoneHolds))
        val known = ParsedRide(price = null, minutes = 5, acceptNode = accept, destination = "حي النرجس", addressAmbiguous = false,
            addresses = listOf("حي العليا", "حي النرجس"))
        assertTrue(DecisionEngine.decide(known, EngineConfig(priceEnabled = true, minPrice = 20.0)).accept)
        assertFalse(DecisionEngine.decide(known, EngineConfig(priceEnabled = true, minPrice = 20.0, policy = p)).accept)
        assertTrue(PartialFrame.notAnOffer("no_minutes", "p=1,m=0,a=1,aw=5,as=0,t=0,n=24"))
        assertFalse(PartialFrame.notAnOffer("no_minutes", "p=1,m=0,a=1,aw=5,as=0,t=0,n=24", p.decision.weakAcceptNotOffer))
    }

    @Test fun a_street_word_added_remotely_matches_the_next_spelling() {
        val index = PoiIndex.parse("""{"hassan ibn thabit street":{"lat":24.70,"lng":46.68}}""")!!
        assertNull(index.resolve("hasaan bin thabet sq", 24.7, 46.7, 30.0).point)
        val p = parse("""{"schema":8,"lists":{"zones.street_words":{"add":["sq"]}}}""").getOrThrow()
        assertNotNull(index.resolve("hasaan bin thabet sq", 24.7, 46.7, 30.0, p.skeletonWords).point)
    }
}
