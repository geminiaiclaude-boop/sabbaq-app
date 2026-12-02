package app.sabbaq.core.engine.zones

import app.sabbaq.core.engine.DecisionEngine
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.ParsedRide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reference engine's geographic stage (b9 smali 3340–7000) and its helpers. */
class ZoneEngineTest {
    /** A ~2 km square around Riyadh's Olaya district. */
    private val olaya = """[{"name":"العليا","active":true,"points":[[24.68,46.67],[24.68,46.69],[24.70,46.69],[24.70,46.67]]}]"""
    /** A square around the airport, north of the city. */
    private val airport = """[{"name":"المطار","active":true,"points":[[24.94,46.69],[24.94,46.73],[24.97,46.73],[24.97,46.69]]}]"""
    private val cache = PoiIndex.parse(
        """{"برج المملكه":{"lat":24.711,"lng":46.674},"شارع التحليه العليا":{"lat":24.69,"lng":46.68},""" +
            """"مطار الملك خالد الدولي":{"lat":24.957,"lng":46.698},"rrrd2929":{"lat":24.69,"lng":46.675},""" +
            """"جنوب العليا":{"lat":24.65,"lng":46.68},"حي النخيل الغربي":{"lat":24.76,"lng":46.62}}""",
    )!!

    private inner class Env(var loc: DoubleArray? = doubleArrayOf(24.75, 46.70)) : ZoneEnvironment {
        val queued = ArrayList<String>()
        var now = 1_000_000L
        var index: PoiIndex? = cache
        override fun driverLocation() = loc
        override fun poiIndex() = index
        override fun requestGeocode(text: String) { queued += text }
        override fun nowMs() = now
    }

    /** What a competing app warned its drivers of (2026-11-07): exclude zones must never stop accepting. */
    @Test fun exclude_zones_never_stop_accepting_by_themselves() {
        val cfg = excludeCfg
        val accept = { r: ParsedRide -> DecisionEngine.decide(r.copy(acceptNode = FakeAccept), cfg, false, ZoneEngine(Env())).accept }
        assertTrue("no destination on the card", accept(ride(null)))
        assertTrue("a place no map knows", accept(ride("مكان لا يعرفه احد تماما")))
        assertTrue("a place outside the zones", accept(ride("برج المملكه")))
        assertTrue("no position yet", DecisionEngine.decide(ride("مطار الملك خالد الدولي"), cfg, false, ZoneEngine(Env(null))).accept)
        val broken = cfg.copy(destExcludeZonesJson = "{not json")
        assertTrue("a damaged list", DecisionEngine.decide(ride("برج المملكه"), broken, false, ZoneEngine(Env())).accept)
        assertFalse("the zone itself still rejects", accept(ride("مطار الملك خالد الدولي")))
        val many = "[" + (0 until 500).joinToString(",") { i ->
            val lat = 20.0 + i * 0.01
            val pts = (0 until 60).joinToString(",") { p -> "[" + (lat + 0.001 * kotlin.math.sin(p / 9.55)) + "," + (46.0 + 0.001 * kotlin.math.cos(p / 9.55)) + "]" }
            "{\"name\":\"z$i\",\"active\":true,\"points\":[$pts]}"
        } + "]"
        val heavy = cfg.copy(destExcludeZonesJson = many)
        val zones = ZoneEngine(Env())
        DecisionEngine.decide(ride("شارع التحليه العليا"), heavy, false, zones)
        val started = System.nanoTime()
        repeat(5) { DecisionEngine.decide(ride("شارع التحليه العليا " + it), heavy, false, zones) }
        val eachMs = (System.nanoTime() - started) / 5_000_000
        assertTrue("500 zones took $eachMs ms for one decision on the main thread", eachMs < 40)
    }

    /** A price rejection keeps its reason (field telemetry, 2026-11-11: the zone stage took the blame for it). */
    @Test fun a_price_rejection_is_not_blamed_on_a_zone() {
        val strict = excludeCfg.copy(destExcludeZonesRejectOnUnknown = true, priceEnabled = true, minPrice = 50.0)
        val near = { ZoneEngine(Env(doubleArrayOf(24.88, 46.71))) }
        val priced = DecisionEngine.decide(ride(null).copy(acceptNode = FakeAccept), strict, false, near())
        assertFalse(priced.accept)
        assertEquals("failed_price", priced.reason)
        val unknown = DecisionEngine.decide(ride(null).copy(acceptNode = FakeAccept), strict.copy(minPrice = 10.0), false, near())
        assertEquals("the zone reason still shows when the price passes", "dest_exclude_zone_unknown_reject", unknown.reason)
    }

    /** Schema 6 turns the zone parts of the 2026-11-11 review back without an app update. */
    @Test fun remote_rules_turn_the_zone_review_back() {
        val back = app.sabbaq.core.engine.EnginePolicy(decision = app.sabbaq.core.engine.EnginePolicy.DecisionRules(
            keepConditionReason = false, aliasWithoutLocation = false))
        val strict = excludeCfg.copy(destExcludeZonesRejectOnUnknown = true, priceEnabled = true, minPrice = 50.0, policy = back)
        val priced = DecisionEngine.decide(ride(null).copy(acceptNode = FakeAccept), strict, false, ZoneEngine(Env(doubleArrayOf(24.88, 46.71))))
        assertEquals("the zone reason again", "dest_exclude_zone_unknown_reject", priced.reason)
        val named = excludeCfg.copy(policy = back,
            destExcludeZonesJson = airport.replace("\"active\":true", "\"active\":true,\"aliases\":[\"الصالة الخامسة\"]"))
        assertNull("the name waits for the position again", ZoneEngine(Env(null)).evaluate(ride("الصالة الخامسة"), named, true, null).rejectReason)
        assertEquals("dest_excluded_zone", ZoneEngine(Env()).evaluate(ride("الصالة الخامسة"), named, true, null).rejectReason)
    }

    /** The price that lifts the time condition needs a value: zero lifted it for every offer. */
    @Test fun the_time_bypass_needs_a_price() {
        val late = ParsedRide(price = 20.0, minutes = 30)
        val timed = EngineConfig(timeEnabled = true, maxTime = 10, bypassTimeEnabled = true)
        assertFalse("no bypass price: the time condition still applies", DecisionEngine.decide(late, timed).accept)
        assertTrue(DecisionEngine.decide(late, timed.copy(bypassTimePrice = 15.0)).accept)
        assertFalse(DecisionEngine.decide(late, timed.copy(bypassTimePrice = 25.0)).accept)
    }

    /** A zone's own name rejects without the driver's position (handbook: aliases need no location). */
    @Test fun an_avoided_zone_name_rejects_without_a_position() {
        val named = excludeCfg.copy(destExcludeZonesJson = airport.replace("\"active\":true", "\"active\":true,\"aliases\":[\"الصالة الخامسة\"]"))
        assertEquals("dest_excluded_zone", ZoneEngine(Env(null)).evaluate(ride("الصالة الخامسة"), named, true, null).rejectReason)
        assertNull("the list switched off", ZoneEngine(Env(null)).evaluate(ride("الصالة الخامسة"),
            named.copy(destExcludeZonesEnabled = false), true, null).rejectReason)
    }

    /** Audit M-9: a ready place's own name rejects before the position is known, as the driver's own zones do. */
    @Test fun a_ready_place_name_rejects_without_a_position() {
        val named = airport.replace("\"active\":true", "\"active\":true,\"aliases\":[\"الصالة الخامسة\"]")
        val cfg = EngineConfig(governmentZonesEnabled = true, globalDestExcludeZonesJson = named)
        assertEquals("dest_global_excluded_zone", ZoneEngine(Env(null)).evaluate(ride("الصالة الخامسة"), cfg, true, null).rejectReason)
        assertNull("the ready places switched off", ZoneEngine(Env(null)).evaluate(ride("الصالة الخامسة"),
            cfg.copy(governmentZonesEnabled = false), true, null).rejectReason)
    }

    /** «المناطق الجاهزة» (owner, 2026-11-09): the administration's zones reject only with their own switch, off by default. */
    @Test fun ready_zones_apply_only_with_their_own_switch() {
        val decide = { c: EngineConfig -> DecisionEngine.decide(ride("مطار الملك خالد الدولي").copy(acceptNode = FakeAccept), c, false, ZoneEngine(Env())) }
        assertTrue("off by default", decide(EngineConfig(globalDestExcludeZonesJson = airport)).accept)
        assertTrue("the avoid list alone does not switch them on", decide(EngineConfig(destExcludeZonesEnabled = true, globalDestExcludeZonesJson = airport)).accept)
        val on = decide(EngineConfig(governmentZonesEnabled = true, globalDestExcludeZonesJson = airport))
        assertFalse("their own switch, without the avoid list", on.accept)
        assertTrue(decide(EngineConfig(governmentZonesEnabled = true, globalDestExcludeOptOut = true, globalDestExcludeZonesJson = airport)).accept)
    }

    private object FakeAccept : app.sabbaq.core.engine.UiNode {
        override val text: String? = null
        override val description: String? = null
        override val className: String? = null
        override val viewId: String? = null
        override val isClickable = true
        override val isEnabled = true
        override val childCount = 0
        override fun child(index: Int): app.sabbaq.core.engine.UiNode? = null
        override fun parent(): app.sabbaq.core.engine.UiNode? = null
        override fun bounds() = app.sabbaq.core.Bounds(0, 0, 1, 1)
        override fun findByViewId(viewId: String): List<app.sabbaq.core.engine.UiNode> = emptyList()
        override fun click() = true
    }

    private fun ride(dest: String?, ambiguous: Boolean = dest == null) =
        ParsedRide(price = 20.0, minutes = 4, destination = dest, addressAmbiguous = ambiguous)

    private val includeCfg = EngineConfig(destZonesEnabled = true, destZonesJson = olaya, priceEnabled = false, timeEnabled = false)
    private val excludeCfg = EngineConfig(destExcludeZonesEnabled = true, destExcludeZonesJson = airport, priceEnabled = false, timeEnabled = false)

    @Test
    fun polygon_containment_and_edge_distance() {
        assertTrue(ZoneGeo.insideAny(24.69, 46.68, olaya))
        assertFalse(ZoneGeo.insideAny(24.75, 46.70, olaya))
        val e = ZoneGeo.edgeDistance(24.69, 46.68, olaya)!!
        assertTrue(e.inside)
        assertEquals(1.0, e.km, 0.05)
        assertEquals("[]", ZoneGeo.nearDriver(airport, 21.5, 39.2, 50.0))
        assertTrue(ZoneGeo.hasZones(ZoneGeo.nearDriver(airport, 24.75, 46.70, 50.0)))
        assertFalse(ZoneGeo.hasZones("""[{"active":false,"points":[[1,1],[1,2],[2,2]]}]"""))
    }

    @Test
    fun plus_codes_full_short_and_national_address() {
        val full = PlusCodes.resolve(0.0, 0.0, "الوجهة 8FVC9G8F+6X زيورخ")!!
        assertEquals(47.3655625, full.lat, 1e-9)
        assertEquals(8.5249375, full.lng, 1e-9)
        assertEquals(15.0, full.precisionM, 0.0)
        val short = PlusCodes.resolve(47.37, 8.53, "9G8F+6X")!!
        assertEquals(47.3655625, short.lat, 1e-9)
        assertEquals(8.5249375, short.lng, 1e-9)
        assertNull("a short code needs the driver", PlusCodes.resolve(0.0, 0.0, "9G8F+6X"))
        assertEquals("rrrd2929", PlusCodes.nationalCode("حي العليا RRRD2929"))
        // Jeddah addresses from a drivers' group (2026-11): the short address leads, often after «Near».
        assertEquals("jima4657", PlusCodes.nationalCode("Near JIMA4657, عبد الخالق البعلبكي, Madain Al Fahd District"))
        assertEquals("jdbb3498", PlusCodes.nationalCode("JDBB3498 Hussain Al Ashary, Jeddah Saudi"))
        assertNull(PlusCodes.nationalCode("RRRD29290"))
        // Audit A2-16: a word with a number is no code.
        assertNull(PlusCodes.nationalCode("Exit2030 King Fahd Rd"))
        assertNull(PlusCodes.nationalCode("Gate1234"))
    }

    @Test
    fun place_cache_exact_numbers_dropped_and_fuzzy() {
        val exact = cache.resolve("برج المملكة", 24.75, 46.70, 60.0)
        assertEquals("exact", exact.matchType)
        assertEquals(120.0, exact.precisionM, 0.0)
        assertEquals("exact", cache.resolve("شارع التحلية العليا", 24.75, 46.70, 60.0).matchType)
        val fuzzy = cache.resolve("مطار الملك خالد", 24.75, 46.70, 60.0)
        assertEquals("fuzzy", fuzzy.matchType)
        assertNotNull(fuzzy.point)
        val far = cache.resolve("برج المملكة", 21.5, 39.2, 60.0)
        assertNull("outside the driver's city and radius", far.point)
        assertTrue(PoiIndex.withinEdits(1, "التحليه", "التحلبه"))
        assertFalse(PoiIndex.withinEdits(1, "التحليه", "الملك"))
    }

    @Test
    fun include_zone_accepts_inside_rejects_outside() {
        val env = Env()
        val zones = ZoneEngine(env)
        assertNull(zones.evaluate(ride("شارع التحلية العليا"), includeCfg, true, null).rejectReason)
        assertEquals("outside_dest_zone", zones.evaluate(ride("مطار الملك خالد الدولي"), includeCfg, true, null).rejectReason)
    }

    @Test
    fun include_zone_unknown_destination_follows_its_switch() {
        val env = Env()
        val zones = ZoneEngine(env)
        assertNull("off by default", zones.evaluate(ride(null), includeCfg, true, null).rejectReason)
        val strict = includeCfg.copy(destZonesRejectOnUnknown = true)
        assertEquals("dest_zone_unknown_reject", zones.evaluate(ride(null), strict, true, null).rejectReason)
        assertEquals("dest_zone_unknown_reject", zones.evaluate(ride("مكان غير معروف تماما"), strict, true, null).rejectReason)
        assertTrue("unknown address is queued for geocoding", "مكان غير معروف تماما" in env.queued)
        assertEquals("queued once per evaluation (review M-04)", 1, env.queued.count { it == "مكان غير معروف تماما" })
        val lenient = includeCfg.copy(destZonesRejectOnUnknown = false)
        assertNull(zones.evaluate(ride("مكان غير معروف تماما"), lenient, true, null).rejectReason)
    }

    @Test
    fun on_the_way_rescues_a_destination_past_the_zone() {
        val beyond = ride("جنوب العليا")
        val onTheWay = includeCfg.copy(destZonesOnTheWayEnabled = true)
        assertNull("driver north, zone between, destination south", ZoneEngine(Env(doubleArrayOf(24.75, 46.68))).evaluate(beyond, onTheWay, true, null).rejectReason)
        assertEquals("outside_dest_zone", ZoneEngine(Env(doubleArrayOf(24.75, 46.68))).evaluate(beyond, includeCfg, true, null).rejectReason)
        assertEquals("zone is not on the way from the east", "outside_dest_zone",
            ZoneEngine(Env(doubleArrayOf(24.65, 46.90))).evaluate(beyond, onTheWay, true, null).rejectReason)
    }

    @Test
    fun exclude_zone_rejects_exact_point_inside_and_fails_open_on_fuzzy() {
        val env = Env()
        val zones = ZoneEngine(env)
        val hit = zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null)
        assertEquals("dest_excluded_zone", hit.rejectReason)
        assertEquals("user", hit.evidence!!.source)
        val fuzzy = ZoneEngine(Env()).evaluate(ride("مطار الملك خالد"), excludeCfg, true, null)
        assertNull("a fuzzy match is not proof", fuzzy.rejectReason)
        assertEquals("exclude_zone_unknown_fail_open", fuzzy.diagnostic)
        assertNull(zones.evaluate(ride("برج المملكة"), excludeCfg, true, null).rejectReason)
        val fuzzyOutside = ZoneEngine(Env()).evaluate(ride("النخيل الغربي الرياض"), excludeCfg, true, null)
        assertNull(fuzzyOutside.rejectReason)
        assertEquals("a fuzzy point outside is not a clear pass either", "exclude_zone_unknown_fail_open", fuzzyOutside.diagnostic)
    }

    @Test
    fun exclude_unknown_rejects_only_with_switch_and_zone_nearby() {
        val strict = excludeCfg.copy(destExcludeZonesRejectOnUnknown = true)
        assertEquals("dest_exclude_zone_unknown_reject",
            ZoneEngine(Env(doubleArrayOf(24.88, 46.71))).evaluate(ride("مكان مجهول جدا"), strict, true, null).rejectReason)
        assertNull("airport zone is 21 km away, beyond 15 km", ZoneEngine(Env()).evaluate(ride("مكان مجهول جدا"), strict, true, null).rejectReason)
        assertNull("airport is >15 km from Jeddah", ZoneEngine(Env(doubleArrayOf(21.5, 39.2))).evaluate(ride("مكان مجهول جدا"), strict, true, null).rejectReason)
        assertNull(ZoneEngine(Env()).evaluate(ride("مكان مجهول جدا"), excludeCfg, true, null).rejectReason)
    }

    @Test
    fun exclude_zones_need_the_driver_position() {
        assertNull(ZoneEngine(Env(null)).evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
    }

    @Test
    fun exclude_verdict_is_remembered_for_ten_minutes() {
        val env = Env()
        val zones = ZoneEngine(env)
        assertEquals("dest_excluded_zone", zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
        env.index = null
        assertEquals("cached while fresh", "dest_excluded_zone", zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
        env.now += app.sabbaq.core.engine.EnginePolicy.ZoneRules().verdictTtlMs
        assertNull("expired: unknown point fails open", zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
    }

    @Test
    fun smart_destination_rejects_the_wrong_direction() {
        val home = EngineConfig(smartDestActive = true, smartDestLat = 24.96, smartDestLng = 46.70, priceEnabled = false, timeEnabled = false)
        val zones = ZoneEngine(Env(doubleArrayOf(24.75, 46.70)))
        assertNull(zones.evaluate(ride("مطار الملك خالد الدولي"), home, true, null).rejectReason)
        assertEquals("wrong_direction", zones.evaluate(ride("برج المملكة"), home, true, null).rejectReason)
    }

    /** Missing data never rejects: a fuzzy text match is a guess, so include zones and smart destination treat it as unknown. */
    @Test fun a_fuzzy_place_match_never_rejects_by_itself() {
        assertNull("fuzzy airport point outside Olaya", ZoneEngine(Env()).evaluate(ride("مطار الملك خالد"), includeCfg, true, null).rejectReason)
        val strict = includeCfg.copy(destZonesRejectOnUnknown = true)
        assertEquals("the driver's own unknown switch still applies", "dest_zone_unknown_reject",
            ZoneEngine(Env()).evaluate(ride("مطار الملك خالد"), strict, true, null).rejectReason)
        assertEquals("an exact match still rejects", "outside_dest_zone",
            ZoneEngine(Env()).evaluate(ride("مطار الملك خالد الدولي"), includeCfg, true, null).rejectReason)
        val southHome = EngineConfig(smartDestActive = true, smartDestLat = 24.60, smartDestLng = 46.70, priceEnabled = false, timeEnabled = false)
        assertNull("fuzzy point north while heading south", ZoneEngine(Env()).evaluate(ride("مطار الملك خالد"), southHome, true, null).rejectReason)
        assertEquals("wrong_direction", ZoneEngine(Env()).evaluate(ride("مطار الملك خالد الدولي"), southHome, true, null).rejectReason)
    }

    /** "Aa" and "BB" share a String hash: two lists that differ only there must keep their own aliases. */
    @Test fun aliases_of_two_lists_with_the_same_hash_never_mix() {
        val one = """[{"name":"z","active":true,"aliases":["AaAa"],"points":[[1,1],[1,2],[2,2]]}]"""
        val two = """[{"name":"z","active":true,"aliases":["BBBB"],"points":[[1,1],[1,2],[2,2]]}]"""
        assertEquals(one.hashCode(), two.hashCode())
        assertTrue(ZoneAliases.matches("gate AaAa", one))
        assertFalse(ZoneAliases.matches("gate AaAa", two))
        assertTrue(ZoneAliases.matches("gate BBBB", two))
    }

    /** The same text resolves near the driver, so a verdict from Riyadh must not follow the driver to Jeddah. */
    @Test fun a_remembered_exclude_verdict_belongs_to_the_driver_area() {
        val env = Env()
        val zones = ZoneEngine(env)
        assertEquals("dest_excluded_zone", zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
        env.loc = doubleArrayOf(21.5, 39.2)
        assertNull(zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
        env.loc = doubleArrayOf(24.75, 46.70)
        env.index = null
        assertEquals("back in the same area: still remembered", "dest_excluded_zone",
            zones.evaluate(ride("مطار الملك خالد الدولي"), excludeCfg, true, null).rejectReason)
    }

    @Test
    fun national_address_resolves_from_cache_and_queues_when_missing() {
        val env = Env()
        val zones = ZoneEngine(env)
        assertNull(zones.evaluate(ride("RRRD2929"), includeCfg, true, null).rejectReason)
        zones.evaluate(ride("ABCD1234"), includeCfg.copy(destZonesRejectOnUnknown = false), true, null)
        assertTrue("ABCD1234" in env.queued)
    }

    @Test
    fun map_markers_give_the_direction_when_the_address_is_unknown() {
        val markers = listOf(intArrayOf(500, 1000), intArrayOf(510, 1005), intArrayOf(505, 995), intArrayOf(500, 400))
        val north = ParsedRide(price = 20.0, minutes = 4, destination = "مكان مجهول", markers = markers)
        val env = Env(doubleArrayOf(24.75, 46.70))
        assertNull("the map points north, the airport zone is north", ZoneEngine(env).evaluate(north, includeCfg.copy(destZonesJson = airport), true, null).rejectReason)
        // A way pointing off the zone is a guess, not the destination (Gemini 279 #24): it rejects only by the driver's
        // «reject when unknown», and never alone.
        assertNull(ZoneEngine(env).evaluate(north, includeCfg.copy(destZonesRejectOnUnknown = false), true, null).rejectReason)
        assertEquals("dest_zone_unknown_reject", ZoneEngine(env).evaluate(north, includeCfg.copy(destZonesRejectOnUnknown = true), true, null).rejectReason)
    }

    @Test
    fun decision_runs_the_zone_stage_and_skips_it_when_off() {
        val zones = ZoneEngine(Env())
        val d = DecisionEngine.decide(ride("مطار الملك خالد الدولي"), includeCfg, zones = zones)
        assertFalse(d.accept)
        assertEquals("outside_dest_zone", d.reason)
        assertTrue(DecisionEngine.decide(ride("مطار الملك خالد الدولي"), EngineConfig(priceEnabled = false, timeEnabled = false), zones = zones).accept)
        assertTrue(DecisionEngine.decide(ride("شارع التحلية العليا"), includeCfg, zones = zones).accept)
    }

    /**
     * The whole path with the city names file (owner, 2026-11-11): names from the file's shape go to the place cache as
     * a warmed zone puts them, and English Jeeny destinations are then accepted or rejected by the zones they lie in.
     */
    @Test fun english_destinations_through_the_city_names_file() {
        val file = """{"v":1,"n":[[["شارع العليا","Olaya Street"],[2469000,4668000]],[["مركز المملكة","Kingdom Centre"],[2471100,4667400]],""" +
            """[["مطار الملك خالد الدولي","King Khalid International Airport"],[2495900,4671100]]]}"""
        val riyadh = listOf(doubleArrayOf(24.40, 46.35), doubleArrayOf(24.40, 47.10), doubleArrayOf(25.10, 47.10), doubleArrayOf(25.10, 46.35))
        val names = ZoneCacheWarm.newEntries(ZoneCacheWarm.parseCityNames(file, riyadh)!!, emptySet())
        val cacheJson = names.entries.joinToString(",", "{", "}") { (key, n) ->
            "\"$key\":{\"points\":[" + n.points.joinToString(",") { "{\"lat\":${it[0]},\"lng\":${it[1]}}" } + "]}"
        }
        val env = Env().apply { index = PoiIndex.parse(cacheJson) }
        val go = { dest: String -> DecisionEngine.decide(ride(dest).copy(acceptNode = FakeAccept), includeCfg, false, ZoneEngine(env)) }
        assertTrue("inside «أذهب إليها»", go("Olaya Street").accept)
        assertEquals("outside «أذهب إليها»", "outside_dest_zone", go("Kingdom Centre").reason)
        val avoid = { dest: String -> DecisionEngine.decide(ride(dest).copy(acceptNode = FakeAccept), excludeCfg, false, ZoneEngine(env)) }
        assertFalse("inside «أتجنبها»", avoid("King Khalid International Airport").accept)
        assertTrue("outside «أتجنبها»", avoid("Kingdom Centre").accept)
    }

    /** Jeeny draws the addresses after the fare (owner, 2026-11-11): wait a moment for them when a rule needs them. */
    @Test fun the_destination_is_awaited_only_when_a_rule_needs_it() {
        val hold = app.sabbaq.core.engine.PartialFrame::destinationHoldMs
        assertEquals(250L, hold(true, true, true, 0L, app.sabbaq.core.engine.PartialFrame.DESTINATION_HOLD_MS))
        assertEquals(50L, hold(true, true, true, 200L, app.sabbaq.core.engine.PartialFrame.DESTINATION_HOLD_MS))
        assertEquals("then decided as before", 0L, hold(true, true, true, 300L, app.sabbaq.core.engine.PartialFrame.DESTINATION_HOLD_MS))
        assertEquals("no destination rule: no wait", 0L, hold(true, true, false, 0L, app.sabbaq.core.engine.PartialFrame.DESTINATION_HOLD_MS))
        assertEquals("destination read: no wait", 0L, hold(true, false, true, 0L, app.sabbaq.core.engine.PartialFrame.DESTINATION_HOLD_MS))
        assertTrue(includeCfg.destinationMatters && excludeCfg.destinationMatters && !EngineConfig().destinationMatters)
    }
}
