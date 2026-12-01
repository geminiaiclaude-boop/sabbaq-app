package app.sabbaq.core.engine

import app.sabbaq.core.engine.remote.EngineCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini's unified review (279 items), the shared engine. */
class Gemini279CoreTest {
    private class Btn : UiNode {
        override val text: String = "قبول"
        override val description: String? = null
        override val viewId: String? = null
        override val className: String? = "android.widget.Button"
        override val isClickable: Boolean = true
        override val isEnabled: Boolean = true
        override val childCount: Int = 0
        override fun child(index: Int): UiNode? = null
        override fun parent(): UiNode? = null
        override fun bounds() = app.sabbaq.core.Bounds(0, 1500, 1000, 1600)
        override fun click(): Boolean = false
        override fun findByViewId(viewId: String): List<UiNode> = emptyList()
    }

    /** #13: the host's own conditions and its decision travel with the ride, not the package's global config. */
    @Test fun n13_encode_ride_uses_the_callers_conditions_and_decision() {
        val ride = ParsedRide(price = 5.0, minutes = 4, acceptNode = Btn())
        val strict = EngineConfig(priceEnabled = true, minPrice = 10.0, timeEnabled = false)
        val decided = EngineCode.encodeRide(ride, emptyMap(), strict)["decided"] as JsonObject
        assertFalse("the caller's minimum fare 10 refuses a fare of 5", decided["accept"]!!.jsonPrimitive.boolean)
        val known = Decision(accept = true, matchedPrice = true, matchedTime = true, matchedDestination = true, reason = null)
        val given = EngineCode.encodeRide(ride, emptyMap(), strict, known)["decided"] as JsonObject
        assertTrue("a decision already made is sent as it is, not decided again", given["accept"]!!.jsonPrimitive.boolean)
    }

    /** #24 (UPG-13): one classifier names what a screen was taken for, with its evidence. */
    @Test fun n24_screen_classifier_names_the_screen_and_its_evidence() {
        val offer = ScreenClassifier.classify(ParsedRide(price = 20.0, minutes = 4, acceptNode = Btn(), priceSource = "cur"))
        assertEquals(ScreenClassifier.Kind.OFFER, offer.kind)
        assertTrue(offer.reasons.any { it.startsWith("price:") })
        assertEquals(ScreenClassifier.Kind.ACTIVE_RIDE, ScreenClassifier.classify(ParsedRide(isActiveRide = true)).kind)
        assertEquals(ScreenClassifier.Kind.PARTIAL_OFFER, ScreenClassifier.classify(ParsedRide(acceptNode = Btn()), "no_minutes").kind)
        assertEquals(ScreenClassifier.Kind.NOT_OFFER, ScreenClassifier.classify(null, "not_offer_screen").kind)
    }

    /**
     * #14 / #54: the needless-wait check tries the first wanted word only, and that is enough: in include mode the
     * exclude rule is off, so a destination named by any wanted word decides the same.
     */
    @Test fun n14_one_wanted_word_answers_for_all() {
        val config = EngineConfig(destHomeMode = DestinationMode.INCLUDE, destCheckEnabled = true, destKeywords = "المطار, العليا",
            destExcludeKeywords = "المطار", priceEnabled = false, timeEnabled = false)
        assertTrue(config.includeOn)
        assertFalse("the exclude words sleep in include mode", config.excludeOn)
        val unread = ParsedRide(price = 20.0, minutes = 4, acceptNode = Btn(), destination = null)
        assertTrue(NeedlessHold.destinationCanChange(unread, config, isBolt = false))
    }
}
