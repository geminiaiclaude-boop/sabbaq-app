package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    /**
     * Owner 2026-11-13: a value Sabbaq could not read (fare, destination) never turns an offer down, under OR as under
     * AND; only the driver's conditions on what was read do. The reading gap is fixed instead.
     */
    @Test fun what_sabbaq_could_not_read_never_rejects() {
        val or = EngineConfig(priceEnabled = true, minPrice = 20.0, timeEnabled = true, maxTime = 5, logicMode = LogicMode.OR)
        val unknown = ParsedRide(price = null, minutes = 15, acceptNode = accept, addressAmbiguous = true)
        assertTrue(DecisionEngine.decide(unknown, or).accept)
        assertTrue(DecisionEngine.decide(unknown, or.copy(logicMode = LogicMode.AND, maxTime = 30)).accept)
        assertTrue(DecisionEngine.decide(unknown.copy(addressAmbiguous = false, destination = "حي النرجس",
            addresses = listOf("حي العليا", "حي النرجس")), or.copy(logicMode = LogicMode.AND, maxTime = 30)).accept)
        val dest = or.copy(destCheckEnabled = true, destHomeMode = DestinationMode.INCLUDE, destKeywords = "النرجس")
        assertTrue("a hidden destination does not reject", DecisionEngine.decide(unknown.copy(price = 10.0), dest).accept)
        // What was read still decides.
        val read = ParsedRide(price = 10.0, minutes = 15, acceptNode = accept, addressAmbiguous = false,
            destination = "حي العليا", addresses = listOf("حي الملقا", "حي العليا"))
        assertFalse(DecisionEngine.decide(read, dest).accept)
        assertFalse(DecisionEngine.decide(read.copy(minutes = 15), or.copy(logicMode = LogicMode.AND)).accept)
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
            abort = app.sabbaq.core.AbortFlag(true), minutesSettled = true)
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

    private fun bolt(vararg nodes: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = nodes.toList())

    /** E14: Bolt's generic id «button» is no accept control by itself: a «go online» button beside an earnings line. */
    @Test fun e14_a_generic_bolt_button_needs_an_accept_word_or_the_offer() {
        val goOnline = FakeNode(text = "اتصل الآن", viewId = "ee.mtakso.driver:id/button", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        val earnings = bolt(FakeNode(text = "أرباح اليوم 125.50 ر.س", rect = row(1300)), goOnline)
        assertNull("an earnings line and a low generic button are no offer", BoltScreenReader(EngineConfig()).read(earnings, 2400))
        val withTime = bolt(FakeNode(text = "أرباح اليوم 125.50 ر.س", rect = row(1300)), FakeNode(text = "آخر رحلة قبل 5 دقائق", rect = row(1400)), goOnline)
        assertNull(BoltScreenReader(EngineConfig()).read(withTime, 2400))
        // An accept word on the generic button, or on its label inside it, still makes it the control.
        val english = FakeNode(text = "Accept", viewId = "ee.mtakso.driver:id/button", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        assertSame(english, BoltScreenReader(EngineConfig()).read(bolt(FakeNode(text = "21.84 ر.س", rect = row(1300)), FakeNode(text = "3 دقيقة", rect = row(1400)), english), 2400)!!.acceptNode)
        val inner = FakeNode(text = "Accept order", rect = Bounds(100, 2180, 980, 2270))
        val wrapper = FakeNode(viewId = "ee.mtakso.driver:id/button", isClickable = true, rect = Bounds(60, 2150, 1020, 2300), children = listOf(inner))
        assertSame(wrapper, BoltScreenReader(EngineConfig()).read(bolt(FakeNode(text = "21.84 ر.س", rect = row(1300)), FakeNode(text = "3 دقيقة", rect = row(1400)), wrapper), 2400)!!.acceptNode)
        // A label-less generic button on a screen with the offer's full evidence is the button (not a blind point).
        val bare = FakeNode(viewId = "ee.mtakso.driver:id/button", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        val offer = bolt(FakeNode(text = "صافي 20", rect = row(1000)), FakeNode(text = "4 دقائق", rect = row(1100)), FakeNode(text = "12 دقيقة", rect = row(1300)),
            FakeNode(text = "رفض", isClickable = true, rect = row(1500)), bare)
        assertSame(bare, BoltScreenReader(EngineConfig()).read(offer, 2400)!!.acceptNode)
        // The real accept id needs no word, as before.
        val real = FakeNode(viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 1150, 1020, 1300))
        assertSame(real, BoltScreenReader(EngineConfig()).read(bolt(FakeNode(text = "21.84 ر.س", rect = row(900)), FakeNode(text = "3 دقيقة", rect = row(1000)), real), 2400)!!.acceptNode)
    }

    private val learned = LearnedOfferIds("me.com.easytaxista:id/btn", "me.com.easytaxista:id/price", "me.com.easytaxista:id/time")
    private fun learnedScreen(label: String, vararg extra: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
        FakeNode(text = "يبعد 4 دقائق", viewId = learned.timeId, rect = row(1400)),
        FakeNode(text = "⃁ 25.50", viewId = learned.priceId, rect = row(1500)),
    ) + extra + FakeNode(text = label, viewId = learned.acceptId, isClickable = true, rect = Bounds(100, 2200, 980, 2290)))

    /** E15: the learned-id shortcut keeps the full read's accept rules and never takes a trip screen's control. */
    @Test fun e15_the_learned_id_shortcut_keeps_the_accept_rules() {
        val reader = JeenyScreenReader(EngineConfig()) { 0L }
        assertNotNull("an offer still reads by its ids", reader.readByLearnedIds(learnedScreen("قبول العرض"), learned))
        assertNull("a trip phrase is no accept control", reader.readByLearnedIds(learnedScreen("عرض الاتجاهات"), learned))
        assertNull("a weak word only as a whole word", reader.readByLearnedIds(learnedScreen("معرض السيارات"), learned))
        assertNull("a trip's «تأكيد» with trip text on screen", reader.readByLearnedIds(learnedScreen("تأكيد", FakeNode(text = "إنهاء المشوار", rect = row(1700))), learned))
        assertNotNull("an explicit accept word stands on any screen, as in the full read",
            reader.readByLearnedIds(learnedScreen("قبول", FakeNode(text = "إنهاء المشوار", rect = row(1700))), learned))
    }

    /** E16: Jeeny's unknown-minutes offer with no fare (no price condition) is decided, not «no data». */
    @Test fun e16_an_unknown_minutes_offer_without_fare_is_decided() {
        val screen = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد دقائق", rect = row(1400)),
            FakeNode(text = "قبول العرض", className = "android.widget.Button", isClickable = true, rect = Bounds(80, 2180, 1000, 2310)),
        ))
        val time = EngineConfig(timeEnabled = true, maxTime = 5)
        val ride = JeenyScreenReader(time) { 0L }.read(screen, 2400, minutesSettled = true)!!
        assertNull(ride.price)
        assertEquals("unknown", ride.minutesSource)
        val d = DecisionEngine.decide(ride, time)
        assertTrue(d.reason, d.accept)
        // The full path (a keyword condition on) too.
        assertTrue(DecisionEngine.decide(ride, time.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "x")).accept)
        // The reference's rule for unknown time («fail») still rejects it by the time condition, not for missing data.
        val fail = time.copy(policy = policy("""{"schema":2,"reading":{"unknown_time":"fail"}}"""))
        assertEquals("failed_time", DecisionEngine.decide(ride, fail).reason)
        // Nothing read at all, or a trip screen, stays «no data».
        assertEquals("no_ride_data_detected", DecisionEngine.decide(ParsedRide(acceptNode = accept), time).reason)
        assertEquals("no_ride_data_detected", DecisionEngine.decide(ParsedRide(acceptNode = accept, minutesSource = "unknown", isActiveRide = true), time).reason)
        // A trip's confirm dialog with a time hint is never such an offer (handbook §4 item 7).
        val dialog = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد دقائق", rect = row(1400)),
            FakeNode(text = "تأكيد", className = "android.widget.Button", isClickable = true, rect = Bounds(80, 2180, 1000, 2310)),
        ))
        assertNull(JeenyScreenReader(time) { 0L }.read(dialog, 2400, minutesSettled = true))
    }

    /** E19: no root read on the main thread while a tap waits; the late capture reads on the reader pool. */
    @Test fun e19_no_root_read_on_the_main_thread_after_a_tap() {
        val host = (repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHost.kt").readText() + "\n" + repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHostRemote.kt").readText()).replace("\r\n", "\n")
        val late = host.substringAfter("private fun lateCapture").substringBefore("\n    }\n")
        // The root read is the active window's or, on the lock screen, the ride app's window in front (activeOrFrontRideRoot).
        // Off the main thread, on the secondary threads since audit 09 P1-1 (it must not hold an offer's read).
        assertTrue("the late capture reads off the main thread", late.indexOf("auxPool.execute") in 0 until late.indexOf("activeOrFrontRideRoot("))
        val event = host.substringAfter("fun onEvent(event: AccessibilityEvent)").substringBefore("\n    }\n")
        assertTrue("a waiting tap's frames are booked off the main thread", "allowAsyncBook = (contentChange && flow.pending == null) || flow.pending != null" in event)
        val finish = host.substringAfter("private fun finishBookedRead").substringBefore("\n    }\n")
        assertTrue("the frame's plan knows whether a tap waits", "frame.rereads, config(), waiting)" in finish && "frame.priceHolds, waiting)" in finish)
        // FramePlan (the phone's and the package's): no pause or extra read while a tap waits.
        val plan = FramePlan
        assertEquals(0L, plan.holdMs(ParsedRide(acceptNode = null), EngineConfig(priceEnabled = true, minPrice = 10.0), 0L, 0, waiting = true))
        assertFalse(plan.reread(null, "no_price", "a=1", 0, EngineConfig(), waiting = true))
    }
}
