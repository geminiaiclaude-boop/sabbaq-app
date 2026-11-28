package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.zones.CityIndex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batch 12, the entry of the accept cycle: booked reads that ended each other or lost their waits (E1, E2) and taps
 * that were never sent yet waited for a confirmation (E3), the live accept test (E4), and the readers: screen profiles,
 * the listed packages, Bolt's net fare and the word patterns (E5 to E9); then the decision: turbo's instant tap, a time
 * check without a limit and map answers of another shape (E10 to E12); then the tap on a rooted phone: a touch over
 * the screen's edge, the device list read on the tap's path, the tap that follows a shell's late answer and the shell's
 * unread errors (E13 to E16); then what follows the tap: a trip screen decided as an offer, a part of
 * the trip screen that confirmed nothing, policy words written with capitals, the map opened in the other ride app and
 * policy lists built at every node (E17 to E21); and turbo's condition rule
 * set from the administration (E22). Each test fails on the code before its fix.
 */
class EngineReviewBatch12Test {
    private val host = (repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHost.kt").readText() + "\n" + repoFile("client/src/main/java/app/sabbaq/service/engine/EngineHostRemote.kt").readText()).replace("\r\n", "\n")
    private val service = repoFile("client/src/main/java/app/sabbaq/service/SabbaqA11yService.kt").readText().replace("\r\n", "\n")
    private val shell = repoFile("client/src/main/java/app/sabbaq/service/engine/RootShell.kt").readText().replace("\r\n", "\n")
    private fun body(source: String, signature: String) = source.substringAfter(signature).substringBefore("\n    }\n")

    /** E1: a read that finished is decided; one that a newer booking replaced is dropped, never booked again. */
    @Test fun e1_a_booked_read_is_decided_dropped_or_booked_again() {
        assertEquals(BookedRead.Next.DROP, BookedRead.next(began = false, replaced = false, gaveUp = false))
        assertEquals(BookedRead.Next.DECIDE, BookedRead.next(began = true, replaced = false, gaveUp = false))
        assertEquals("what it read is real", BookedRead.Next.DECIDE, BookedRead.next(began = true, replaced = true, gaveUp = false))
        assertEquals("the idle budget passed", BookedRead.Next.BOOK_AGAIN, BookedRead.next(began = true, replaced = false, gaveUp = true))
        assertEquals("the newer read answers", BookedRead.Next.DROP, BookedRead.next(began = true, replaced = true, gaveUp = true))
        assertTrue("BookedRead.next(began = root != null, replaced = abort.get(), gaveUp = parsed?.aborted == true)" in body(host, "private fun runBookedRead"))
        val finish = body(host, "private fun finishBookedRead")
        assertTrue("result.next == BookedRead.Next.DROP) return" in finish)
        assertTrue("if (result.next == BookedRead.Next.DECIDE) {" in finish)
    }

    /** E2: every further read of one screen change keeps the waits the others already used. */
    @Test fun e2_a_read_booked_again_keeps_its_waits() {
        val frame = ReadFrame(5L).afterPriceHold().afterZoneHold().afterAbandon().afterReread().afterAbandon()
        assertEquals(ReadFrame(5L, abandons = 1, rereads = 1, priceHolds = 1, zoneHolds = 1), frame.copy(waits = WaitLog()))
        assertEquals("and the reads it took, for the tap's telemetry", 6, frame.waits.reads)
        assertEquals("a wait gives the idle budget back", 0, frame.afterPriceHold().abandons)
        assertEquals(0, frame.afterZoneHold().abandons)
        assertEquals(2, frame.afterAbandon().abandons)
        val finish = body(host, "private fun finishBookedRead")
        // Each wait is logged with its length for the tap's telemetry (WaitLog, 2026-11-19).
        // The fare and destination waits are one hold with their parts since audit 10 (planParts).
        for (step in listOf("frame.afterPriceHold(pricePart, destinationPart)", "frame.afterZoneHold(zoneHold)",
                "frame.afterReread(delays[frame.rereads])", "bookRootRead(frame.afterAbandon())")) assertTrue(step, step in finish)
        assertFalse("no read starts its waits from zero", "ReadFrame(frame.detectedAtMs" in finish)
    }

    private var now = 100_000L
    private val flow = OfferFlow({ now })
    private val outcomes = ArrayList<PendingOutcome>()
    private val accept = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
    private fun offer(price: Double = 25.0) = ParsedRide(price = price, minutes = 4, acceptNode = accept, addressAmbiguous = true, clickX = 540, clickY = 2200)
    private val trip = ParsedRide(isActiveRide = true, provider = "jeeny")
    private fun frame(parsed: ParsedRide?) =
        flow.onFrame(parsed, EngineConfig(), true, false, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it }

    /** E3: a tap that was not sent waits for nothing: no «disappeared», no late confirmation by a trip taken by hand. */
    @Test fun e3_a_tap_never_sent_is_no_tap_that_vanished() {
        val tap = frame(offer()) as FlowAction.Tap
        assertTrue(flow.onNotDispatched(tap.pending))
        assertNull(flow.pending)
        assertFalse("only once", flow.onNotDispatched(tap.pending))
        now += OfferFlow.WATCHDOG_MS
        assertNull("the watchdog has nothing to resolve", flow.onWatchdog(tap.pending))
        now += 5_000
        assertEquals(FlowAction.Idle("active_ride"), frame(trip))
        assertTrue("nothing was reported for it: $outcomes", outcomes.isEmpty())
    }

    /** E3: the same offer is decided again after the same-ride pause, another offer at once. */
    @Test fun e3_the_offer_is_decided_again() {
        val tap = frame(offer()) as FlowAction.Tap
        flow.onNotDispatched(tap.pending)
        now += 300
        assertEquals(FlowAction.Idle("same_ride_cooldown"), frame(offer()))
        assertTrue("another offer", frame(offer(price = 40.0)) is FlowAction.Tap)
        flow.onNotDispatched(flow.pending!!)
        now += OfferFlow.SAME_RIDE_COOLDOWN_MS + 1
        assertTrue("the same offer, later", frame(offer(price = 40.0)) is FlowAction.Tap)
        assertTrue(outcomes.isEmpty())
    }

    /** E3: a tap that is not the pending one changes nothing. */
    @Test fun e3_only_the_pending_tap_is_given_up() {
        val first = (frame(offer()) as FlowAction.Tap).pending
        val other = PendingRide(25.0, 4, null, first.identity, now, now, 0L)
        assertFalse(flow.onNotDispatched(other))
        assertTrue(flow.pending === first)
        now += OfferFlow.WATCHDOG_MS
        assertTrue(flow.onWatchdog(first) is PendingOutcome.Disappeared)
    }

    /** E3: a blind turbo touch the system refused is not sent again on every event; the offer is read meanwhile. */
    @Test fun e3_a_refused_turbo_touch_waits() {
        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200, priceEnabled = false, timeEnabled = false)
        val blind = flow.onTurboSignal(turbo, now)
        assertNotNull(blind)
        assertTrue(flow.onNotDispatched(blind!!, holdMs = 2_500))
        now += 400
        assertNull("held", flow.onTurboSignal(turbo, now))
        assertTrue("the read button is tapped", flow.onFrame(offer(), turbo, true, true, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it } is FlowAction.Tap)
        flow.onNotDispatched(flow.pending!!, holdMs = 2_500)
        now += 2_500
        assertNotNull("free again", flow.onTurboSignal(turbo, now))
        flow.reset()
        assertNotNull("a reset frees it at once", flow.onTurboSignal(turbo, now))
    }

    /** E3: what follows a tap: its retries, an immediate read and tap, a wait for a held click, or giving it up. */
    @Test fun e3_what_follows_a_tap() {
        val tapped = PendingRide(25.0, 4, null, 7, 0L, 0L, 0L)
        val blind = PendingRide(null, null, null, 0, 0L, 0L, 0L)
        fun after(method: String, p: PendingRide = tapped, node: Boolean = true, held: Boolean = false, retries: Boolean = true) =
            PostClickRetry.afterTap(method, p, node, held, retries)
        for (sent in listOf("semantic", "semantic_refreshed", "parent", "gesture", "root", "turbo")) assertEquals(sent, PostClickRetry.AfterTap.RETRY, after(sent))
        for (moved in listOf(TapLadder.STALE, "not_dispatched:empty_bounds", "not_dispatched:gesture_refused")) {
            assertEquals(moved, PostClickRetry.AfterTap.RETRY_NOW, after(moved))
            assertEquals("a held click does not stop the read", PostClickRetry.AfterTap.RETRY_NOW, after(moved, held = true))
            assertEquals("retries off", PostClickRetry.AfterTap.RELEASE, after(moved, retries = false))
            assertEquals("no button was read", PostClickRetry.AfterTap.RELEASE, after(moved, node = false))
            assertEquals("nothing to compare", PostClickRetry.AfterTap.RELEASE, after(moved, p = blind))
            assertEquals("the held click may land", PostClickRetry.AfterTap.WAIT, after(moved, retries = false, held = true))
        }
        for (never in listOf("not_dispatched:gate", "not_dispatched:foreign_node", "not_dispatched:changed", "not_dispatched:no_method")) {
            assertEquals(never, PostClickRetry.AfterTap.RELEASE, after(never))
        }
        assertEquals(PostClickRetry.AfterTap.WAIT, after("not_dispatched:no_method", held = true))
    }

    /** E3 in the host and the service: the unsent tap is given up, and only a tap that was sent counts as one. */
    @Test fun e3_the_host_gives_up_and_the_service_counts_only_sent_taps() {
        val watchdog = body(host, "private fun watchdog")
        assertTrue("if (tapSession.unsentNotHeld(pending)) giveUp(pending) else flow.onWatchdog(pending, ::verifyActiveWindow)" in watchdog)
        assertEquals("every watchdog goes through it", 1, host.split("flow.onWatchdog(").size - 1)
        assertTrue("flow.onNotDispatched(pending, config().policy.timing.sameRideCooldownMs)" in body(host, "private fun giveUp"))
        val delay = body(host, "private fun afterSmartDelay")
        assertTrue("the ladder of an earlier tap is not reported for this one", delay.indexOf("lastLadder = null") in 0 until delay.indexOf("finish(\"not_dispatched:changed\")"))
        val schedule = body(host, "private fun scheduleTap")
        assertTrue("PostClickRetry.AfterTap.RELEASE -> giveUp(pending)" in schedule)
        val turbo = body(host, "private fun turboTap")
        assertTrue("if (method.startsWith(PostClickRetry.NOT_DISPATCHED)) giveUp(pending)" in turbo)
        val retry = body(host, "private fun retryClick")
        assertTrue("listener.onClickRetried(pending, method, first)" in retry)
        assertTrue(retry.split("giveUp(pending, retriesOnly = true)").size - 1 >= 4)

        val onTap = body(service, "override fun onTap")
        assertFalse("a click is shown only for a tap that was sent", "liveness.click(now)" in onTap || "runtimeStatus.click(now)" in onTap)
        assertTrue("tapSent(now)" in onTap.substringAfter("} else {"))
        val sent = body(service, "private fun tapSent")
        // The liveness and runtime-status objects were removed as dead (audit 02 D-01); the funnel and the tap time stay.
        for (line in listOf("lastA11yTapAt = now", "DiagnosisRepository.funnel.tapped()")) assertTrue(line, line in sent)
        assertTrue("if (first) {" in body(service, "override fun onClickRetried"))
    }

    /** E4: the live accept test reads with the rules in effect and taps its mock card whatever the driver's conditions. */
    @Test fun e4_the_live_accept_test_checks_the_path_not_the_offer() {
        val test = body(service, "private fun handleLiveAcceptTest")
        assertTrue("val config = FleetRepository.effectiveConfig(Settings.engineConfig)" in test)
        assertFalse("a fare limit above the mock fare is no refused tap", "DecisionEngine.decide" in test)
        assertTrue("it is tapped once", "if (LiveAcceptTest.hasDispatched() || !::host.isInitialized) return" in test)
    }

    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""") as JsonObject).getOrThrow()
    private fun screen(vararg nodes: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = nodes.toList())
    private fun read(root: FakeNode, policy: EnginePolicy = EnginePolicy.DEFAULT, onMiss: ((String, String?) -> Unit)? = null) =
        RideApps.read(RideApp.JEENY, root, 2400, EngineConfig(policy = policy), null, { 0L }, minutesSettled = true, onMiss = onMiss)

    /** E5: an offer a live profile read is no miss of the built-in reader; the miss stands when the profile finds no button either. */
    @Test fun e5_an_offer_a_live_profile_read_is_no_miss() {
        fun newScreen() = screen(FakeNode(text = "يبعد 4 دقائق", rect = row(1300)),
            FakeNode(text = "خذ الطلب | 25.50 ر.س", isClickable = true, rect = Bounds(60, 2150, 1020, 2300)))
        val builtIn = ArrayList<String>()
        assertNull("the built-in reader does not know this button", read(newScreen()) { reason, _ -> builtIn += reason })
        assertEquals(1, builtIn.size)

        val live = policy("""{"schema":5,"profiles":[{"id":"new_button","app":"jeeny","mode":"live","when":[{"starts":"خذ الطلب"}],
            "accept":{"find":[{"starts":"خذ الطلب"}]},"price":{"find":[{"in":"accept"}],"take":"currency_number","range":[1,800]},
            "minutes":{"find":[{"contains":"يبعد"}],"take":"number","range":[0,120]}}]}""")
        val misses = ArrayList<String>()
        val ride = read(newScreen(), live) { reason, _ -> misses += reason }!!
        assertNotNull(ride.acceptNode)
        assertEquals(25.5, ride.price!!, 1e-9)
        assertEquals(4, ride.minutes)
        assertTrue("an offer that was read and tapped is not reported as one that was not read: $misses", misses.isEmpty())

        val blind = policy("""{"schema":5,"profiles":[{"id":"blind","app":"jeeny","mode":"live","when":[{"contains":"يبعد"}],
            "accept":{"find":[{"text":"no such button"}]}}]}""")
        assertNull(read(newScreen(), blind) { reason, _ -> misses += reason })
        assertEquals("the built-in reader's miss stands", builtIn, misses)
    }

    /** E6: a profile's fare needs its currency as a word, like the built-in reader: «sar» inside a street name is none. */
    @Test fun e6_a_profile_fare_needs_the_currency_as_a_word() {
        val p = policy("""{"schema":5,"profiles":[{"id":"fare_word","app":"jeeny","mode":"live","when":[{"contains":"يبعد"}],
            "accept":{"find":[{"text":"قبول"}]},"price":{"find":[{"cls":"TextView"}],"take":"currency_number","range":[1,800]}}]}""")
        val root = screen(FakeNode(text = "يبعد 4 دقائق", rect = row(1300)), FakeNode(text = "Al Ansar St 12", rect = row(1500)),
            FakeNode(text = "25.50 SAR", rect = row(1700)), accept)
        val ride = read(root, p)!!
        assertEquals("profile", ride.priceSource)
        assertEquals(25.5, ride.price!!, 1e-9)
    }

    /** E7: a package the policy added is a ride app however its window spells it, as it is where its offers are read. */
    @Test fun e7_a_package_the_policy_added_is_listed_in_any_case() {
        try {
            RideApps.usePolicy(policy("""{"schema":6,"lists":{"apps.petra_packages":{"add":["com.petraride_captain2"]}}}"""))
            assertEquals(RideApp.PETRA, RideApps.of("com.PetraRide_Captain2", TargetApp.BOTH))
            assertTrue(RideApps.isListed("com.petraride_captain2"))
            assertTrue("the window's own capitals", RideApps.isListed("com.PetraRide_Captain2"))
            assertFalse(RideApps.isListed("com.petraride_other"))
        } finally {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
        }
    }

    /** E8: Bolt's net fare keeps its decimals when they follow a comma, like its fare beside a currency. */
    @Test fun e8_a_bolt_net_fare_keeps_its_comma_decimals() {
        fun offer(net: String) = screen(FakeNode(text = net, rect = row(1000)), FakeNode(text = "4 دقائق", rect = row(1100)),
            FakeNode(text = "12 دقيقة", rect = row(1300)), FakeNode(text = "رفض", isClickable = true, rect = row(1500)),
            FakeNode(viewId = "ee.mtakso.driver:id/button", isClickable = true, rect = Bounds(60, 2150, 1020, 2300)))
        assertEquals(12.5, BoltScreenReader(EngineConfig()).read(offer("صافي 12,50"), 2400)!!.price!!, 1e-9)
        assertEquals(12.5, BoltScreenReader(EngineConfig()).read(offer("صافي 12.50"), 2400)!!.price!!, 1e-9)
        assertEquals(20.0, BoltScreenReader(EngineConfig()).read(offer("صافي 20"), 2400)!!.price!!, 1e-9)
    }

    /** E9: no words match nothing, and the check after a tap walks no further than a read does. */
    @Test fun e9_no_words_match_nothing_and_the_check_after_a_tap_is_bounded() {
        assertFalse(JeenyLexicon.anyOf(emptyList()).found("قبول"))
        assertFalse(JeenyLexicon.anyOf(listOf("")).found("قبول"))
        assertTrue(JeenyLexicon.anyOf(listOf("قبول", "")).found("قبول العرض"))

        val p = policy("""{"schema":5,"profiles":[{"id":"trip","app":"jeeny","mode":"live","kind":"trip","when":[{"contains":"راكبك"}],
            "confirm":[{"contains":"راكبك بانتظارك"}]}]}""")
        fun trip(before: Int) = screen(*Array(before) { FakeNode(text = "row $it") }, FakeNode(text = "راكبك بانتظارك"))
        assertEquals(true, ScreenProfiles.confirmState(p.profiles, RideApp.JEENY, null, trip(50), 2400))
        assertNull("past a read's node cap", ScreenProfiles.confirmState(p.profiles, RideApp.JEENY, null, trip(JeenyScreenReader.nodeCap(2400)), 2400))
    }

    private val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200)

    /** E10: turbo taps before any read only while no condition could refuse the offer; the policy keeps the reference's list. */
    @Test fun e10_turbo_taps_blind_only_while_no_condition_can_refuse() {
        assertTrue(turbo.instantTurbo)
        val conditions = mapOf(
            "avoided words" to turbo.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "المطار"),
            "avoided zones" to turbo.copy(destExcludeZonesEnabled = true),
            "wanted zones" to turbo.copy(destZonesEnabled = true),
            "the smart destination" to turbo.copy(smartDestActive = true, smartDestLat = 24.7, smartDestLng = 46.7),
            "payment" to turbo.copy(paymentFilterMode = PaymentMode.CASH),
            "rating" to turbo.copy(ratingFilterEnabled = true, minRating = 4.5),
            "wait and save" to turbo.copy(waitSaveFilterMode = WaitSaveMode.EXCLUDE),
        )
        for ((name, config) in conditions) assertFalse(name, config.instantTurbo)
        assertTrue("a rating check without a value checks nothing", turbo.copy(ratingFilterEnabled = true).instantTurbo)
        assertNull("no blind tap while a condition is on", flow.onTurboSignal(conditions.getValue("avoided zones"), now))

        val reference = EnginePolicy.DEFAULT.copy(decision = EnginePolicy.DEFAULT.decision.copy(turboWaitsForEveryCondition = false))
        fun underReference(name: String) = conditions.getValue(name).copy(policy = reference).instantTurbo
        assertTrue(underReference("avoided words"))
        assertTrue(underReference("payment"))
        assertFalse("the reference's own list", underReference("the smart destination"))
        assertFalse(turbo.copy(policy = reference, priceEnabled = true, minPrice = 10.0).instantTurbo)
        assertFalse(turbo.copy(policy = reference, snipingNoDest = false).instantTurbo)
    }

    /** E11: a time check switched on without a limit checks nothing: under «or» it passed every offer the price refused. */
    @Test fun e11_a_time_check_without_a_limit_is_no_condition() {
        fun cheap(minutes: Int) = ParsedRide(price = 12.0, minutes = minutes, addressAmbiguous = true)
        val config = EngineConfig(priceEnabled = true, minPrice = 20.0, timeEnabled = true, logicMode = LogicMode.OR)
        assertFalse(config.timeFilterOn)
        assertEquals("failed_price", DecisionEngine.decide(cheap(4), config).reason)
        assertTrue("tm=0" in ConditionFlags.of(config))
        assertTrue("it holds no blind tap back", turbo.copy(timeEnabled = true).instantTurbo)

        val limited = config.copy(maxTime = 5)
        assertTrue(limited.timeFilterOn)
        assertTrue("near enough passes under «or»", DecisionEngine.decide(cheap(4), limited).accept)
        assertEquals("failed_price_time", DecisionEngine.decide(cheap(9), limited).reason)
        assertTrue("tm=1" in ConditionFlags.of(limited))
        assertFalse(turbo.copy(timeEnabled = true, minTime = 2).instantTurbo)
    }

    /** E12: a map server's answer of another shape is skipped, never thrown on (the city refresh reads it unguarded). */
    @Test fun e12_a_map_answer_of_another_shape_is_skipped() {
        assertNull(CityIndex.cityFromReverse("""{"address":{"city":"الرياض"},"boundingbox":[["24.0"],"25.0","46.0","47.0"]}"""))
        val city = CityIndex.cityFromReverse("""{"address":{"city":{"ar":"x"},"town":"الرياض"},"boundingbox":["24.0","25.0","46.0","47.0"]}""")
        assertEquals("الرياض", city!!.first)
        assertNull(CityIndex.cityFromReverse("""{"name":["x"],"boundingbox":["24.0","25.0","46.0","47.0"]}"""))
        val places = CityIndex.parse("""{"elements":[
            {"type":"node","id":1,"lat":[24.7],"lon":46.7,"tags":{"name":"حي الورود","place":"suburb"}},
            {"type":"node","id":2,"lat":24.7,"lon":46.7,"tags":{"name":{"ar":"x"},"name:ar":"حي العليا","place":"suburb"}}]}""")
        assertEquals(listOf("حي العليا"), places.map { it.name })
        assertTrue(CityIndex.parseDistricts("""{"elements":[{"tags":{"name":["x"]},"members":[]}]}""").isEmpty())
    }

    /** E13: a button at the screen's edge is touched by root in its part on the screen, never at a negative position. */
    @Test fun e13_a_root_touch_stays_on_the_screen() {
        val r = kotlin.random.Random(7)
        repeat(200) {
            val c = RootTap.commands("/dev/input/event4", 10, 5, 200, 120, turbo = true, panel = RootTap.Panel(0, 1079, 0, 2399, 1080, 2400, 0), uniform = { r.nextDouble() }, randomInt = { a, b -> r.nextInt(a, b) })
            val x = c[1].substringAfterLast(' ').toInt()
            val y = c[2].substringAfterLast(' ').toInt()
            assertTrue("$x,$y", x in 0..110 && y in 0..65)
        }
        val gone = RootTap.commands("/dev/input/event4", -300, -300, 200, 120, turbo = true, panel = RootTap.Panel(0, 1079, 0, 2399, 1080, 2400, 0), uniform = { 0.5 }, randomInt = { a, _ -> a })
        assertEquals("a target wholly off the screen", listOf("0", "0"), gone.subList(1, 3).map { it.substringAfterLast(' ') })
    }

    /** E14: the device list is read off the tap's path: after the tap for a known device, rarely before it for an unknown one. */
    @Test fun e14_the_touch_device_is_looked_for_off_the_taps_path() {
        assertEquals(RootTap.Scan.NONE, RootTap.scan(deviceKnown = true, sinceScanMs = RootTap.RESCAN_MS - 1))
        assertEquals("a known device is tapped at once", RootTap.Scan.AFTER_TAP, RootTap.scan(deviceKnown = true, sinceScanMs = RootTap.RESCAN_MS))
        assertEquals("not on every tap", RootTap.Scan.NONE, RootTap.scan(deviceKnown = false, sinceScanMs = RootTap.RESCAN_MS - 1))
        assertEquals(RootTap.Scan.BEFORE_TAP, RootTap.scan(deviceKnown = false, sinceScanMs = RootTap.RESCAN_MS))
        val send = body(shell, "private fun send(")
        assertTrue("RootTap.Scan.BEFORE_TAP) scan(TAP_TIMEOUT_MS)" in send)
        assertFalse("the wait meant for the root prompt never holds a tap", "SU_TIMEOUT_MS" in send)
        assertTrue("RootTap.Scan.AFTER_TAP) scan(TAP_TIMEOUT_MS)" in body(shell, "fun tap("))
        assertTrue("scan(RootTap.SU_TIMEOUT_MS)" in shell.substringAfter("private fun open()").substringBefore("}.getOrDefault"))
    }

    /** E15: the shell answers later than it was asked: the normal tap follows only with the gate open, for the offer still waited for. */
    @Test fun e15_the_tap_after_a_failed_root_touch_is_checked_again() {
        assertEquals("root", RootTap.afterShell(sent = true, gateOpen = false, stillPending = false))
        assertEquals("not_dispatched:gate", RootTap.afterShell(sent = false, gateOpen = false, stillPending = true))
        assertEquals("not_dispatched:changed", RootTap.afterShell(sent = false, gateOpen = true, stillPending = false))
        assertNull("the normal tap follows", RootTap.afterShell(sent = false, gateOpen = true, stillPending = true))
        val tapped = PendingRide(25.0, 4, null, 7, 0L, 0L, 0L)
        for (cause in listOf("gate", "changed")) {
            assertEquals(cause, PostClickRetry.AfterTap.RELEASE, PostClickRetry.afterTap("not_dispatched:$cause", tapped, hadNode = true, clickHeld = false, retries = true))
        }
        assertEquals("the ladder and turbo's gesture", 2, Regex.fromLiteral("RootTap.afterShell(sent, allowed(), flow.pending === pending) ?: ").findAll(host).count())
    }

    /** E16: what the shell writes as errors is read with its output; unread it filled its pipe and the shell stopped answering. */
    @Test fun e16_the_root_shell_reads_its_errors() {
        assertTrue("ProcessBuilder(\"su\").redirectErrorStream(true).start()" in shell)
        assertFalse("Runtime.getRuntime().exec" in shell)
    }

    /** E17: a trip screen read while a tap waits is no offer; with turbo's saved point it was decided and logged as a rejected one. */
    @Test fun e17_a_trip_screen_is_never_decided() {
        val seen = ArrayList<PendingOutcome>()
        fun jeeny(parsed: ParsedRide?, fromRoot: Boolean, verify: () -> PostAcceptOutcome = { PostAcceptOutcome.Inconclusive }) =
            flow.onFrame(parsed, turbo, fromRoot, true, 5, now, verify) { seen += it }
        val tap = jeeny(offer(), true) as FlowAction.Tap
        now += 300
        assertEquals("a changed part of the trip screen rejects nothing", FlowAction.Idle("no_offer"), jeeny(trip, false))
        assertTrue("the tap still waits for its confirmation", flow.pending === tap.pending)
        now += 300
        assertEquals(FlowAction.Idle("confirmed"), jeeny(trip, true) { PostAcceptOutcome.Confirmed(null) })
        assertEquals(listOf<PendingOutcome>(PendingOutcome.Confirmed(tap.pending)), seen)
    }

    /** E18: Jeeny's trip screen confirms a waiting tap through the whole window only, so a changed part that shows it books that read. */
    @Test fun e18_a_part_of_the_trip_screen_books_the_whole_read_while_a_tap_waits() {
        assertTrue(RideWindow.partDecides(aborted = false, hasAccept = true, isActiveRide = false, jeeny = true, tapPending = true))
        assertFalse("nothing of an offer or a trip", RideWindow.partDecides(aborted = false, hasAccept = false, isActiveRide = false, jeeny = true, tapPending = false))
        assertFalse("the read ran out of time", RideWindow.partDecides(aborted = true, hasAccept = true, isActiveRide = false, jeeny = true, tapPending = false))
        assertTrue("a trip under way needs no full read", RideWindow.partDecides(aborted = false, hasAccept = false, isActiveRide = true, jeeny = true, tapPending = false))
        assertFalse("the whole window's check confirms the tap", RideWindow.partDecides(aborted = false, hasAccept = false, isActiveRide = true, jeeny = true, tapPending = true))
        assertTrue("Bolt and Petra are confirmed by the trip screen itself", RideWindow.partDecides(aborted = false, hasAccept = false, isActiveRide = true, jeeny = false, tapPending = true))
        assertTrue("RideWindow.partDecides(it.aborted, it.acceptNode != null, it.isActiveRide, app == RideApp.JEENY, flow.pending != null)" in body(host, "private fun processFrame"))
    }

    /** E19: a word the administrator writes with a capital letter is found like any other, whatever the screen's own capitals. */
    @Test fun e19_a_policy_word_with_capitals_matches() {
        val p = policy("""{"schema":4,"lists":{"maps.jeeny":{"add":["Start Navigation"]},"trip.petra_go_offline":{"add":["Stop Requests"]},
            "trip.petra_confirm":{"add":["Yes"]},"trip.petra_prompt":{"add":["Stop Receiving"]},"setup.no_restrictions":{"add":["Unlimited"]},
            "bolt.active_words":{"add":["Trip Started"]},"petra.accept_words":{"add":["Accept"]},"jeeny.earn_words":{"add":["Your Share"]}}}""")
        val map = FakeNode(text = "Start navigation", isClickable = true)
        assertTrue("the map control", DirectionsButton.find(screen(map), RideApp.JEENY, p) === map)
        val go = FakeNode(text = "STOP REQUESTS", isClickable = true)
        assertTrue("a word inside a label", (TripMode.petraStep(screen(go), p) as TripStep.Tap).node === go)
        val yes = FakeNode(text = "Yes", isClickable = true)
        assertTrue("a whole label", (TripMode.petraStep(screen(FakeNode(text = "Stop receiving requests?"), yes), p) as TripStep.Tap).node === yes)
        val choice = FakeNode(text = "Unlimited", isSelected = true, rect = Bounds(40, 300, 340, 360))
        assertTrue("a settings word", DeviceSetup.isCorrect(DeviceSetup.Family.XIAOMI, DeviceSetup.Step.BATTERY, screen(choice), policy = p))
        val started = screen(FakeNode(text = "trip started", rect = Bounds(60, 2000, 1020, 2080)))
        assertTrue("Bolt's trip screen", BoltScreenReader(EngineConfig(policy = p)).read(started, 2400)!!.isActiveRide)
        val accept = FakeNode(text = "ACCEPT", isClickable = true, rect = Bounds(560, 2150, 1020, 2300))
        val card = screen(
            FakeNode(text = "1.68 د.أ", viewId = "com.PetraRide_Captain:id/estimated_trip_price", rect = Bounds(60, 1300, 1020, 1380)),
            FakeNode(text = "3.95 دقيقة", viewId = "com.PetraRide_Captain:id/estimated_time_to_pick_up", rect = Bounds(60, 1400, 1020, 1480)),
            FakeNode(text = "عمان، الصويفية", viewId = "com.PetraRide_Captain:id/drop_off_location_title_label", rect = Bounds(60, 1600, 1020, 1680)),
            FakeNode(text = "رفض", viewId = "com.PetraRide_Captain:id/reject_button", isClickable = true, rect = Bounds(60, 2150, 500, 2300)),
            accept,
        )
        assertTrue("Petra's accept control", PetraScreenReader(p).read(card, 2400)?.acceptNode === accept)
        assertTrue("Your Share" in p.list("jeeny.earn_words"))
        assertTrue(SplitFare.isEarning("your share 12", p.words("jeeny.earn_words")))
        assertEquals("the built-in words are untouched", PostAcceptVerifier.STILL_OFFER, EnginePolicy.DEFAULT.words("verify.still_offer"))
    }

    /** E20: the map is opened in the app whose offer was accepted, never by a like-named control of the other ride app. */
    @Test fun e20_directions_are_searched_in_the_accepted_app_only() {
        assertTrue(DirectionsButton.searches(RideApp.JEENY, RideApp.JEENY))
        assertFalse(DirectionsButton.searches(RideApp.PETRA, RideApp.JEENY))
        assertFalse(DirectionsButton.searches(null, RideApp.JEENY))
        assertTrue("an accept whose app is unknown keeps the search", DirectionsButton.searches(RideApp.BOLT, null))
        val open = body(host, "internal fun openDirections")
        assertTrue("val mine = DirectionsButton.searches(app, accepted)" in open)
        assertTrue("root == null || app == null || !mine) null else" in open)
        assertTrue("if (mine) root?.let { listener.onDirectionsMissing(" in open)
    }

    /** E21: a list the policy changed is built once; built at every screen node it cost the trip steps and the address check a map each. */
    @Test fun e21_a_policy_list_is_built_once() {
        val p = policy("""{"schema":4,"lists":{"jeeny.earn_words":{"add":["نصيبك"],"remove":["ستربح"]}}}""")
        assertTrue(p.list("jeeny.earn_words") === p.list("jeeny.earn_words"))
        assertTrue(p.words("jeeny.earn_words") === p.words("jeeny.earn_words"))
        assertEquals(SplitFare.EARNING - "ستربح" + "نصيبك", p.list("jeeny.earn_words"))
        assertEquals("another policy, another list", SplitFare.EARNING, p.copy(lists = emptyMap()).list("jeeny.earn_words"))
    }

    /** E22: turbo's condition rule is set from the administration (schema 9); no phone of schema 8 is ever sent it. */
    @Test fun e22_turbo_condition_rule_is_remote_schema_9() {
        fun parse(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":4,"body":$body}""") as JsonObject)
        assertTrue("built in, turbo waits for every condition", EnginePolicy.DEFAULT.decision.turboWaitsForEveryCondition)
        val p = parse("""{"schema":9,"decision":{"turbo_waits_for_every_condition":false}}""").getOrThrow()
        assertFalse(p.decision.turboWaitsForEveryCondition)
        assertTrue("the reference list, set remotely", turbo.copy(policy = p, paymentFilterMode = PaymentMode.CASH).instantTurbo)
        assertFalse(turbo.copy(paymentFilterMode = PaymentMode.CASH).instantTurbo)
        val old = (parse("""{"schema":8,"decision":{"turbo_waits_for_every_condition":false}}""").exceptionOrNull() as EnginePolicy.Invalid).errors
        assertTrue("schema_needs_9" in old)
        assertTrue("decision:turbo_waits_for_every_condition" in
            (parse("""{"schema":9,"decision":{"turbo_waits_for_every_condition":"no"}}""").exceptionOrNull() as EnginePolicy.Invalid).errors)
        assertTrue("schema 9 or later", EnginePolicy.SCHEMA >= 9)
    }
}
