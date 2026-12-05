package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schema 5 (docs/REMOTE_ENGINE_V5.md): how a tap is aimed and whole ride-app screens come from the server, so a
 * changed screen (Jeeny 24.1.0's clickable offer card, 2026-11-08) is fixed without an app update.
 */
class ScreenProfilesTest {
    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""") as JsonObject)

    // Jeeny 24.1.0: the whole floating card (most of the screen) is clickable and only opens the app.
    private fun card(): FakeNode {
        val label = FakeNode(text = "قبول العرض | 25.50 ر.س", rect = Bounds(100, 2200, 980, 2290))
        val button = FakeNode(className = "android.view.View", rect = Bounds(80, 2180, 1000, 2310), children = listOf(label))
        val card = FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(0, 1000, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "حي النرجس، الرياض", rect = Bounds(60, 1500, 1020, 1560)),
            button,
        ))
        return FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(card))
    }

    private val jeeny241 = """{"schema":5,"profiles":[{"id":"jeeny_24_1_offer","app":"jeeny","versions":{"from":"24.1.0"},"mode":"live",
        "when":[{"starts":"قبول العرض"}],
        "accept":{"find":[{"starts":"قبول العرض"}],"climb":3,"max_share":0.25,"point":"label"},
        "price":{"find":[{"in":"accept"}],"take":"currency_number","range":[1,800]},
        "minutes":{"find":[{"contains":"يبعد"}],"take":"number","range":[0,120]}}]}"""

    /**
     * 2026-11-19: v3/v4's marker «يبعُد دقائق» (written from field samples, whose whitespace is folded) never matched a
     * phone: Jeeny's empty minutes value leaves two spaces. Whitespace is folded on both sides now.
     */
    @Test fun a_marker_matches_the_live_text_whatever_its_spacing() {
        fun screen(minutesLine: String) = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = minutesLine, rect = Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "قبول العرض", rect = Bounds(100, 2200, 980, 2290)),
            FakeNode(text = "⃁ 12.73", rect = Bounds(60, 1500, 600, 1560)),
        ))
        val p = policy("""{"schema":5,"profiles":[{"id":"no_minutes","app":"jeeny","mode":"live",
            "when":[{"starts":"قبول العرض"},{"text":"يبعُد  دقائق"}],"accept":{"find":[{"text":"قبول العرض"}]}}]}""").getOrThrow()
        for (line in listOf("يبعُد دقائق", "يبعُد  دقائق", "يبعُد\nدقائق", "يبعُد \u2068\u2069 دقائق")) {
            val read = ScreenProfiles.read(p.profiles, RideApp.JEENY, "24.1.0", screen(line), 2400, EngineConfig().lexicon().currency, p.tap)
            assertNotNull("the marker matches «$line»", read)
            assertNotNull(read!!.accept)
        }
        assertNull("still no match for another text", ScreenProfiles.read(p.profiles, RideApp.JEENY, "24.1.0", screen("يبعُد 5 كم"), 2400, EngineConfig().lexicon().currency, p.tap))
    }

    /** Audit H-6 (2026-11-24): «in»: "accept" with another condition passes that condition too. */
    @Test fun in_accept_with_other_conditions_meets_them_all() {
        val screen = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "⃁ 25.50", rect = Bounds(60, 1500, 600, 1560)),
            FakeNode(text = "قبول 5 دقائق", rect = Bounds(100, 2200, 980, 2290)),
        ))
        val p = policy("""{"schema":5,"profiles":[{"id":"x","app":"jeeny","mode":"live","when":[{"starts":"قبول"}],
            "accept":{"find":[{"starts":"قبول"}]},
            "price":{"find":[{"in":"accept","contains":"ر.س"},{"contains":"⃁"}],"take":"number","range":[1,800]}}]}""").getOrThrow()
        val read = ScreenProfiles.read(p.profiles, RideApp.JEENY, "24.1.0", screen, 2400, EngineConfig().lexicon().currency, p.tap)
        assertEquals("the label holds no «ر.س»: the fare is the card's, not the label's 5", 25.50, read!!.price!!, 1e-9)
    }

    /** Audit M-12: a removal on a list with no built-in entries is no emptied list. */
    @Test fun a_removal_on_the_extra_packages_list_keeps_the_policy() {
        assertTrue(policy("""{"schema":6,"lists":{"apps.jeeny_packages":{"remove":["me.com.easytaxista.old"]}}}""").isSuccess)
        val all = EnginePolicy.LISTS.getValue("jeeny.accept").base.joinToString(",", "[", "]") { "\"" + it + "\"" }
        assertTrue("a list with built-in entries still may not be emptied",
            policy("{\"schema\":1,\"lists\":{\"jeeny.accept\":{\"remove\":" + all + "}}}").isFailure)
    }

    @Test fun the_card_is_never_the_tap_target_and_the_climb_is_the_servers() {
        val root = card()
        val label = (root.child(0)!!.child(2)!!.child(0))!!
        // A tall clickable parent is the card: the tap stays on the label.
        assertSame(label, ScreenProfiles.target(label, climb = 3, share = 0.25, height = 2400))
        // The server may allow it (the old behaviour) or stop the climb at the direct parent.
        assertSame(root.child(0), ScreenProfiles.target(label, climb = 3, share = 1.0, height = 2400))
        assertSame(label, ScreenProfiles.target(label, climb = 0, share = 1.0, height = 2400))
        // The climb counts the parents above the direct one: a clickable direct parent is the control even at 0.
        val text = FakeNode(text = "قبول", rect = Bounds(100, 2200, 980, 2290))
        val control = FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(80, 2180, 1000, 2310), children = listOf(text))
        assertSame(control, ScreenProfiles.target(text, climb = 0, share = 0.25, height = 2400))
        assertFalse(ScreenProfiles.parentAllowed(root.child(0), 0.25, 2400))
    }

    @Test fun the_tap_rules_reach_the_built_in_jeeny_reader() {
        val loose = policy("""{"schema":5,"tap":{"max_target_share":1.0}}""").getOrThrow()
        val ride = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = loose), null, { 0L }, minutesSettled = true)!!
        assertEquals(1080, ride.acceptNode!!.bounds().right) // the card: what the published app did
        val strict = policy("""{"schema":5,"tap":{"max_target_share":0.25}}""").getOrThrow()
        val fixed = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = strict), null, { 0L }, minutesSettled = true)!!
        assertEquals(980, fixed.acceptNode!!.bounds().right)
    }

    @Test fun a_live_profile_reads_and_aims_the_new_screen() {
        val p = policy(jeeny241).getOrThrow()
        var seen: Pair<String, String>? = null
        val ride = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true,
            appVersion = "24.1.0", onProfile = { id, what -> seen = id to what })!!
        assertEquals("jeeny_24_1_offer" to "live", seen)
        assertEquals(25.5, ride.price!!, 1e-9)
        assertEquals("profile", ride.priceSource)
        assertEquals(4, ride.minutes)
        assertEquals(980, ride.acceptNode!!.bounds().right)
        assertEquals(540, ride.clickX)
    }

    @Test fun a_profile_applies_only_to_its_versions() {
        val p = policy(jeeny241).getOrThrow()
        var seen: String? = null
        RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true,
            appVersion = "24.0.0", onProfile = { id, _ -> seen = id })
        assertNull(seen)
        assertTrue(ScreenProfile.compare(listOf(24, 1), listOf(24, 0, 9)) > 0)
    }

    @Test fun a_block_profile_stops_every_tap_on_that_screen() {
        val p = policy("""{"schema":5,"profiles":[{"id":"jeeny_broken","app":"jeeny","mode":"block","when":[{"starts":"قبول العرض"}]}]}""").getOrThrow()
        var miss: String? = null
        val ride = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true, onMiss = { r, _ -> miss = r })
        assertNull(ride)
        assertEquals("profile_block", miss)
    }

    @Test fun a_shadow_profile_changes_nothing_and_reports_how_it_compares() {
        val shadow = jeeny241.replace("\"live\"", "\"shadow\"")
        val p = policy(shadow).getOrThrow()
        var what: String? = null
        val ride = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true,
            appVersion = "24.1.0", onProfile = { _, w -> what = w })
        val builtIn = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(), null, { 0L }, minutesSettled = true)
        assertEquals(builtIn?.price, ride?.price)
        assertNotNull(what)
        assertTrue(what!!, what!!.startsWith("agree") || what!!.startsWith("differ:"))
    }

    @Test fun a_profile_that_finds_no_accept_leaves_the_built_in_reader_alone() {
        val p = policy("""{"schema":5,"profiles":[{"id":"x","app":"jeeny","mode":"live","when":[{"contains":"يبعد"}],"accept":{"find":[{"text":"no such button"}]}}]}""").getOrThrow()
        val built = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(), null, { 0L }, minutesSettled = true)
        val ride = RideApps.read(RideApp.JEENY, card(), 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true)
        assertEquals(built?.price, ride?.price)
        assertEquals(built?.acceptNode?.bounds(), ride?.acceptNode?.bounds())
    }

    @Test fun every_bad_profile_or_tap_rule_refuses_the_whole_policy() {
        fun errors(body: String) = (policy(body).exceptionOrNull() as EnginePolicy.Invalid).errors
        assertTrue("schema_needs_5" in errors("""{"schema":4,"tap":{"climb_hops":2}}"""))
        assertTrue("tap:climb_hops" in errors("""{"schema":5,"tap":{"climb_hops":9}}"""))
        assertTrue("tap:max_target_share" in errors("""{"schema":5,"tap":{"max_target_share":0}}"""))
        assertTrue("tap:methods" in errors("""{"schema":5,"tap":{"methods":["semantic","semantic"]}}"""))
        assertTrue("tap:methods" in errors("""{"schema":5,"tap":{"methods":["teleport"]}}"""))
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"Bad Id","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}]}""").any { it.endsWith(":id") })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"uber","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}]}""").any { it.endsWith(":app") })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[],"accept":{"find":[{"text":"x"}]}}]}""").any { it.endsWith(":when") })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"regex":".*"}],"accept":{"find":[{"text":"x"}]}}]}""").any { "when" in it })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","mode":"live","when":[{"text":"x"}]}]}""").any { it.endsWith("accept_required") })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]},"price":{"find":[{"text":"x"}],"range":[9,1]}}]}""").any { it.endsWith(":range") })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"region":[0.8,0.2]}],"accept":{"find":[{"text":"x"}]}}]}""").any { "region" in it })
        val dup = """{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}"""
        assertTrue("profiles[1]:duplicate_id" in errors("""{"schema":5,"profiles":[$dup,$dup]}"""))
        val many = (1..21).joinToString(",") { """{"id":"p$it","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]}}""" }
        assertTrue("profiles:too_many" in errors("""{"schema":5,"profiles":[$many]}"""))
    }

    @Test fun a_live_profiles_after_tap_signals_decide_the_check() {
        val p = policy("""{"schema":5,"profiles":[{"id":"jeeny_trip","app":"jeeny","mode":"live","kind":"trip","when":[{"contains":"راكبك"}],
            "confirm":[{"contains":"راكبك بانتظارك"}],"still_offer":[{"starts":"قبول العرض"}]}]}""").getOrThrow()
        val trip = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(FakeNode(text = "راكبك بانتظارك", rect = Bounds(0, 300, 1080, 400))))
        assertTrue(PostAcceptVerifier.verify(trip, p) is PostAcceptOutcome.Confirmed)
        assertTrue(PostAcceptVerifier.verify(trip, p, RideApp.JEENY, "24.1.0") is PostAcceptOutcome.Confirmed)
        assertEquals("a Jeeny profile never confirms a Bolt tap", PostAcceptOutcome.Inconclusive, PostAcceptVerifier.verify(trip, p, RideApp.BOLT, "6.1"))
        assertEquals(PostAcceptOutcome.StillOffer, PostAcceptVerifier.verify(card(), p))
        // Without the profile the built-in words do not know this trip screen.
        assertEquals(PostAcceptOutcome.Inconclusive, PostAcceptVerifier.verify(trip))
        val ride = RideApps.read(RideApp.JEENY, trip, 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true)!!
        assertTrue(ride.isActiveRide)
    }

    @Test fun a_profile_feeds_every_condition_and_taps_a_second_confirm() {
        val p = policy("""{"schema":5,"profiles":[{"id":"jeeny_full","app":"jeeny","mode":"live","when":[{"starts":"قبول العرض"}],
            "accept":{"find":[{"starts":"قبول العرض"}]},
            "destination":{"find":[{"contains":"النرجس"}],"take":"text"},
            "addresses":{"find":[{"contains":"،"}],"take":"text"},
            "payment":{"cash":[{"contains":"نقدا"}],"card":[{"contains":"بطاقة"}]},
            "rating":{"find":[{"contains":"★"}],"take":"number","range":[1,5]},
            "wait_save":[{"contains":"انتظر ووفّر"}],
            "after_accept":[{"find":[{"text":"تأكيد"}],"within_ms":1500}]}]}""").getOrThrow()
        val root = card()
        val ride = RideApps.read(RideApp.JEENY, root, 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true)!!
        assertEquals("حي النرجس، الرياض", ride.destination)
        assertTrue(ride.addresses.contains("حي النرجس، الرياض"))
        assertEquals(Payment.UNKNOWN, ride.payment) // neither marker on this screen: the payment condition is not fed a guess
        assertNull(ride.rating)
        assertFalse(ride.waitAndSave)
        assertEquals("jeeny_full", ride.profileId)
        val step = p.profiles.single().afterAccept.single()
        assertNull(ScreenProfiles.followUp(step, root, 2400, p.tap))
        val dialog = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "هل تريد قبول الرحلة؟", rect = Bounds(100, 1000, 980, 1100)),
            FakeNode(text = "تأكيد", className = "android.widget.Button", isClickable = true, rect = Bounds(600, 1300, 980, 1400))))
        assertEquals(980, ScreenProfiles.followUp(step, dialog, 2400, p.tap)!!.bounds().right)
    }

    @Test fun the_zone_and_place_rules_are_the_servers_within_bounds() {
        fun errors(body: String) = (policy(body).exceptionOrNull() as EnginePolicy.Invalid).errors
        val z = policy("""{"schema":5,"zones":{"unknown_exclude_radius_km":5,"verdict_ttl_ms":60000,"region_deg":0.5,"geocode_order":["phone","server"],"corridor_every_ms":120000}}""").getOrThrow().zones
        assertEquals(5.0, z.unknownExcludeRadiusKm, 0.0); assertEquals(60_000L, z.verdictTtlMs); assertEquals(0.5, z.regionDeg, 0.0)
        assertEquals(listOf("phone", "server"), z.geocodeOrder); assertEquals(120_000L, z.corridorEveryMs)
        assertEquals(EnginePolicy.ZoneRules(), EnginePolicy.DEFAULT.zones)
        assertTrue("zones:unknown_exclude_radius_km" in errors("""{"schema":5,"zones":{"unknown_exclude_radius_km":500}}"""))
        assertTrue("zones:geocode_order" in errors("""{"schema":5,"zones":{"geocode_order":["bing"]}}"""))
        assertTrue("zones:region_deg" in errors("""{"schema":5,"zones":{"region_deg":9}}"""))
        assertTrue("unknown_zones:x" in errors("""{"schema":5,"zones":{"x":1}}"""))
        assertTrue("schema_needs_5" in errors("""{"schema":4,"zones":{"region_deg":0.5}}"""))
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]},"after_accept":[{"find":[{"text":"y"}],"within_ms":99999}]}]}""").any { "within_ms" in it })
        assertTrue(errors("""{"schema":5,"profiles":[{"id":"a","app":"jeeny","when":[{"text":"x"}],"accept":{"find":[{"text":"x"}]},"payment":{"bitcoin":[{"text":"y"}]}}]}""").any { it.endsWith(":payment") })
    }

    @Test fun no_profiles_and_default_tap_rules_read_exactly_as_before() {
        val none = EngineConfig()
        val withDefaults = EngineConfig(policy = policy("""{"schema":5,"tap":{}}""").getOrThrow())
        val a = RideApps.read(RideApp.JEENY, card(), 2400, none, null, { 0L }, minutesSettled = true)
        val b = RideApps.read(RideApp.JEENY, card(), 2400, withDefaults, null, { 0L }, minutesSettled = true)
        assertEquals(a?.price, b?.price); assertEquals(a?.minutes, b?.minutes); assertEquals(a?.acceptNode?.bounds(), b?.acceptNode?.bounds())
    }
}
