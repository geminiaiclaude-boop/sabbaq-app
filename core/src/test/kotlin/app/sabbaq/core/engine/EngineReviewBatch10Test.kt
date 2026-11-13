package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engine items of the batch-10 review (E1–E20); each test fails on the code before its fix. */
class EngineReviewBatch10Test {
    private val accept = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""") as JsonObject).getOrThrow()

    /** E1: another driver app is never read or tapped as Jeeny because its package holds «driver», «ride» or «taxi». */
    @Test fun e1_only_the_listed_packages_are_ride_apps() {
        RideApps.usePolicy(EnginePolicy.DEFAULT)
        for (other in listOf("sinet.startup.inDriver", "com.ubercab.driver", "com.careem.captain.taxi", "com.hailo.ride", "ee.mtakso.client", "com.petraride.passenger")) {
            assertNull(other, RideApps.of(other, TargetApp.BOTH))
            assertNull(other, RideApps.of(other, TargetApp.JEENY))
        }
        assertEquals(RideApp.JEENY, RideApps.of("me.com.easytaxista", TargetApp.BOTH))
        assertEquals(RideApp.BOLT, RideApps.of("ee.mtakso.driver", TargetApp.BOTH))
        assertEquals(RideApp.PETRA, RideApps.of("com.PetraRide_Captain", TargetApp.BOTH))
        for (p in listOf("me.com.easytaxista", "ee.mtakso.driver", "com.petraride_captain", "com.PetraRide_Captain"))
            assertTrue("what is routed is listed: $p", RideApps.isListed(p))
    }

    /** E3: «price ≥ 20 OR time ≤ 5» never accepts an unread price at 15 minutes. */
    @Test fun e3_an_unread_price_is_no_pass_under_or() {
        val or = EngineConfig(priceEnabled = true, minPrice = 20.0, timeEnabled = true, maxTime = 5, logicMode = LogicMode.OR)
        val unknown = ParsedRide(price = null, minutes = 15, acceptNode = accept, addressAmbiguous = true)
        val d = DecisionEngine.decide(unknown, or)
        assertFalse(d.accept)
        assertEquals("failed_time", d.reason)
        // The same through the full path (a keyword condition on).
        assertFalse(DecisionEngine.decide(unknown, or.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "x")).accept)
        assertTrue("a known time still accepts alone", DecisionEngine.decide(unknown.copy(minutes = 3), or).accept)
        assertTrue("a known price still accepts alone", DecisionEngine.decide(unknown.copy(price = 25.0), or).accept)
        // With the price alone the AND rule stands (ReviewFixesTest.c03): an ambiguous offer's unread price passes.
        assertTrue(DecisionEngine.decide(unknown, EngineConfig(priceEnabled = true, minPrice = 20.0, logicMode = LogicMode.OR)).accept)
    }

    /** E4: a live profile that read the destination makes the offer unambiguous. */
    @Test fun e4_a_profile_destination_settles_the_ambiguity() {
        val p = policy("""{"schema":5,"profiles":[{"id":"jeeny_dest","app":"jeeny","mode":"live",
            "when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]},
            "destination":{"find":[{"contains":"النرجس"}],"take":"text"}}]}""")
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = row(1300)),
            FakeNode(text = "⃁ 25.50", rect = row(1400)),
            FakeNode(text = "حي النرجس، الرياض", rect = row(1500)),
            FakeNode(text = "قبول العرض", isClickable = true, rect = row(2200)),
        ))
        val ride = RideApps.read(RideApp.JEENY, root, 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true)!!
        assertEquals("jeeny_dest", ride.profileId)
        assertEquals("حي النرجس، الرياض", ride.destination)
        assertFalse(ride.addressAmbiguous)
    }

    /** E5: the one address of an ambiguous read is the pickup; an exclusion keyword may not reject it. */
    @Test fun e5_exclude_keywords_skip_an_ambiguous_read() {
        val cfg = EngineConfig(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "النرجس")
        val pickupOnly = ParsedRide(price = 20.0, minutes = 4, acceptNode = accept, addressAmbiguous = true, addresses = listOf("حي النرجس"))
        assertTrue(DecisionEngine.decide(pickupOnly, cfg).accept)
        assertEquals("exclude_no_dest_safe_reject", DecisionEngine.decide(pickupOnly, cfg.copy(destExcludeRejectOnUnknown = true)).reason)
    }

    /** E6: «reject when the destination cannot be read» rejects in include mode too, sniping without one on. */
    @Test fun e6_include_reject_on_unknown_rejects() {
        val cfg = EngineConfig(destCheckEnabled = true, destKeywords = "العليا", destIncludeRejectOnUnknown = true)
        assertTrue(cfg.snipingNoDest)
        val ambiguous = ParsedRide(price = 20.0, minutes = 4, acceptNode = accept, addressAmbiguous = true)
        assertEquals("include_no_dest_safe_reject", DecisionEngine.decide(ambiguous, cfg).reason)
        assertTrue("switch off: unknown passes", DecisionEngine.decide(ambiguous, cfg.copy(destIncludeRejectOnUnknown = false)).accept)
    }

    /** E7: Bolt's one address is no destination. */
    @Test fun e7_one_bolt_address_is_ambiguous() {
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "21.84 ر.س", viewId = "ee.mtakso.driver:id/categoryPriceInfo", rect = row(1300)),
            FakeNode(text = "3 دقيقة", rect = row(1400)),
            FakeNode(text = "حي النرجس، الرياض", viewId = "ee.mtakso.driver:id/newOrderAddressText", rect = row(1500)),
            FakeNode(text = "قبول", viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 2150, 1020, 2300)),
        ))
        val ride = BoltScreenReader(EngineConfig()).read(root, 2400)!!
        assertNull(ride.destination)
        assertTrue(ride.addressAmbiguous)
    }

    /** E9: a decided offer whose button was read is tapped there, not at the saved turbo point. */
    @Test fun e9_a_read_button_is_tapped_where_it_is() {
        val flow = OfferFlow({ 50_000L })
        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200, priceEnabled = true, minPrice = 10.0)
        val ride = ParsedRide(price = 30.0, minutes = 3, acceptNode = accept, addressAmbiguous = true, clickX = 300, clickY = 1500)
        val action = flow.onFrame(ride, turbo, true, false, 5, 50_000L, { PostAcceptOutcome.Inconclusive }) {} as FlowAction.Tap
        assertEquals(300, action.pending.tapX)
        assertEquals(1500, action.pending.tapY)
    }

    private fun jeeny(price: String, vararg extra: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
        FakeNode(text = "يبعد 4 دقائق", rect = row(1400)),
        FakeNode(text = price, rect = row(1500)),
    ) + extra + FakeNode(text = "قبول العرض", isClickable = true, rect = Bounds(80, 2180, 1000, 2310)))

    /** E10: currency and unit words count as words: «Ansar» holds «sar», «الإجمالي» holds «م». */
    @Test fun e10_currency_and_units_are_whole_words() {
        val lex = JeenyLexicon()
        assertFalse(lex.currency.found("al ansar st 12"))
        assertFalse(lex.unit.found("الإجمالي 25 ريال"))
        for (u in listOf("12 كم", "900 م", "3.2km", "5 mins", "900 m", "2 كيلومتر")) assertTrue(u, lex.unit.found(u))
        for (c in listOf("25 ر.س", "sar 25", "25 ريال", "earnings 25", "⃁ 25")) assertTrue(c, lex.currency.found(c))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(jeeny("الإجمالي 25 ريال"), 2400)!!
        assertEquals(25.0, ride.price!!, 1e-9)
    }

    /** E17: the Jordanian dinar's three decimals. */
    @Test fun e17_three_dinar_decimals() {
        assertEquals(2.75, JeenyLexicon.priceAmount("2,750 JOD")!!, 1e-9)
        assertEquals(2.75, JeenyLexicon.priceAmount("2,750 دينار")!!, 1e-9)
        assertEquals(25.5, JeenyLexicon.priceAmount("25.50 ر.س")!!, 1e-9)
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(jeeny("2,750 JOD"), 2400)!!
        assertEquals(2.75, ride.price!!, 1e-9)
    }

    /** E11: a screen profile does not walk past the read's deadline. */
    @Test fun e11_a_profile_keeps_the_read_deadline() {
        val p = policy("""{"schema":5,"profiles":[{"id":"jeeny_live","app":"jeeny","mode":"live",
            "when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]}}]}""")
        val cfg = EngineConfig(policy = p)
        val inTime = RideApps.read(RideApp.JEENY, jeeny("⃁ 25.50"), 2400, cfg, null, { 0L }, minutesSettled = true)
        assertEquals("jeeny_live", inTime?.profileId)
        val late = RideApps.read(RideApp.JEENY, jeeny("⃁ 25.50"), 2400, cfg, null, { 10_000L }, hardDeadline = 1L, minutesSettled = true)
        assertNull(late?.profileId)
        val aborted = RideApps.read(RideApp.JEENY, jeeny("⃁ 25.50"), 2400, cfg, null, { 0L },
            abort = java.util.concurrent.atomic.AtomicBoolean(true), minutesSettled = true)
        assertNull(aborted?.profileId)
    }

    /** E12: Petra's offer card says «نقطة الانطلاق»; the tap is confirmed only by Petra's own trip screen. */
    @Test fun e12_a_petra_offer_card_is_not_a_confirmed_tap() {
        val card = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "6.50 د.أ", viewId = "x:id/estimated_trip_price", rect = row(1200)),
            FakeNode(viewId = "x:id/accept_reject_layout", rect = row(1250)),
            FakeNode(text = "نقطة الانطلاق", viewId = "x:id/point_label", rect = row(1300)),
            FakeNode(text = "5 دقائق", viewId = "x:id/point_subtitle", rect = row(1370)),
            FakeNode(text = "نقطة الوصول", viewId = "x:id/point_label", rect = row(1500)),
            FakeNode(text = "شارع الجامعة، عمان", viewId = "x:id/point_subtitle", rect = row(1570)),
            FakeNode(text = "قبول", viewId = "x:id/accept_button", isClickable = true, rect = row(2200)),
        ))
        assertNotEquals(PostAcceptOutcome.Confirmed(null), PostAcceptVerifier.verify(card, EnginePolicy.DEFAULT, RideApp.PETRA))
        val trip = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(FakeNode(text = "نقطة الإنطلاق", rect = row(1300)), FakeNode(text = "إلغاء الرحلة", rect = row(2000))))
        assertEquals(PostAcceptOutcome.Confirmed(null), PostAcceptVerifier.verify(trip, EnginePolicy.DEFAULT, RideApp.PETRA))
    }

    /** E13: after the smart delay only the same offer is tapped, at its button as read again. */
    @Test fun e13_the_delayed_tap_checks_the_offer_again() {
        val pending = PendingRide(price = 25.0, minutes = 4, destination = null, identity = 1, detectedAtMs = 0, clickedAtMs = 0, delayMs = 400,
            tapX = 0, tapY = 0, provider = "jeeny")
        val same = ParsedRide(price = 25.0, minutes = 4, acceptNode = accept)
        val other = ParsedRide(price = 31.0, minutes = 9, acceptNode = accept)
        assertEquals(PostClickRetry.AfterDelay.TAP_READ_AGAIN, PostClickRetry.afterDelay(pending, pending, same, hadNode = true))
        assertEquals(PostClickRetry.AfterDelay.LEAVE, PostClickRetry.afterDelay(pending, pending, other, hadNode = true))
        assertEquals(PostClickRetry.AfterDelay.LEAVE, PostClickRetry.afterDelay(pending, pending, null, hadNode = true))
        assertEquals(PostClickRetry.AfterDelay.TAP_AS_READ, PostClickRetry.afterDelay(pending, pending, null, hadNode = false))
    }

    /** E18: a negative or non-finite gesture point is clamped, never thrown on the main thread. */
    @Test fun e18_gesture_points_stay_on_screen() {
        assertEquals(0f to 5f, TapStyle.onScreen(-3f, 5f))
        assertEquals(10f to 0f, TapStyle.onScreen(10f, Float.NaN))
    }

    /** E20: a long reason keeps both bands within the server's 48 characters. */
    @Test fun e20_the_time_band_survives_a_long_reason() {
        val cfg = EngineConfig(priceEnabled = true, maxPrice = 10.0, timeEnabled = true, maxTime = 5)
        val ride = ParsedRide(price = 100.0, minutes = 60, priceSource = "near")
        val reason = RejectionInsight.telemetryReason("failed_price_time_destination", ride, cfg)
        assertTrue(reason, reason.length <= 48)
        assertTrue(reason, reason.endsWith(".t-hi-99"))
        assertTrue(reason, ".p-hi-99-near" in reason)
        assertTrue(Regex("^[a-z0-9_.:-]{1,48}$").matches(reason))
        assertNotNull(RejectionInsight.summarize(listOf(RejectionInsight.Tally(reason, 1))).timeAbove.takeIf { it == 1L })
    }
}
