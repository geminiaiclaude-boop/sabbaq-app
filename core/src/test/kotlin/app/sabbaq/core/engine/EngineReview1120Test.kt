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

/**
 * The engine layer of the whole-app review of 2026-11-20 (review/verified_engine.md): each test fails on the code
 * before its fix.
 */
class EngineReview1120Test {
    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""") as JsonObject).getOrThrow()

    private fun boltOffer(): FakeNode {
        val accept = FakeNode(text = "قبول", viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        return FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "21.84 ر.س", viewId = "ee.mtakso.driver:id/categoryPriceInfo", rect = row(1300)),
            FakeNode(text = "3 دقيقة", rect = row(1400)),
            FakeNode(text = "حي النرجس، الرياض", viewId = "ee.mtakso.driver:id/newOrderAddressText", rect = row(1500)),
            FakeNode(text = "مطار الملك خالد، الرياض", viewId = "ee.mtakso.driver:id/newOrderAddressText", rect = row(1600)),
            FakeNode(text = "4.7★", viewId = "ee.mtakso.driver:id/riderInfoText", rect = row(1700)),
            FakeNode(text = "x", rect = row(100)), FakeNode(text = "y", rect = row(200)), FakeNode(text = "z", rect = row(300)),
            accept,
        ))
    }

    // #16: a profile walk cut by the read's deadline could not see whether a block profile's screen is this one; Bolt
    // reads on with no deadline, so the old fallback tapped the very screen the block profile was published to stop.
    @Test fun e16_a_cut_profile_walk_never_taps_past_a_block_profile() {
        val p = policy("""{"schema":5,"profiles":[{"id":"bolt_stop","app":"bolt","mode":"block","when":[{"text":"قبول"}]}]}""")
        var t = 0L
        val clock = { t.also { t += 1000 } }
        var miss: Pair<String, String?>? = null
        val reports = ArrayList<String>()
        val ride = RideApps.read(RideApp.BOLT, boltOffer(), 2400, EngineConfig(policy = p), null, clock, hardDeadline = 500L,
            onMiss = { r, d -> miss = r to d }, onProfile = { id, what -> reports += "$id:$what" })
        assertNull("no tap on a frame a block profile may cover", ride)
        assertEquals("profile_incomplete" to "id=bolt_stop", miss)
        assertEquals(listOf("bolt_stop:cut:deadline"), reports)
        // The same walk finished: the block profile applies as before.
        val whole = RideApps.read(RideApp.BOLT, boltOffer(), 2400, EngineConfig(policy = p), null, { 0L }, hardDeadline = 500L)
        assertNull(whole)
    }

    @Test fun e16_a_cut_walk_without_a_block_profile_reads_built_in_and_says_so() {
        val p = policy("""{"schema":5,"profiles":[{"id":"bolt_try","app":"bolt","mode":"shadow","when":[{"text":"قبول"}],"accept":{"find":[{"text":"قبول"}]}}]}""")
        var t = 0L
        val reports = ArrayList<String>()
        val ride = RideApps.read(RideApp.BOLT, boltOffer(), 2400, EngineConfig(policy = p), null, { t.also { t += 1000 } }, hardDeadline = 500L,
            onProfile = { id, what -> reports += "$id:$what" })
        assertNotNull(ride?.acceptNode)
        assertEquals(listOf("bolt_try:cut:deadline"), reports)
    }

    @Test fun e16_the_idle_deadline_no_longer_cuts_a_profile_walk() {
        val p = policy("""{"schema":5,"profiles":[{"id":"bolt_stop","app":"bolt","mode":"block","when":[{"text":"قبول"}]}]}""")
        var miss: String? = null
        // Uptime already past the idle deadline, far from the hard one: the walk is judged whole and the block applies.
        RideApps.read(RideApp.BOLT, boltOffer(), 2400, EngineConfig(policy = p), null, { 1000L }, hardDeadline = 5000L, idleDeadline = 500L,
            onMiss = { r, _ -> miss = r })
        assertEquals("profile_block", miss)
    }

    // #25: every real touch panel lists «B: KEY=» (BTN_TOUCH); the old whole-block «key» test refused them all.
    private val realDevices = listOf(
        "I: Bus=0019 Vendor=0001 Product=0001 Version=0100", "N: Name=\"gpio-keys\"", "P: Phys=gpio-keys/input0",
        "H: Handlers=kbd event0", "B: PROP=0", "B: EV=3", "B: KEY=8000 100000 0 0 0", "",
        "I: Bus=0018 Vendor=0000 Product=0000 Version=0000", "N: Name=\"fts_ts\"", "P: Phys=", "S: Sysfs=/devices/virtual/input/input2",
        "U: Uniq=", "H: Handlers=event2", "B: PROP=2", "B: EV=b", "B: KEY=400 0 0 0", "B: ABS=6618000 0", "",
    ).joinToString("\n")

    @Test fun e25_a_real_touch_panel_block_is_the_touch_device() {
        assertEquals("/dev/input/event2", RootTap.touchDevice(realDevices))
        // A 64-bit kernel prints the same ABS bitmap as one word.
        assertEquals("/dev/input/event2", RootTap.touchDevice(realDevices.replace("B: ABS=6618000 0", "B: ABS=661800000000000")))
        // A panel without a touch word in its name is still the direct-input device with position axes.
        assertEquals("/dev/input/event2", RootTap.touchDevice(realDevices.replace("Name=\"fts_ts\"", "Name=\"hx83112\"")))
        // No multi-touch position axes: nothing a sendevent touch can be written on.
        assertNull(RootTap.touchDevice(realDevices.replace("B: ABS=6618000 0", "B: ABS=3")))
    }

    private val getevent = """
        add device 1: /dev/input/event2
          name:     "fts_ts"
          events:
            KEY (0001): BTN_TOUCH
            ABS (0003): ABS_MT_SLOT           : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_X     : value 0, min 0, max 10799, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_Y     : value 0, min 0, max 23999, fuzz 0, flat 0, resolution 0
    """.trimIndent()

    @Test fun e25_the_touch_is_written_in_the_panels_units_and_orientation() {
        val panel = RootTap.panel(getevent, 1080, 2400, 0)!!
        assertEquals(5400 to 12000, panel.map(540, 1200))
        val numeric = getevent.replace("ABS_MT_POSITION_X    ", "0035").replace("ABS_MT_POSITION_Y    ", "0036")
        assertEquals(panel, RootTap.panel(numeric, 1080, 2400, 0))
        // Landscape (Surface.ROTATION_90) on a panel counting in pixels: display (100, 50) is raw (1029, 100).
        val upright = RootTap.Panel(0, 1079, 0, 2399, 2400, 1080, 1)
        assertEquals(1029 to 100, upright.map(100, 50))
        assertEquals(50 to 2299, RootTap.Panel(0, 1079, 0, 2399, 2400, 1080, 3).map(100, 50))
        assertEquals(979 to 2349, RootTap.Panel(0, 1079, 0, 2399, 1080, 2400, 2).map(100, 50))
        val c = RootTap.commands("/dev/input/event2", 500, 1800, 200, 120, false, panel, uniform = { 0.5 }, randomInt = { a, _ -> a })
        val x = c[1].substringAfterLast(' ').toInt()
        val y = c[2].substringAfterLast(' ').toInt()
        assertTrue("x $x in panel units", x in 4000..6000)
        assertTrue("y $y in panel units", y in 17400..18600)
        assertNull("no axes, no root touch", RootTap.panel("add device 1: /dev/input/event2", 1080, 2400, 0))
    }
    // #4: the map's bare «17 mins», the fare and the accept button sit shallower than the card's «يبعد 5 دقائق»; the walk
    // ended before the anchored pickup time could replace the trip label.
    @Test fun e04_the_cards_pickup_time_wins_over_a_shallower_map_label() {
        val accept = FakeNode(className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(60, 2200, 1020, 2320),
            children = listOf(FakeNode(text = "قبول العرض", rect = Bounds(300, 2230, 780, 2290))))
        val details = FakeNode(className = "android.widget.LinearLayout", rect = Bounds(0, 1200, 1080, 1700), children = listOf(
            FakeNode(text = "يبعُد 5 دقائق", rect = row(1300))))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "17 mins", rect = row(300)),
            FakeNode(text = "25.50 ⃁", rect = row(1100)),
            accept,
            details,
        ))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!
        assertEquals(5, ride.minutes)
    }
    // #27: the vowel-less skeleton made «Mahmoud» and «Muhammad» one name and the guess a firm point that rejects.
    @Test fun e27_a_skeleton_guess_is_no_firm_point_but_a_respelling_is() {
        val index = app.sabbaq.core.engine.zones.PoiIndex.parse(
            """{"muhammad bin x mosque":{"lat":24.957,"lng":46.698},"abdul rahman bin owf st":{"lat":24.77,"lng":46.76}}""")!!
        assertEquals("fuzzy", index.resolve("Mahmoud Bin X Mosque", 24.75, 46.70, 60.0).matchType)
        assertEquals("exact", index.resolve("Abdul Rahman Ibn Awf Rd", 24.75, 46.70, 60.0).matchType)
        assertEquals("exact", index.resolve("Abdulrahman Bin Owf", 24.75, 46.70, 60.0).matchType)
        val olaya = """[{"name":"olaya","active":true,"points":[[24.68,46.67],[24.68,46.69],[24.70,46.69],[24.70,46.67]]}]"""
        val include = EngineConfig(destZonesEnabled = true, destZonesJson = olaya, priceEnabled = false, timeEnabled = false)
        val env = object : app.sabbaq.core.engine.zones.ZoneEnvironment {
            override fun driverLocation() = doubleArrayOf(24.75, 46.70)
            override fun poiIndex() = index
            override fun requestGeocode(text: String) {}
            override fun nowMs() = 1_000_000L
        }
        val offer = ParsedRide(price = 20.0, minutes = 4, destination = "Mahmoud Bin X Mosque", addressAmbiguous = false)
        assertNull("a guessed place outside the zone is unknown, not outside", app.sabbaq.core.engine.zones.ZoneEngine(env)
            .evaluate(offer, include, true, null).rejectReason)
    }
    // #31: «أحمد 5» left verbatim, and a rating one level deeper than its name (Row(Icon, Text)) left the name verbatim.
    @Test fun e31_a_rider_name_before_a_whole_rating_or_a_deeper_one_is_masked() {
        assertEquals("اااا 5", ScreenSampler.verbatim("أحمد 5"))
        assertEquals("aaaa 4", ScreenSampler.verbatim("Omar 4"))
        assertEquals("the pickup time stays", "يبعد 5", ScreenSampler.verbatim("يبعد 5"))
        // Audit M-10: a white star, and a trip count after the rating, still mask the name before it.
        assertEquals("aaaaa 4.9 ☆", ScreenSampler.verbatim("Ahmed 4.9 ☆"))
        assertEquals("اااا 4.9 ★ (120)", ScreenSampler.verbatim("أحمد 4.9 ★ (120)"))
        assertEquals("اااا 4.9 (45 رحلة)", ScreenSampler.verbatim("أحمد 4.9 (45 رحلة)"))
        assertEquals("a numbered place stays", "بوابة 3", ScreenSampler.verbatim("بوابة 3"))
        val rating = FakeNode(className = "android.view.View", rect = Bounds(620, 1000, 1000, 1060), children = listOf(
            FakeNode(className = "android.widget.ImageView", rect = Bounds(620, 1000, 660, 1060)),
            FakeNode(text = "4.92", rect = Bounds(670, 1000, 760, 1060))))
        val row = FakeNode(className = "android.view.View", rect = Bounds(0, 1000, 1080, 1060), children = listOf(
            FakeNode(text = "محمد سالم", rect = Bounds(60, 1000, 600, 1060)), rating))
        val root = FakeNode(className = "android.view.View", rect = Bounds(0, 0, 1080, 2400), children = listOf(row,
            FakeNode(text = "شارع ابن عوف", rect = Bounds(60, 1100, 1020, 1160))))
        val texts = ScreenSampler.capture(root, emptySet(), verbatim = true).nodes.mapNotNull { it.text }
        assertTrue(texts.toString(), "محمد سالم" !in texts && "اااا اااا" in texts && "شارع ابن عوف" in texts)
    }
    private fun jeenyCard() = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
        FakeNode("يبعُد 4 دقائق", rect = Bounds(210, 1146, 1080, 1281)),
        FakeNode("⃁ 15.57", rect = Bounds(236, 1559, 912, 1649)),
        FakeNode("Al Khalidiyah District - King Abdul Aziz Road, 8377", rect = Bounds(0, 1882, 936, 1955)),
        FakeNode("Al Bawadi - Near Quraysh, 3022", rect = Bounds(0, 2015, 936, 2088)),
        FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
            children = listOf(FakeNode("قبول العرض", rect = Bounds(401, 2167, 680, 2249)))),
    ))

    private fun host(h: app.sabbaq.core.engine.remote.AcceptHost, input: String): List<JsonObject> {
        val out = h.handle(Json.parseToJsonElement(input) as JsonObject)
        return (out["cmds"] as kotlinx.serialization.json.JsonArray).map { it as JsonObject }
    }

    private fun JsonObject.str(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content

    // #34: inside the package RideApps never learnt the policy's «apps.*_packages», so a moved ride app was «other_app».
    @Test fun e34_the_package_follows_a_ride_app_the_policy_moved() {
        val policyJson = """{"version":7,"body":{"schema":6,"lists":{"apps.jeeny_packages":{"add":["com.jeeny.captain"]}}}}"""
        try {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
            val code = app.sabbaq.core.engine.remote.EngineCode
            assertEquals("ok", code.configure(EngineConfigStore.encode(EngineConfig()), policyJson))
            assertEquals(RideApp.JEENY, RideApps.of("com.jeeny.captain", TargetApp.BOTH))
            assertEquals(listOf(RideApps.JEENY_PACKAGE, "com.jeeny.captain"), RideApps.packagesOf(RideApp.JEENY))
            val h = app.sabbaq.core.engine.remote.AcceptHost({ EngineConfig() }, { 1L })
            val read = host(h, """{"e":"event","t":1}""").first { it.str("c") == "read" }
            val (tree, _) = code.encodeTree(jeenyCard(), 600)
            val answer = host(h, buildString {
                append("""{"e":"read","id":"${read.str("id")}","pkg":"com.jeeny.captain","tree":""")
                append(kotlinx.serialization.json.JsonPrimitive(tree).toString()); append("}")
            })
            assertTrue(answer.toString(), answer.none { it.str("reason") == "other_app" || it.str("reason") == "root_unavailable" })
            assertTrue(answer.toString(), answer.any { it.str("kind") == "offer" })
        } finally {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
        }
    }
    // #26: «gesture» ended the ladder wherever the policy listed it; the package's ladder went on after a refused one.
    @Test fun e26_a_refused_gesture_goes_on_in_the_policys_order() {
        val node = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        val out = TapLadder.run(node, null, listOf("gesture", "semantic"), click = { TapLadder.Answer.YES }, parentOk = { true },
            gesture = { _, _, _, _ -> false })
        assertEquals("semantic", out.method)
        val refused = TapLadder.run(node, null, listOf("semantic", "gesture"), click = { TapLadder.Answer.NO }, parentOk = { true },
            gesture = { _, _, _, _ -> false }, refresh = { TapLadder.Answer.YES })
        assertEquals("the default order ends as before", "not_dispatched:gesture_refused", refused.method)
    }

    // #35: after the smart delay the package tapped the node of the read taken before it, whatever the screen showed then.
    @Test fun e35_after_the_smart_delay_the_package_reads_again_and_leaves_another_offer() {
        val cfg = EngineConfig(smartDelayEnabled = true, smartDelayMinMs = 2000, smartDelayMaxMs = 2000)
        val h = app.sabbaq.core.engine.remote.AcceptHost({ cfg }, { 600_000L })
        val code = app.sabbaq.core.engine.remote.EngineCode
        fun readAnswer(id: String?, root: FakeNode) = buildString {
            append("""{"e":"read","id":"$id","pkg":"${RideApps.JEENY_PACKAGE}","tree":""")
            append(kotlinx.serialization.json.JsonPrimitive(code.encodeTree(root, 600).first).toString()); append("}")
        }
        val started = host(h, """{"e":"event","t":1}""")
        val first = started.firstOrNull { it.str("c") == "read" } ?: error("no read: $started")
        val decided = host(h, readAnswer(first.str("id"), jeenyCard()))
        assertTrue(decided.toString(), decided.none { it.str("c") == "tap" })
        val delay = decided.firstOrNull { it.str("c") == "timer" && it.str("id").orEmpty().startsWith("delay") } ?: error("no delay timer: $decided")
        val afterDelay = host(h, """{"e":"timer","id":"${delay.str("id")}"}""")
        assertTrue("no tap on the read from before the delay: $afterDelay", afterDelay.none { it.str("c") == "tap" })
        val again = afterDelay.firstOrNull { it.str("c") == "read" } ?: error("no read after the delay: $afterDelay")
        val other = jeenyCard().let { card ->
            FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
                FakeNode("يبعُد 9 دقائق", rect = Bounds(210, 1146, 1080, 1281)), FakeNode("⃁ 31.20", rect = Bounds(236, 1559, 912, 1649))) + card.kids.drop(2))
        }
        val changed = host(h, readAnswer(again.str("id"), other))
        assertTrue(changed.toString(), changed.none { it.str("c") == "tap" })
        assertTrue(changed.toString(), changed.any { it.str("kind") == "tap" && it.str("method") == "not_dispatched:changed" })
    }
    // #1: a zone stage that throws still accepts (owner: a damaged list accepts) but no longer passes for a clean pass.
    @Test fun e01_a_broken_zone_stage_accepts_and_says_so() {
        val airport = """[{"name":"airport","active":true,"points":[[24.94,46.69],[24.94,46.73],[24.97,46.73],[24.97,46.69]]}]"""
        val cfg = EngineConfig(destExcludeZonesEnabled = true, destExcludeZonesJson = airport, priceEnabled = false, timeEnabled = false)
        val broken = app.sabbaq.core.engine.zones.ZoneEngine(object : app.sabbaq.core.engine.zones.ZoneEnvironment {
            override fun driverLocation(): DoubleArray? = throw IllegalStateException("location service died")
            override fun poiIndex(): app.sabbaq.core.engine.zones.PoiIndex? = throw IllegalStateException("cache died")
            override fun requestGeocode(text: String) {}
            override fun nowMs() = 1_000_000L
        })
        val ride = ParsedRide(price = 20.0, minutes = 4, destination = "King Khalid Airport", addressAmbiguous = false,
            acceptNode = FakeNode(text = "قبول", isClickable = true))
        val d = DecisionEngine.decide(ride, cfg, false, broken)
        assertTrue(d.accept)
        assertEquals("zone_stage_error:illegalstateexception", d.diagnostic)
    }
    // #7: one value an older core does not know (a newer build's enum value) failed the whole settings object.
    @Test fun e07_an_unknown_enum_value_keeps_the_rest_of_the_settings() {
        val c = EngineConfigStore.decode("""{"paymentFilterMode":"WALLET","priceEnabled":true,"minPrice":20,"targetApp":"UBER"}""")!!
        assertTrue(c.priceEnabled)
        assertEquals(20.0, c.minPrice, 0.0)
        assertEquals(PaymentMode.ALL, c.paymentFilterMode)
        assertEquals(TargetApp.JEENY, c.targetApp)
        assertNull("still no settings from a text that is not an object", EngineConfigStore.decode("[1]"))
    }
    // #8, #30: applyTo replaced the accept ids, so the shadow check (one word applied on the effective config) lost the
    // fleet-approved ids the live reader uses.
    @Test fun e08_e30_a_lexicon_applied_again_keeps_the_accept_ids() {
        val base = EngineConfig(acceptViewIdsExtra = "x_btn")
        assertEquals("x_btn", app.sabbaq.core.SharedLexicon(version = 2).applyTo(base).acceptViewIdsExtra)
        assertEquals("x_btn,ride_btn", app.sabbaq.core.SharedLexicon(version = 2, acceptIds = listOf("ride_btn", "X_BTN", "bad id")).applyTo(base).acceptViewIdsExtra)
        val seen = ArrayList<String>()
        ShadowCheck.find(EngineConfig(acceptViewIdsExtra = "ride_btn"), app.sabbaq.core.SharedLexicon(version = 5, time = listOf("دقايق")), "no_minutes") { cfg ->
            seen += cfg.acceptViewIdsExtra; null
        }
        assertEquals(listOf("ride_btn"), seen)
    }
    // #10: a pack stored while the clock was ahead had a negative age and never reached the monthly refresh.
    @Test fun e10_a_pack_stored_in_the_future_is_refreshed() {
        val pack = app.sabbaq.core.maps.MapPack("riyadh", "الرياض", "Riyadh", listOf(46.0, 24.0, 47.0, 25.0), "riyadh.pmtiles", 10, "a".repeat(64))
        val now = 1_800_000_000_000L
        assertTrue(app.sabbaq.core.maps.MapPacks.needsDownload(pack, "b".repeat(64), now + 86_400_000L, now))
        org.junit.Assert.assertFalse("the same build is kept", app.sabbaq.core.maps.MapPacks.needsDownload(pack, "a".repeat(64), now + 86_400_000L, now))
    }
    // #11: a driver the server refused, who then lost the network, was told «offline» instead of the licence reason.
    @Test fun e11_a_server_refusal_outranks_offline() {
        fun health(revoked: Boolean) = app.sabbaq.core.DeviceHealth(accessibilityEnabled = true, serviceConnected = true, monitoringActive = true,
            disclosureAccepted = true, signedIn = true, licenseValid = false, targetInstalled = true, batteryUnrestricted = true,
            backgroundRestricted = false, notificationsEnabled = true, powerSaveMode = false, networkAvailable = false, licenseRevoked = revoked)
        assertEquals("license_invalid", health(true).primaryIssue())
        assertEquals("an unrenewed lease offline is still the network", "offline", health(false).primaryIssue())
    }
    // #12, #23: the parser repeated every default as a literal (a second source), and an unknown key read as 0 ms.
    @Test fun e12_e23_timing_defaults_have_one_source() {
        val none = EnginePolicy.parse(Json.parseToJsonElement("""{"version":1,"body":{"timing":{}}}""") as JsonObject).getOrThrow()
        assertEquals(EnginePolicy.Timing(), none.timing)
        val t = EnginePolicy.Timing()
        // Every key's field: AdminEngine.timingValue's test (admin, audit 23 A-15).
        assertEquals(listOf(50L, 150L, 400L), t.rereadDelaysMs)
    }
    // #13: the package runs on the interpreter's wall clock; a clock stepped back 40 minutes held turbo's blind tap
    // for 40 minutes. On the steady clock the hold lasts its own 2.5 s.
    @Test fun e13_a_clock_stepped_back_holds_nothing_for_the_jump() {
        var raw = 1_800_000_000_000L
        val clock = SteadyClock { raw }
        val flow = OfferFlow({ clock.now() })
        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200, priceEnabled = false, timeEnabled = false)
        val blind = flow.onTurboSignal(turbo, clock.now())!!
        assertTrue(flow.onNotDispatched(blind, holdMs = 2_500))
        raw -= 40 * 60_000L
        assertNull("still held right after the jump", flow.onTurboSignal(turbo, clock.now()))
        raw += 2_600
        assertNotNull("free after the hold itself", flow.onTurboSignal(turbo, clock.now()))
        assertEquals("a time from the same wall clock maps onto it", clock.now(), clock.map(raw))
    }
    // #14: a still-pending tap replaced by a tap on another offer was reported «disappeared», and a turbo tap kept the
    // identity of the tap before it, so its own card read afterwards counted as a new offer.
    @Test fun e14_the_pending_tap_outcome_names_the_new_offer() {
        var now = 100_000L
        val flow = OfferFlow({ now })
        val outcomes = ArrayList<PendingOutcome>()
        val accept = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        fun offer(price: Double) = ParsedRide(price = price, minutes = 4, acceptNode = accept, addressAmbiguous = true, clickX = 540, clickY = 2200)
        assertTrue(flow.onFrame(offer(25.0), EngineConfig(), false, true, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it } is FlowAction.Tap)
        now += 3_000
        val second = flow.onFrame(offer(40.0), EngineConfig(), false, true, 5, now, { PostAcceptOutcome.Inconclusive }) { outcomes += it }
        assertTrue(second is FlowAction.Tap)
        assertTrue(outcomes.toString(), outcomes.single() is PendingOutcome.NewOfferAppeared)

        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200, priceEnabled = false, timeEnabled = false)
        val flow2 = OfferFlow({ now })
        val got = ArrayList<PendingOutcome>()
        assertTrue(flow2.onFrame(offer(25.0), turbo, true, true, 5, now, { PostAcceptOutcome.Confirmed(null) }) { got += it } is FlowAction.Tap)
        now += 1_000
        flow2.onFrame(ParsedRide(isActiveRide = true), turbo, true, true, 5, now, { PostAcceptOutcome.Confirmed(null) }) { got += it }
        now += 10_000
        val blind = flow2.onTurboSignal(turbo, now)!!
        now += 400
        // The card the blind tap touched, read with the root still showing the offer: it is that tap's card.
        flow2.onFrame(offer(30.0), turbo, true, true, 5, now, { PostAcceptOutcome.StillOffer }) { got += it }
        assertTrue(got.toString(), got.none { it is PendingOutcome.NewOfferAppeared && it.pending === blind })
    }
    // Audit H-5 (2026-11-24): an offer sheet over a trip, its button's word not known yet, is still the offer.
    @Test fun audit_h5_the_named_sheet_over_a_trip_is_read_to_its_button() {
        val sheet = FakeNode(description = JeenyScreenReader.OFFER_SCREEN, rect = Bounds(0, 1100, 1080, 2400), children = listOf(
            FakeNode(text = "⃁ 25.50", rect = Bounds(236, 1559, 912, 1649)),
            FakeNode(text = "يبعد 4 دقائق", rect = Bounds(210, 1146, 1080, 1281)),
            FakeNode(description = JeenyScreenReader.OFFER_ACCEPT, isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
                children = listOf(FakeNode(text = "Grab it", rect = Bounds(401, 2167, 680, 2249)))),
        ))
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(FakeNode(text = "إنهاء المشوار", rect = Bounds(0, 100, 1080, 200)), sheet))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        assertNotNull("the offer, not the trip under it", ride?.acceptNode)
        assertFalse(ride!!.isActiveRide)
        assertEquals(25.50, ride.price!!, 1e-9)
    }

    // Audit M-1 (2026-11-24): the core's patterns build in the remote engine's JavaScript too: no inline flag, no «\b».
    @Test fun audit_m1_no_pattern_the_javascript_engine_refuses() {
        val src = repoFile("core/src/main/kotlin").walk().filter { it.extension == "kt" }
        val bad = src.flatMap { f -> f.readLines().mapIndexedNotNull { i, l ->
            if (("Regex(\"(?i)" in l) || (l.contains("Regex(") && "\\\\b" in l && "RootTap" !in f.name)) "${f.name}:${i + 1}" else null } }.toList()
        assertTrue(bad.toString(), bad.isEmpty())
    }

    // Audit M-3 (2026-11-24): the currency as a word is a currency, never inside a word, and a rating is no fare.
    @Test fun audit_m3_fares_read_right() {
        assertEquals(25.50, JeenyLexicon.priceAmount("يبعد 4 دقائق • 25.50 ريال")!!, 1e-9)
        assertEquals(25.50, JeenyLexicon.priceAmount("4 mins • 25.50 sar")!!, 1e-9)
        assertEquals(25.50, JeenyLexicon.priceAmount("SAR 25.50")!!, 1e-9)
        assertNull("«Ansar» holds no currency", JeenyLexicon.priceAmount("Al Ansar 12"))
        assertNull(JeenyLexicon.priceAmount("ANSAR 12"))
        var top = 1200
        fun line(t: String) = FakeNode(text = t, rect = Bounds(60, top, 1020, top + 60).also { top += 80 })
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق"), line("ر.س"), line("4.95 ★"),
            line("حي النرجس"), line("حي الملقا"), line("25"), FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2136, 1020, 2280))))
        assertEquals("the fare, not the rating", 25.0, JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)!!.price!!, 1e-9)
    }

    // Audit M-8: an include switch that checks nothing (no words, or exclude mode) turns no fast path off.
    @Test fun audit_m8_a_wordless_include_switch_is_no_condition() {
        val turbo = EngineConfig(turboModeEnabled = true, clickX = 540, clickY = 2200)
        assertTrue(turbo.copy(destCheckEnabled = true, destKeywords = "").instantTurbo)
        assertFalse(turbo.copy(destCheckEnabled = true, destKeywords = "").needsFullTree)
        assertFalse(turbo.copy(destCheckEnabled = true, destKeywords = "مطار").instantTurbo)
        assertTrue(EngineConfig(destCheckEnabled = true, destKeywords = "مطار").needsFullTree)
    }

    // Audit N-2: «online» inside an address, or the status line under the offer sheet, never drops the offer.
    @Test fun audit_n2_online_is_a_whole_word_and_never_beats_the_offer() {
        var top = 1200
        fun line(t: String) = FakeNode(text = t, rect = Bounds(60, top, 1020, top + 60).also { top += 80 })
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("يبعد 4 دقائق"), line("⃁ 25.50"),
            line("حي النرجس"), line("Online Store, Al Malqa"), FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2136, 1020, 2280))))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        assertNotNull("an address with «Online» is no online screen", ride?.acceptNode)
        val status = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(line("أنت متصل"), line("بانتظار الطلبات")))
        assertNull("the online home screen is still no offer", JeenyScreenReader(EngineConfig()) { 0L }.read(status, 2400)?.acceptNode)
    }

    // Audit N-5: a direction mark around «قبول» still shows the offer; the rider's chat is a trip.
    @Test fun audit_n5_after_tap_texts_are_folded_and_the_chat_is_a_trip() {
        fun screen(vararg t: String) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = t.mapIndexed { i, s ->
            FakeNode(text = s, rect = Bounds(60, 1000 + i * 100, 1020, 1080 + i * 100)) })
        assertEquals(PostAcceptOutcome.StillOffer, PostAcceptVerifier.verify(screen("\u200Fقبول", "نقطة الانطلاق")))
        val chat = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(description = JeenyScreenReader.CHAT_SCREEN, rect = Bounds(0, 0, 1080, 2400)),
            FakeNode(text = "قبول", rect = Bounds(60, 1000, 1020, 1080))))
        assertTrue(PostAcceptVerifier.verify(chat) is PostAcceptOutcome.Confirmed)
    }

    // Audit N-9: a pause that waited for both still measures the fare's arrival.
    @Test fun audit_n9_both_parts_of_a_pause_are_measured() {
        val w = WaitLog().hold(120L, 250L).arrived(ParsedRide(price = 20.0, destination = "X"), 300L)
        assertEquals(300L, w.priceArrivedMs)
        assertEquals(300L, w.destinationArrivedMs)
        assertEquals("the time is counted once", 0L, w.priceMs)
    }

    // Audit H-2/H-3/H-4 (2026-11-24).
    @Test fun audit_h2_an_off_screen_button_is_tapped_again_at_once() {
        val pending = PendingRide(price = 20.0, minutes = 4, destination = null, identity = 1, detectedAtMs = 0, clickedAtMs = 0, delayMs = 0, tapX = 0, tapY = 0)
        assertEquals(PostClickRetry.AfterTap.RETRY_NOW, PostClickRetry.afterTap(TapLadder.OFF_SCREEN, pending, hadNode = true, clickHeld = false, retries = true))
    }

    @Test fun audit_h3_h4_bolt_ratings_and_minutes_are_read_whole() {
        fun star(t: String) = BoltScreenReader.STAR.groupNotBlank(t, 1, 2)
        assertEquals("4.95", star("4.95 ★"))
        assertEquals("4.82", star("4.82★"))
        assertEquals("4.9", star("★ 4.9"))
        assertEquals("5", star("5 ★"))
        assertEquals("4.95", BoltScreenReader.LONE_RATING.group("4.95", 1))
        assertNull("an address with «Mina» holds no minutes", BoltScreenReader.MINUTES.group("20 Mina Street", 1))
        assertEquals("7", BoltScreenReader.MINUTES.group("7 min", 1))
        assertEquals("12", BoltScreenReader.MINUTES.group("12 mins away", 1))
        assertEquals("5", BoltScreenReader.MINUTES.group("5 دقائق", 1))
    }

    // #17: Bolt and Petra gave no detail with a miss, so a half-drawn card was never read again on the timer schedule.
    @Test fun e17_a_half_drawn_bolt_or_petra_card_is_read_again() {
        val accept = FakeNode(text = "قبول", viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        var miss: Pair<String, String?>? = null
        RideApps.read(RideApp.BOLT, FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(accept)), 2400, EngineConfig(), null, { 0L },
            onMiss = { r, d -> miss = r to d })
        assertEquals("no_data" to "p=0,m=0,a=1", miss)
        assertTrue(PartialFrame.worthRereading(miss!!.first, miss!!.second))
        val noButton = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "21.84 ر.س", viewId = "ee.mtakso.driver:id/categoryPriceInfo", rect = row(1300)),
            FakeNode(text = "3 دقيقة", rect = row(1400))))
        RideApps.read(RideApp.BOLT, noButton, 2400, EngineConfig(), null, { 0L }, onMiss = { r, d -> miss = r to d })
        assertEquals("no_accept" to "p=1,m=1,a=0", miss)
        assertTrue(PartialFrame.worthRereading(miss!!.first, miss!!.second))
        val petra = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "قبول", viewId = "com.PetraRide_Captain:id/accept_button", isClickable = true, rect = Bounds(560, 2150, 1020, 2300))))
        RideApps.read(RideApp.PETRA, petra, 2400, EngineConfig(), null, { 0L }, onMiss = { r, d -> miss = r to d })
        assertEquals("no_data" to "p=0,m=0,a=1", miss)
        assertTrue(PartialFrame.worthRereading(miss!!.first, miss!!.second))
    }
    // #18: «أضف بطاقة» beside «نقدًا» made the offer a card one, rejected under «cash only» on a word that proves nothing.
    @Test fun e18_cash_and_card_words_together_are_unknown() {
        val cash = EngineConfig(paymentFilterMode = PaymentMode.CASH, priceEnabled = false, timeEnabled = false)
        val bolt = boltOffer().let { root -> FakeNode(rect = Bounds(0, 0, 1080, 2400), children = root.kids + listOf(
            FakeNode(text = "نقدًا", rect = row(1750)), FakeNode(text = "أضف بطاقة", rect = row(1850)))) }
        val boltRide = BoltScreenReader(cash).read(bolt, 2400)!!
        assertEquals(Payment.UNKNOWN, boltRide.payment)
        assertTrue(DecisionEngine.decide(boltRide, cash, true).accept)
        val jeeny = jeenyCard().let { root -> FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode("نقدًا", rect = Bounds(0, 1700, 500, 1760)), FakeNode("أضف بطاقة", rect = Bounds(0, 1780, 500, 1840))) + root.kids) }
        val jeenyRide = JeenyScreenReader(cash) { 0L }.read(jeeny, 2400)!!
        assertEquals(Payment.UNKNOWN, jeenyRide.payment)
        assertTrue(DecisionEngine.decide(jeenyRide, cash).accept)
    }
    // Production 2026-11-24: Jeeny 24.1 describes its offer card «ride_offer_card_earnings»; in the published builds
    // (before 1ef9154 read element names as names only) «card» inside it made every offer a card payment, and a cash-only
    // driver's offers were all refused (93 «payment_not_cash» in 30 days, 2 drivers). Kept two ways now: an element name
    // is no text, and a Latin payment word counts only as a word of its own (the Rx checks below fail on anyOf).
    @Test fun a_view_name_holding_card_is_no_card_payment() {
        val cash = EngineConfig(paymentFilterMode = PaymentMode.CASH, priceEnabled = false, timeEnabled = false)
        val jeeny = jeenyCard().let { root -> FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400),
            children = listOf(FakeNode(description = "ride_offer_card_earnings", rect = Bounds(0, 1500, 1080, 1700))) + root.kids) }
        val ride = JeenyScreenReader(cash) { 0L }.read(jeeny, 2400)!!
        assertEquals(Payment.UNKNOWN, ride.payment)
        assertTrue(DecisionEngine.decide(ride, cash).accept)
        // A real payment word is still read, in English as a word and in Arabic with its prefixes.
        for (word in listOf("Card", "Pay by card", "بالبطاقة")) {
            val withCard = jeenyCard().let { root -> FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400),
                children = listOf(FakeNode(word, rect = Bounds(0, 1700, 500, 1760))) + root.kids) }
            assertEquals(word, Payment.CARD, JeenyScreenReader(cash) { 0L }.read(withCard, 2400)!!.payment)
        }
        val rx = JeenyLexicon.paymentWords(listOf("card", "cash", "نقد"))
        assertTrue(rx.found("cash") && rx.found("card, visa") && rx.found("نقدًا"))
        assertFalse(rx.found("ride_offer_card_earnings") || rx.found("discard") || rx.found("cashback_banner"))
    }
    // #19: Bolt's gaps were raw pixels measured on a 2400-px screen; the same card drawn 1.6× larger lost its split fare.
    @Test fun e19_a_denser_screen_reads_the_same_split_fare() {
        fun card(s: Double): FakeNode {
            fun b(l: Int, t: Int, r: Int, bt: Int) = Bounds((l * s).toInt(), (t * s).toInt(), (r * s).toInt(), (bt * s).toInt())
            return FakeNode(rect = b(0, 0, 1080, 2400), children = listOf(
                FakeNode(text = "ر.س", rect = b(600, 1300, 700, 1340)),
                FakeNode(text = "21.84", rect = b(300, 1337, 560, 1377)),
                FakeNode(text = "3 دقيقة", rect = b(40, 1500, 1040, 1590)),
                FakeNode(text = "قبول", viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = b(60, 2150, 1020, 2300)),
            ))
        }
        val base = BoltScreenReader(EngineConfig()).read(card(1.0), 2400)!!
        assertEquals(21.84, base.price!!, 1e-9)
        val dense = BoltScreenReader(EngineConfig()).read(card(1.6), 3840)!!
        assertEquals(21.84, dense.price!!, 1e-9)
        assertEquals(base.minutes, dense.minutes)
    }
    // #21: a live profile's after-accept step walked up to 2000 nodes, past the reader's own cap.
    @Test fun e21_a_follow_up_step_walks_no_more_than_a_read() {
        val filler = (0 until 2600).map { FakeNode(text = "n$it", rect = row(100)) }
        val marker = FakeNode(text = "تأكيد", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = filler.take(2500) + marker + filler.drop(2500))
        val step = ScreenProfile.Step(find = listOf(ScreenProfile.Selector(text = "تأكيد")))
        assertNull(ScreenProfiles.followUp(step, root, 2400, TapRules()))
        val near = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(marker.let { FakeNode(text = "تأكيد", isClickable = true, rect = Bounds(60, 2150, 1020, 2300)) }) + filler.take(10).map { FakeNode(text = it.text, rect = row(100)) })
        assertNotNull(ScreenProfiles.followUp(step, near, 2400, TapRules()))
    }
    // #22: the confirmation walked 400 nodes while a read of a tall screen walks 600: trip words past node 400 were missed.
    @Test fun e22_trip_words_on_a_tall_screen_confirm() {
        val filler = (0 until 450).map { FakeNode(text = "x$it", rect = row(100)) }
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2800), children = filler + FakeNode(text = "إنهاء المشوار", rect = row(2600)))
        assertTrue(PostAcceptVerifier.verify(root) is PostAcceptOutcome.Confirmed)
    }
    // #28: the diagnosis placed the destination by the cache alone, so a Plus Code the engine reads was «unplaced».
    @Test fun e28_the_diagnosis_places_a_destination_where_the_engine_does() {
        val zurich = """[{"name":"zurich","active":true,"points":[[47.30,8.40],[47.30,8.60],[47.45,8.60],[47.45,8.40]]}]"""
        val cfg = EngineConfig(destExcludeZonesEnabled = true, destExcludeZonesJson = zurich, priceEnabled = false, timeEnabled = false)
        val report = app.sabbaq.core.engine.zones.ZoneDiagnosis.diagnose(cfg, "8FVC9G8F+6X", null, null, null)
        assertEquals(app.sabbaq.core.engine.zones.ZoneDiagnosis.Where.INSIDE_EXCLUDE, report.where)
        assertEquals("zurich", report.zoneName)
    }
    // Gemini 279 #228: a ready place rejected by its name was «unplaced» in the diagnosis.
    @Test fun g228_the_diagnosis_reads_a_ready_place_by_its_name() {
        val ready = """[{"name":"airport","active":true,"aliases":["مطار الملك خالد"],"points":[[24.90,46.65],[24.90,46.75],[25.00,46.75],[25.00,46.65]]}]"""
        val cfg = EngineConfig(governmentZonesEnabled = true, globalDestExcludeZonesJson = ready, priceEnabled = false, timeEnabled = false)
        val report = app.sabbaq.core.engine.zones.ZoneDiagnosis.diagnose(cfg, "مطار الملك خالد الدولي", null, null, null)
        assertEquals(app.sabbaq.core.engine.zones.ZoneDiagnosis.Where.INSIDE_EXCLUDE, report.where)
        assertEquals("dest_global_excluded_zone", report.engineReject)
    }
    // #32: a sample kept 150 nodes of a screen the reader walked up to 600 of, and said nothing of the cut.
    @Test fun e32_a_sample_can_hold_what_the_reader_saw_and_says_when_it_is_cut() {
        val nodes = (0 until 300).map { FakeNode(text = if (it == 200) "قبول العرض" else "t$it", rect = row(100)) }
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = nodes)
        val small = ScreenSampler.capture(root, emptySet(), verbatim = true)
        assertTrue(small.capped)
        assertTrue(small.nodes.none { it.text == "قبول العرض" })
        val whole = ScreenSampler.capture(root, emptySet(), verbatim = true, maxNodes = JeenyScreenReader.nodeCap(2400))
        assertTrue(whole.nodes.any { it.text == "قبول العرض" })
        org.junit.Assert.assertFalse(whole.capped)
    }
    // #33: a reader correction between frames of one card (fare 25 → 25.50) opened a second offer, counted «seen» twice.
    @Test fun e33_a_corrected_frame_of_one_card_is_one_offer() {
        val ledger = OfferLedger()
        fun ride(price: Double, minutes: Int, dest: String?) = ParsedRide(price = price, minutes = minutes, destination = dest,
            addressAmbiguous = dest == null, provider = "jeeny")
        assertTrue(ledger.seen(ride(25.0, 5, "X"), 1_000L) {})
        org.junit.Assert.assertFalse(ledger.seen(ride(25.5, 5, "X"), 1_200L) {})
        org.junit.Assert.assertFalse(ledger.seen(ride(25.5, 6, "X"), 1_300L) {})
        assertEquals(1, ledger.open())
        assertTrue("another fare is another offer", ledger.seen(ride(31.0, 6, "X"), 1_400L) {})
        assertTrue("no destination on both: exact fields only", ledger.seen(ride(25.5, 7, null), 1_500L) {})
    }
    // Audit N-3: a card drawn in stages is one offer; another offer with the same minutes a while later is another.
    @Test fun audit_n3_a_partial_reading_merges_only_while_the_card_is_drawn() {
        val ledger = OfferLedger()
        assertTrue(ledger.seen(ParsedRide(minutes = 4, provider = "jeeny"), 1_000L) {})
        org.junit.Assert.assertFalse("the fare drawn a moment later", ledger.seen(ParsedRide(price = 25.0, minutes = 4, provider = "jeeny"), 1_400L) {})
        val other = OfferLedger()
        assertTrue(other.seen(ParsedRide(minutes = 4, provider = "jeeny"), 1_000L) {})
        assertTrue("half a minute later: another offer", other.seen(ParsedRide(price = 25.0, minutes = 4, provider = "jeeny"), 31_000L) {})
    }
    // #36: a two-line settings row on a dense screen put the label's centre 95 px from its switch, past the raw 48 px.
    @Test fun e36_a_settings_switch_is_paired_by_its_row_on_a_dense_screen() {
        val rowNode = FakeNode(className = "android.widget.LinearLayout", isClickable = true, rect = Bounds(0, 1000, 1440, 1300), children = listOf(
            FakeNode(text = "Allow auto-launch", rect = Bounds(60, 1020, 1100, 1100)),
            FakeNode(text = "Let the app start by itself", rect = Bounds(60, 1110, 1100, 1200)),
            FakeNode(className = "android.widget.Switch", isCheckable = true, isChecked = true, rect = Bounds(1200, 1110, 1380, 1200)),
        ))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1440, 3200), children = listOf(
            FakeNode(text = "سبّاق", rect = Bounds(60, 300, 1100, 400)), rowNode))
        assertTrue(DeviceSetup.isCorrect(DeviceSetup.Family.OPPO, DeviceSetup.Step.AUTOSTART, root))
    }
}
