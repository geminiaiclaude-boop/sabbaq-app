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

/** #25 (audit 09 P2-2): the stages before the read are measured, and the tap order learns from this phone's confirmations. */
class Gemini279TapOrderTest {
    @Test fun n25_the_waits_name_every_stage_and_stay_in_96_characters() {
        val w = WaitLog().eventLag(12).queued(3).root(8).queued(99).aimed(1)
        val d = w.detail(20, 0)
        assertTrue(d, d.contains(",el=12") && d.contains(",qw=3") && d.contains(",rm=8") && d.contains(",am=1"))
        val long = WaitLog.join("a=yes,r=1,ck=99999", WaitLog(99_999, 99_999, 99_999, 99_999, 99).eventLag(99_999).queued(99_999).root(99_999).detail(99_999, 99_999))
        assertTrue(long.length <= WaitLog.MAX_DETAIL)
        assertFalse("never a word cut in half", long.endsWith("="))
    }

    @Test fun n25_a_method_moves_ahead_only_when_surely_better() {
        AdaptiveTapOrder.clear()
        val base = TapRules.DEFAULT_METHODS
        repeat(10) { AdaptiveTapOrder.record("semantic", confirmed = it < 5); AdaptiveTapOrder.record("gesture", confirmed = it < 6) }
        assertEquals("6 of 10 against 5 of 10 proves nothing", base, AdaptiveTapOrder.order(base))
        repeat(60) { AdaptiveTapOrder.record("semantic", confirmed = it % 5 == 0); AdaptiveTapOrder.record("gesture", confirmed = it % 10 != 0) }
        assertEquals("gesture", AdaptiveTapOrder.order(base).first())
        val saved = AdaptiveTapOrder.export()
        AdaptiveTapOrder.clear(); AdaptiveTapOrder.import(saved)
        assertEquals("kept across a restart", "gesture", AdaptiveTapOrder.order(base).first())
        AdaptiveTapOrder.clear()
    }
}

/** #28 (audit 23 A-09): the sample replay and profile gate are the administration's, the server's and the tools'. */
class Gemini279ReplayPlacementTest {
    @Test fun n28_the_replay_is_outside_the_jar_the_drivers_app_builds_on() {
        for (name in listOf("SampleReplay.kt", "ProfileGate.kt")) {
            assertFalse(name, repoFile("core/src/main/kotlin/app/sabbaq/core/engine/$name").exists())
            assertTrue(name, repoFile("core/src/replay/kotlin/app/sabbaq/core/engine/$name").exists())
        }
        val core = repoFile("core/build.gradle.kts").readText()
        assertFalse("never a main source folder of :core", Regex("""sourceSets\["main"]\.kotlin\.srcDir\("src/replay""").containsMatchIn(core))
        assertTrue(repoFile("admin/build.gradle.kts").readText().contains("../core/src/replay/kotlin"))
        for (s in listOf("scripts/engine_js/compile_js.sh", "scripts/engine_repair/replay.sh", "scripts/core_engine_test.sh", "scripts/app_compile_check.sh")) {
            assertTrue(s, repoFile(s).readText().contains("core/src/replay/kotlin"))
        }
        assertTrue(repoFile("scripts/check_driver_apk.py").readText().contains("Lapp/sabbaq/core/engine/SampleReplay;"))
    }
}
