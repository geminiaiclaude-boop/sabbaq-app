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
    internal class Btn : UiNode {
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

/** #33 (audit 27 N-04): a district is preferred to the municipality of the same name (Riyadh's file, 2026-12-01). */
class Gemini279DistrictLevelTest {
    private fun d(name: String, level: Int, alt: List<String>, lat: Double, size: Double) = app.sabbaq.core.engine.zones.CityIndex.District(name, level,
        listOf(doubleArrayOf(lat, 46.0), doubleArrayOf(lat, 46.0 + size), doubleArrayOf(lat + size, 46.0 + size), doubleArrayOf(lat + size, 46.0)), alt)

    @Test fun n33_the_district_wins_over_its_municipality() {
        val city = listOf(d("بلدية العليا", 9, listOf("Ulaya"), 24.6, 0.1), d("العليا", 10, listOf("Ulaya"), 24.65, 0.02),
            d("البلدية", 10, listOf("Al Baladiyah"), 28.4, 0.02))
        assertEquals("one Latin name, two levels: the district", "العليا", app.sabbaq.core.engine.zones.DistrictMatch.find("Cafe, Ulaya", city)?.name)
        assertEquals("العليا", app.sabbaq.core.engine.zones.DistrictMatch.find("بلدية العليا، العليا", city)?.name)
        assertTrue(app.sabbaq.core.engine.zones.DistrictMatch.municipal(city[0]))
        assertFalse("Hafr Al Batin's district called «البلدية» is a district", app.sabbaq.core.engine.zones.DistrictMatch.municipal(city[2]))
        assertEquals("البلدية", app.sabbaq.core.engine.zones.DistrictMatch.find("Shop, البلدية", city)?.name)
        val onlyMunicipal = listOf(d("بلدية الملز", 9, emptyList(), 24.6, 0.1))
        assertEquals("a city with municipalities alone still answers", "بلدية الملز", app.sabbaq.core.engine.zones.DistrictMatch.find("x, بلدية الملز", onlyMunicipal)?.name)
    }
}

/** #35 (audit 31-04): the tap carries its whole time from the ride app's event, within the 96 characters. */
class Gemini279EndToEndTest {
    @Test fun n35_e2e_is_the_event_lag_plus_the_frame_to_the_tap() {
        assertEquals("e2e=312,", WaitLog.endToEnd(12, 300))
        assertEquals("a frame from no event names no e2e", "", WaitLog.endToEnd(-1, 300))
        val waits = WaitLog(99_999, 99_999, 99_999, 99_999, 99).eventLag(99_999).queued(99_999).root(99_999).detail(99_999, 99_999)
        val d = WaitLog.join("a=late,r=1,ck=99999", WaitLog.endToEnd(99_999, 99_999) + waits)
        assertTrue(d, d.contains("e2e=99999,") && d.length <= WaitLog.MAX_DETAIL)
    }
}

/** #40: a driver without a position fix chooses their city; a known position still decides. */
class Gemini279ManualCityTest {
    private fun pack(id: String, s: Double, w: Double) = app.sabbaq.core.maps.MapPack(id = id, name_ar = id, name_en = id,
        bbox = listOf(w, s, w + 0.5, s + 0.5), file = "$id.pmtiles", bytes = 1, sha256 = "0".repeat(64))

    @Test fun n40_the_chosen_city_serves_only_without_a_position() {
        val m = app.sabbaq.core.maps.MapManifest(schema = 1, build = "b", generated_at = "2026-12-01T00:00:00Z", attribution = "OSM", packs = listOf(pack("riyadh", 24.5, 46.5), pack("jeddah", 21.3, 39.0)))
        assertEquals("jeddah", app.sabbaq.core.maps.MapPacks.chosen(m, null, "jeddah")?.id)
        assertEquals("the position wins", "riyadh", app.sabbaq.core.maps.MapPacks.chosen(m, doubleArrayOf(24.7, 46.7), "jeddah")?.id)
        assertEquals(null, app.sabbaq.core.maps.MapPacks.chosen(m, null, "nowhere"))
        assertEquals(null, app.sabbaq.core.maps.MapPacks.chosen(m, null, null))
    }
}

/** #41: the named accept button deep under Jeeny's offer sheet is known from the walk down, not by asking for parents. */
class Gemini279NoParentClimbTest {
    /** A node that counts every parent() asked of the tree (each is a call to the system on a phone). */
    private class Counting(val n: FakeNode, val asked: IntArray) : UiNode {
        override val text get() = n.text
        override val description get() = n.description
        override val className get() = n.className
        override val viewId get() = n.viewId
        override val isClickable get() = n.isClickable
        override val isEnabled get() = n.isEnabled
        override val childCount get() = n.childCount
        override fun child(index: Int): UiNode? = (n.child(index) as? FakeNode)?.let { Counting(it, asked) }
        override fun parent(): UiNode? { asked[0]++; return n.parentNode?.let { Counting(it, asked) } }
        override fun bounds() = n.bounds()
        override fun findByViewId(viewId: String): List<UiNode> = n.findByViewId(viewId).map { Counting(it as FakeNode, asked) }
        override fun click() = n.click()
        override fun equals(other: Any?) = other is Counting && other.n === n
        override fun hashCode() = System.identityHashCode(n)
    }

    @Test fun n41_no_parent_is_asked_to_place_the_button_under_the_sheet() {
        var inner = FakeNode(description = "ride_offer_btn_accept", isClickable = true, rect = app.sabbaq.core.Bounds(40, 2200, 1040, 2320))
        repeat(12) { inner = FakeNode(rect = app.sabbaq.core.Bounds(0, 1200, 1080, 2400), children = listOf(inner)) }
        val sheet = FakeNode(description = "ride_offer_screen_root", rect = app.sabbaq.core.Bounds(0, 1200, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد 5 دقائق", rect = row(1300)), FakeNode(text = "25.00 ر.س", rect = row(1400)), inner))
        val asked = intArrayOf(0)
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(Counting(FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(sheet)), asked), 2400)
        assertTrue("the button under the sheet is the accept control", ride?.acceptNode != null)
        // Only the tap target's own climb (tap.climb, 3 hops) may ask; placing the button under the sheet took 13 before.
        assertTrue("parents asked: ${asked[0]}", asked[0] <= 3)
    }
}

/** #42: the foreground probe is off by default, never spins, and reads only when nothing else does. */
class Gemini279ForegroundProbeTest {
    @Test fun n42_the_probe_reads_only_a_silent_ride_app_in_front() {
        assertEquals("off by default", 0L, EnginePolicy.DEFAULT.timing.probeIntervalMs)
        assertEquals(0L, ForegroundOfferProbe.interval(0))
        assertEquals("no policy makes it spin", 45L, ForegroundOfferProbe.interval(5))
        assertTrue(ForegroundOfferProbe.due(50, 1_000, 900, rideInFront = true, readBusy = false, tapPending = false))
        assertFalse("an event came within the period", ForegroundOfferProbe.due(50, 1_000, 980, true, false, false))
        assertFalse("another app in front", ForegroundOfferProbe.due(50, 1_000, 0, false, false, false))
        assertFalse("never over a read in flight", ForegroundOfferProbe.due(50, 1_000, 0, true, true, false))
        assertFalse("never while a tap waits", ForegroundOfferProbe.due(50, 1_000, 0, true, false, true))
        assertFalse("off", ForegroundOfferProbe.due(0, 1_000, 0, true, false, false))
        val parsed = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"version":2,"body":{"schema":15,"timing":{"probe_interval_ms":60}}}""") as JsonObject)
        assertEquals(60L, parsed.getOrThrow().timing.probeIntervalMs)
        val older = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"version":2,"body":{"schema":14,"timing":{"probe_interval_ms":60}}}""") as JsonObject)
        assertTrue("a phone key of schema 15 needs schema 15", older.isFailure)
    }
}

/** #45: the draft finds the accept control by its view id or element name, and taps a card's label, not the card. */
class Gemini279ProfileDraftTest {
    private fun screen(vararg kids: FakeNode) = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = kids.toList())

    @Test fun n45_named_button_on_a_clickable_card() {
        // Jeeny 24.1.0's shape: the named button carries no word, inside a clickable card taller than a quarter of the screen.
        fun card(fare: String) = screen(FakeNode(isClickable = true, rect = app.sabbaq.core.Bounds(0, 1000, 1080, 2400), children = listOf(
            FakeNode(text = "يبعُد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "$fare ر.س", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(description = "ride_offer_btn_accept", rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280)))))
        val home = screen(FakeNode(text = "أنت متصل", rect = app.sabbaq.core.Bounds(60, 300, 1020, 360)))
        val draft = ProfileDraft.draft("jeeny", "24.9.1", listOf(card("25.50"), card("31")), listOf(home))!!
        val accept = draft["accept"] as JsonObject
        assertTrue(accept.toString(), accept.toString().contains("ride_offer_btn_accept"))
        assertEquals("label", (accept["point"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(1, (accept["climb"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
    }

    @Test fun n45_a_shared_view_id_is_the_steadiest_selector() {
        fun card(word: String) = screen(
            FakeNode(text = "12 ر.س", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(text = word, viewId = "com.ride:id/btn_accept_offer", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280)))
        // The button's word changed between the two screens (a renamed label): its id did not.
        val draft = ProfileDraft.draft("bolt", "6.3.0", listOf(card("Accept"), card("Accept ride")), emptyList())!!
        assertTrue(draft["accept"].toString(), draft["accept"].toString().contains("\"id\":\"btn_accept_offer\""))
        assertFalse("a clickable button of its own is tapped as itself", (draft["accept"] as JsonObject).containsKey("point"))
    }
}

/** #48 (audit 01 H-6): «in: accept» is the accept label node itself, never another node with the same words. */
class Gemini279InAcceptIdentityTest {
    private fun policy(profile: String) = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
        """{"version":1,"body":{"schema":5,"profiles":[$profile]}}""") as JsonObject).getOrThrow()

    @Test fun n48_a_copy_of_the_label_elsewhere_is_not_the_label() {
        val screen = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            // A banner high on the screen with the very words of the button.
            FakeNode(text = "قبول 25 ر.س", rect = app.sabbaq.core.Bounds(60, 200, 1020, 260)),
            FakeNode(text = "يبعُد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "قبول 25 ر.س", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        val profile = """{"id":"h6_probe","app":"jeeny","versions":{"from":"30.0.0","to":"30.0.0"},"mode":"live","kind":"offer",
            "when":[{"contains":"يبعد"}],"accept":{"find":[{"starts":"قبول","region":[0.8,1.0]}]},
            "price":{"find":[{"in":"accept","region":[0.0,0.3]}],"take":"currency_number","range":[1,800]},
            "minutes":{"find":[{"contains":"دقائق"}],"take":"number","range":[0,120]}}"""
        val read = RideApps.read(RideApp.JEENY, screen, 2400, EngineConfig(policy = policy(profile)), null, { 0L },
            minutesSettled = true, appVersion = "30.0.0")
        // The rule asks for the accept label high on the screen: the label is low, so no fare from the profile; the
        // banner's copy of its words was taken for it before.
        assertTrue("fare ${read?.price}", read?.price == null || read.priceSource != "profile")
    }
}

/** #49 (audit 01 M-2): a package's short arrays read as missing, not as an error that fails the package. */
class Gemini279WireArraysTest {
    @Test fun n49_short_marker_and_profile_arrays() {
        val answer = """{"api":${app.sabbaq.core.engine.remote.EngineCode.API},"ride":{"price":12.0,"minutes":3,"markers":[[5]]},"profiles":[["only_id"]]}"""
        val a = app.sabbaq.core.engine.remote.EngineCode.decodeRide(answer, emptyList())
        assertEquals(12.0, a.ride?.price ?: -1.0, 0.0)
        assertEquals("only_id" to "", a.profiles.single())
    }
}

/** #50 (audit 01 M-3): «ر س» is no currency mark: it is inside «الامير سلطان» in a real sample (501). */
class Gemini279CurrencyMarksTest {
    @Test fun n50_an_address_never_reads_as_a_fare() {
        assertEquals(null, JeenyLexicon.priceAmount("حي المحمدية - الامير سلطان فرعي 12"))
        assertEquals(25.5, JeenyLexicon.priceAmount("25.50 ر.س") ?: -1.0, 0.0)
    }
}

/** #53 (audit 01 I-2): a shadow check's one-word lexicons never evict the live one the next offer reads with. */
class Gemini279LexiconCacheTest {
    @Test fun n53_the_live_lexicon_survives_a_shadow_check() {
        val live = EngineConfig(acceptKeywordsExtra = "live_probe_word")
        val first = live.lexicon()
        assertTrue(first === live.lexicon())
        repeat(30) { i -> EngineConfig(acceptKeywordsExtra = "shadow_word_$i").lexicon() }
        assertTrue("the live lexicon is not compiled again", first === live.lexicon())
    }

    /** #41: with no screen profile the climb from the accept label to its button asks the system for no parent. */
    @Test fun n41_climb_reads_no_parent_from_the_system() {
        val asked = IntArray(1)
        class Up(val n: FakeNode) : UiNode by n {
            override fun child(index: Int): UiNode? = n.child(index)?.let { Up(it as FakeNode) }
            override fun parent(): UiNode? = n.parent()?.let { asked[0]++; Up(it as FakeNode) }
        }
        val card = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "25.50 ر.س", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280), children = listOf(
                FakeNode(text = "قبول العرض", rect = app.sabbaq.core.Bounds(80, 2150, 1000, 2260))))))
        val ride = RideApps.read(RideApp.JEENY, Up(card), 2400, EngineConfig(), null, { 0L }, minutesSettled = true, appVersion = "24.1.0")
        org.junit.Assert.assertNotNull("an offer", ride?.acceptNode)
        org.junit.Assert.assertTrue("the tap goes to the live node", ride?.acceptNode !is SnapshotNode)
        org.junit.Assert.assertEquals("parents asked of the system", 0, asked[0])
    }

    /** #98: «Online payment» on a card is no status line; Jeeny's own status still is. */
    @Test fun n98_online_payment_never_ends_the_offer() {
        assertTrue(JeenyScreenReader.onlineLine(true, "You're online"))
        assertTrue(JeenyScreenReader.onlineLine(true, "أنت متصل"))
        assertFalse(JeenyScreenReader.onlineLine(true, "Online payment"))
        assertFalse(JeenyScreenReader.onlineLine(true, "دفع online"))
        var top = 1200
        fun line(t: String) = FakeNode(text = t, rect = app.sabbaq.core.Bounds(60, top, 1020, top + 60).also { top += 80 })
        val root = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(line("Online payment"), line("يبعد 4 دقائق"),
            line("⃁ 25.50"), line("حي النرجس"), FakeNode(text = "قبول", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        org.junit.Assert.assertNotNull("the offer under «Online payment» is read", JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)?.acceptNode)
    }

    /** #99: a bonus deeper than the button the walk ends on is still added to the fare. */
    @Test fun n99_a_deep_bonus_is_added_before_the_walk_ends() {
        fun at(t: String, y: Int, kids: List<FakeNode> = emptyList()) = FakeNode(text = t.ifEmpty { null }, rect = app.sabbaq.core.Bounds(60, y, 1020, y + 60), children = kids)
        val row = FakeNode(rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1500), children = listOf(
            at("ستربح ⃁ 12.75", 1400), FakeNode(rect = app.sabbaq.core.Bounds(600, 1440, 1020, 1500), children = listOf(at("⃁ 5.31 مكافأة", 1440)))))
        val root = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            at("يبعد 4 دقائق", 1300), row, at("حي النرجس", 1600), at("حي الياسمين", 1700),
            FakeNode(text = "قبول العرض", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        assertEquals(12.75 + 5.31, ride?.price ?: 0.0, 0.001)
    }

    /** #99: the button beside «رفض» is sized against it, never a whole row and never another reject. */
    @Test fun n99_beside_reject_is_a_button_not_a_row() {
        val reject = FakeNode(text = "رفض", isClickable = true, rect = app.sabbaq.core.Bounds(560, 2136, 1020, 2280))
        // Tall and right beside «رفض» (gap 20 px against the button's 40): the old fixed 50×30 px rule took it.
        val rowCard = FakeNode(isClickable = true, rect = app.sabbaq.core.Bounds(0, 1990, 540, 2430))
        val accept = FakeNode(isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 520, 2280))
        val root = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "⃁ 25.50", rect = app.sabbaq.core.Bounds(60, 1400, 1020, 1460)),
            FakeNode(text = "حي النرجس", rect = app.sabbaq.core.Bounds(60, 1500, 1020, 1560)), rowCard, accept, reject))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)
        org.junit.Assert.assertSame("the button, not the tall card", accept, ride?.acceptNode)
    }

    /** #100: the English «Accept» is an accept word for Bolt and Petra, and the dinar a currency for Bolt. */
    @Test fun n100_english_accept_and_the_dinar() {
        assertTrue("accept" in BoltScreenReader.ACCEPT_WORDS && "accept" in PetraScreenReader.ACCEPT_WORDS)
        assertTrue(BoltScreenReader.PRICE.found("2.75 JOD"))
        assertTrue(BoltScreenReader.PRICE.found("3 د.أ"))
        assertFalse(BoltScreenReader.PRICE.found("Jodhpur 5"))
    }

    /** #101: with «three_valued_or» an unread fare no longer accepts under «or» an offer whose read time fails. */
    @Test fun n101_three_valued_or_is_a_switch_off_by_default() {
        val ride = ParsedRide(price = null, minutes = 20)
        val cfg = EngineConfig(priceEnabled = true, minPrice = 25.0, timeEnabled = true, maxTime = 6, logicMode = LogicMode.OR)
        assertTrue("rule 1.5 as set on 2026-11-13: the unread fare passes", DecisionEngine.decide(ride, cfg).accept)
        val on = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"version":5,"body":{"schema":15,"decision":{"three_valued_or":true}}}""") as JsonObject).getOrThrow()
        assertFalse("the read time fails and the unread fare sits out", DecisionEngine.decide(ride, cfg.copy(policy = on)).accept)
        assertTrue("a read fare that passes still accepts", DecisionEngine.decide(ParsedRide(price = 30.0, minutes = 20), cfg.copy(policy = on)).accept)
        assertTrue("no read check left: the offer passes (a screen with nothing read is no offer, no_ride_data_detected)",
            DecisionEngine.decide(ParsedRide(price = null, minutes = 20), cfg.copy(policy = on, timeEnabled = false)).accept)
        val old = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"version":5,"body":{"schema":14,"decision":{"three_valued_or":true}}}""") as JsonObject)
        assertTrue("a schema-14 policy may not use it", old.isFailure)
    }

    /** #102: presentation forms read as letters; alef, taa marbuta and alef maqsura compared as one form. */
    @Test fun n102_arabic_as_one_form() {
        val airport = "ﺍﻟﻤﻄﺎﺭ"
        assertEquals("المطار", ArabicNormalizer.letters(airport))
        assertEquals("لا", ArabicNormalizer.letters("ﻻ"))
        assertEquals(ArabicNormalizer.unify("الغاء الرحله"), ArabicNormalizer.unify("إلغاء الرحلة"))
        assertEquals("المطار", DecisionEngine.fold(airport))
        assertEquals("plain text is not copied", "abc", ArabicNormalizer.letters("abc"))
    }

    /** #103: a profile's «word» matches whole words only, and its «bonus» is added to the fare it reads (schema 16). */
    @Test fun n103_profile_word_and_bonus() {
        assertTrue(ScreenProfiles.wholeWord("25 sar", "sar"))
        assertFalse(ScreenProfiles.wholeWord("al ansar", "sar"))
        val card = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "Al Ansar", rect = app.sabbaq.core.Bounds(60, 1200, 1020, 1260)),
            FakeNode(text = "25.50 SAR", rect = app.sabbaq.core.Bounds(60, 1300, 1020, 1360)),
            FakeNode(text = "⃁ 5.00 مكافأة", rect = app.sabbaq.core.Bounds(60, 1360, 1020, 1420)),
            FakeNode(text = "يبعد 4 دقائق", rect = app.sabbaq.core.Bounds(60, 1450, 1020, 1510)),
            FakeNode(text = "قبول العرض", isClickable = true, rect = app.sabbaq.core.Bounds(60, 2136, 1020, 2280))))
        val profile = """{"version":7,"body":{"schema":16,"profiles":[{"id":"p16","app":"jeeny","mode":"live","kind":"offer",
            "when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]},
            "price":{"find":[{"word":"sar"}],"take":"currency_number","range":[1,800]},
            "bonus":{"find":[{"contains":"مكافأة"}],"take":"currency_number","range":[0.1,800]},
            "minutes":{"find":[{"contains":"يبعد"}],"take":"number","range":[0,120]}}]}}"""
        val policy = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(profile) as JsonObject).getOrThrow()
        val ride = RideApps.read(RideApp.JEENY, card, 2400, EngineConfig(policy = policy), null, { 0L }, minutesSettled = true, appVersion = "24.1.0")
        assertEquals(30.5, ride?.price ?: 0.0, 0.001)
        val old = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement(profile.replace("\"schema\":16", "\"schema\":15")) as JsonObject)
        assertTrue("a schema-15 policy may not use them", old.isFailure)
    }

    /** #104: a street's points set how far the destination may be from the point chosen. */
    @Test fun n104_a_long_street_is_as_uncertain_as_its_length() {
        val road = (0..10).map { doubleArrayOf(24.70 + it * 0.005, 46.67) }
        val spread = app.sabbaq.core.engine.zones.PoiIndex.spreadM(road)
        assertTrue("about 2.8 km: $spread", spread in 2_500.0..3_000.0)
        assertEquals(0.0, app.sabbaq.core.engine.zones.PoiIndex.spreadM(listOf(doubleArrayOf(24.7, 46.67))), 0.0)
    }

    /** #105: Jeeny 24.1's named offer sheet is an offer signal by itself. */
    @Test fun n105_named_offer_sheet_wakes_the_read() {
        assertTrue(OfferSignal.WORDS.any { it in "ride_offer_screen_root" })
        assertTrue(EnginePolicy.DEFAULT.list("host.offer_signal").contains("ride_offer_btn_accept"))
    }

    /** #106: a route far from a zone is not crossed with its edges; one that crosses it still is. */
    @Test fun n106_route_box_check_keeps_the_answer() {
        val zone = """[{"name":"z","active":true,"points":[[24.70,46.60],[24.70,46.70],[24.80,46.70],[24.80,46.60]]}]"""
        assertTrue(app.sabbaq.core.engine.zones.ZoneGeo.routeCrossesZone(zone, listOf(doubleArrayOf(24.75, 46.50), doubleArrayOf(24.75, 46.80))))
        assertFalse(app.sabbaq.core.engine.zones.ZoneGeo.routeCrossesZone(zone, listOf(doubleArrayOf(25.0, 46.50), doubleArrayOf(25.0, 46.80))))
    }

    /** #110: the orientation goes on ABS_MT_ORIENTATION (52), and a lost touch can be lifted. */
    @Test fun n110_orientation_code_and_release() {
        val panel = RootTap.panel("ABS_MT_POSITION_X : value 0, min 0, max 1079\nABS_MT_POSITION_Y : value 0, min 0, max 2399", 1080, 2400, 0)
        val lines = if (panel == null) emptyList() else RootTap.commands("/dev/input/event3", 500, 2200, 400, 120, false, panel, { 0.5 }, { a, _ -> a })
        assertTrue(lines.isEmpty() || lines.any { it.contains(" 3 52 ") } && lines.none { it.contains(" 3 8 ") })
        assertEquals(4, RootTap.release("/dev/input/event3").size)
        assertTrue(RootTap.release("/dev/input/event3; reboot").isEmpty())
    }

    /** #114: five read misses after the last confirmed accept are named, not hidden under «working». */
    @Test fun n114_misses_after_an_accept_are_named() {
        val base = FunnelSnapshot(mapOf("confirm" to 1, "event" to 9, "miss:no_accept" to 6), true, 1_000L, 0L, null, 500L,
            lastConfirmedAtMs = 500L, lastUnconfirmedAtMs = 0L)
        assertEquals("working", AcceptanceFunnel.diagnose(base, 2_000L).code)
        assertEquals("offer_not_read", AcceptanceFunnel.diagnose(base.copy(missesSinceConfirm = 6), 2_000L).code)
    }

    /** #272: a trip ends after 90 seconds of trip screens and a screen that is no trip; a glance is no trip. */
    @Test fun n272_trip_end() {
        val t = TripLifecycle()
        t.tripScreen(0L); t.tripScreen(60_000L)
        assertFalse("a minute is a glance", t.otherScreen(61_000L))
        t.tripScreen(100_000L); t.tripScreen(200_000L)
        assertTrue(t.otherScreen(205_000L))
        assertFalse("said once", t.otherScreen(206_000L))
        t.tripScreen(300_000L); t.tripScreen(400_000L)
        assertFalse("ended long ago", t.otherScreen(400_000L + TripLifecycle.STALE_MS + 1))
    }

    /** #276: a dismissal holds six hours; one step loosens only the limits that are on. */
    @Test fun n276_rescue_cooldown_and_relax() {
        val r = app.sabbaq.core.FirstWinRescue
        assertTrue(r.cooling(1_000L, 1_000L + 5 * 3_600_000L))
        assertFalse(r.cooling(1_000L, 1_000L + 6 * 3_600_000L))
        assertFalse(r.cooling(0L, 5L))
        val c = EngineConfig(priceEnabled = true, minPrice = 20.0, timeEnabled = true, maxTime = 59)
        val loose = r.relaxed(c)
        assertEquals(16.0, loose.minPrice, 0.0)
        assertEquals(60, loose.maxTime)
        assertEquals("a limit that is off is left", 20.0, r.relaxed(c.copy(priceEnabled = false)).minPrice, 0.0)
    }

    /** #275: the share suggestion waits 30 minutes and 2 accepts, once a day. */
    @Test fun n275_share_suggestion() {
        val e = app.sabbaq.core.DailyEarnings
        val start = 1_000L
        assertFalse(e.shareDue(start, start + 29 * 60_000L, 3, null, "2026-12-02"))
        assertFalse(e.shareDue(start, start + 31 * 60_000L, 1, null, "2026-12-02"))
        assertTrue(e.shareDue(start, start + 31 * 60_000L, 2, "2026-12-01", "2026-12-02"))
        assertFalse("once a day", e.shareDue(start, start + 31 * 60_000L, 2, "2026-12-02", "2026-12-02"))
    }

    /** #271: each milestone is said once; the pace waits ten minutes and gives the minutes left. */
    @Test fun n271_daily_milestones_and_pace() {
        val e = app.sabbaq.core.DailyEarnings
        assertEquals(listOf(50, 80), e.crossed(40.0, 85.0, 100.0, emptySet()))
        assertEquals("said already", listOf(80), e.crossed(40.0, 85.0, 100.0, setOf(50)))
        assertEquals(listOf(100), e.crossed(95.0, 100.0, 100.0, setOf(50, 80)))
        assertEquals("no goal, nothing said", emptyList<Int>(), e.crossed(0.0, 100.0, 0.0, emptySet()))
        assertEquals(null, e.pace(30.0, 1_000L, 1_000L + 9 * 60_000L, 100.0))
        val p = e.pace(30.0, 1_000L, 1_000L + 30 * 60_000L, 120.0)!!
        assertEquals(60.0, p.perHour, 0.001)
        assertEquals(90, p.minutesToGoal)
        assertEquals("reached, no minutes left", null, e.pace(130.0, 1_000L, 1_000L + 60 * 60_000L, 120.0)!!.minutesToGoal)
    }

    /** #270: a run of a shift has its own key; a change waits for a tap's answer 1.5 s at most; limits changed are seen. */
    @Test fun n270_shift_runs_holds_and_edits() {
        val night = Shift("ليل", listOf(5), start = 22 * 60, end = 6 * 60, minPrice = 20.0)
        assertEquals("ليل@100", ShiftSchedule.runKey(night, 100, 5, 23 * 60))
        assertEquals("past midnight it is the run that started the day before", "ليل@100", ShiftSchedule.runKey(night, 101, 6, 60))
        assertEquals("ليل@107", ShiftSchedule.runKey(night, 107, 5, 22 * 60 + 5))
        val day = Shift("نهار", listOf(1, 2, 3, 4, 5, 6, 7), start = 8 * 60, end = 16 * 60)
        assertEquals(day, ShiftSchedule.held(null, day, 1_000, 1_000 + 2_000, tapPending = true))
        assertEquals("held under a tap", null, ShiftSchedule.held(null, day, 1_000, 1_500, tapPending = true))
        assertEquals(day, ShiftSchedule.held(null, day, 1_000, 1_500, tapPending = false))
        val c = EngineConfig(priceEnabled = true, minPrice = 10.0)
        assertTrue(ShiftSchedule.limitsChanged(c, c.copy(minPrice = 12.0)))
        assertFalse(ShiftSchedule.limitsChanged(c, c.copy(turboModeEnabled = true)))
    }

    /** #269: a trip earning past the rescue line passes the fare and time limits, never an exclusion; no trip, no rescue. */
    @Test fun n269_high_yield_rescue() {
        val btn = Gemini279CoreTest.Btn()
        val strict = EngineConfig(priceEnabled = true, minPrice = 30.0, timeEnabled = true, maxTime = 5, highYieldRescueHourly = 80.0)
        // 20 SAR for a 10-minute trip and a 6-minute way: 75/hour - below the line; 12 minutes in all: 100/hour.
        val below = ParsedRide(price = 20.0, minutes = 6, tripMinutes = 10, acceptNode = btn)
        val above = ParsedRide(price = 20.0, minutes = 2, tripMinutes = 10, acceptNode = btn)
        assertFalse(DecisionEngine.decide(below, strict).accept)
        assertTrue("rescued past the fare limit", DecisionEngine.decide(above, strict).accept)
        assertFalse("off at 0", DecisionEngine.decide(above, strict.copy(highYieldRescueHourly = 0.0)).accept)
        assertFalse("no trip minutes, no rescue", DecisionEngine.decide(above.copy(tripMinutes = null), strict).accept)
        val excluded = strict.copy(destHomeMode = DestinationMode.EXCLUDE, destExcludeEnabled = true, destExcludeKeywords = "المطار")
        assertFalse("never past an exclusion", DecisionEngine.decide(above.copy(destination = "مطار الملك خالد", addresses = listOf("حي النخيل", "المطار")), excluded).accept)
    }

    /** #262: a list prepared once and the same decisions; folding gives the very text back when nothing changes. */
    @Test fun n262_prepared_lists_and_fast_folding() {
        val set = CompiledKeywordSet.of("المطار، Al-Olaya; مستشفى")
        assertTrue("the same list text is prepared once", set === CompiledKeywordSet.of("المطار، Al-Olaya; مستشفى"))
        assertEquals(listOf("المطار", "al-olaya", "مستشفي"), set.words)
        for (address in listOf("طريق المطار، الرياض", "al olaya st", "Mall, Riyadh", "مستشفى الحبيب"))
            assertEquals(address, DecisionEngine.keywordHit(DecisionEngine.fold(address), set.words), DecisionEngine.keywordHit(DecisionEngine.fold(address), set))
        val folded = "king fahd rd, riyadh"
        assertTrue("an address already folded comes back as itself", DecisionEngine.fold(folded) === folded)
        for (raw in listOf("  Al-Olaya  ", "طريق ٢ الملك", "مدرسة\u200f الأمل", "KING FAHD", "a  b", "ﺍﻟﻤﻄﺎﺭ", "ok", "مستشفى"))
            assertEquals(raw, DecisionEngine.foldLetters(ArabicNormalizer.letters(raw)), DecisionEngine.fold(raw))
    }

    /** #259: a web page's text for reading on the phone. */
    @Test fun n259_html_to_text() {
        val html = "<html><head><title>x</title><style>p{}</style></head><body><h1>Privacy</h1><script>var a=1</script>" +
            "<p>We keep &amp; protect&nbsp;data &#1587;&#x628;.</p><ul><li>One</li><li>Two</li></ul></body></html>"
        assertEquals("Privacy\nWe keep & protect data سب.\nOne\nTwo", app.sabbaq.core.HtmlText.plain(html))
    }

    /** #247: an unconfirmed tap's cause from the screen, and the destination the log keeps. */
    @Test fun n247_unconfirmed_causes_and_the_destination_kept() {
        val p = EnginePolicy.DEFAULT
        val withButton: UiNode = Gemini279CoreTest.Btn()
        assertEquals(UnconfirmedCause.GESTURE_REFUSED, UnconfirmedCause.of(true, true, withButton, true, p))
        assertEquals(UnconfirmedCause.WINDOW_CHANGED, UnconfirmedCause.of(true, false, withButton, false, p))
        assertEquals(UnconfirmedCause.CLICK_NO_OP, UnconfirmedCause.of(true, false, withButton, true, p))
        assertEquals(UnconfirmedCause.BUTTON_MISSING, UnconfirmedCause.of(true, false, null, true, p))
        assertEquals(UnconfirmedCause.OFFER_DISAPPEARED, UnconfirmedCause.of(false, false, null, true, p))

        assertEquals("السلامة، جدة", DestinationMask.of("Bosna Grill 12345، شارع الأمير ماجد 4521، السلامة، جدة"))
        assertEquals("the area only, never the exact address", null, DestinationMask.of("  ، "))
        assertEquals("حي العليا", DestinationMask.of("حي العليا"))
        assertFalse(DestinationMask.of("8FVC9G8F+6X Riyadh, Al Olaya, Riyadh")!!.contains("+"))
    }

    /** #246: the diagnosis carries the district the engine placed the destination in, for the map to draw it. */
    @Test fun n246_the_diagnosis_carries_the_district() {
        fun square(lat: Double, lng: Double, d: Double) =
            listOf(doubleArrayOf(lat, lng), doubleArrayOf(lat, lng + d), doubleArrayOf(lat + d, lng + d), doubleArrayOf(lat + d, lng))
        val salamah = app.sabbaq.core.engine.zones.CityIndex.District("السلامة", 10, square(21.58, 39.14, 0.02), listOf("As Salamah"))
        val cfg = EngineConfig(destExcludeZonesEnabled = true,
            destExcludeZonesJson = "[{\"name\":\"far\",\"points\":[[21.80,39.40],[21.80,39.42],[21.82,39.42]]}]")
        val report = app.sabbaq.core.engine.zones.ZoneDiagnosis.diagnose(cfg, "Bosna Grill, As Salamah", null, null,
            doubleArrayOf(21.59, 39.15), listOf(salamah))
        assertTrue("the district's corners come with the report", report.area?.size == 4)
        assertEquals(app.sabbaq.core.engine.zones.ZoneDiagnosis.Where.CLEAR, report.where)
    }

    /** #245: the way home is drawn and counted by the engine's own rule, and warmed. */
    @Test fun n245_the_way_home_cone_and_its_warming() {
        val g = app.sabbaq.core.engine.zones.ZoneGeo
        // Driver in Riyadh, home 10 km due north.
        val home = g.destinationPoint(24.70, 46.70, 0.0, 10.0)
        assertEquals(10.0, g.haversineKm(24.70, 46.70, home[0], home[1]), 0.05)
        val cone = g.directionCone(24.70, 46.70, home[0], home[1], 30.0, 15.0)
        assertTrue(cone.size >= 4)
        // Every arc corner lies within the angle of the home bearing, by the engine's rule; the driver is the first point.
        cone.drop(1).forEach { p -> assertTrue(g.sameDirection(24.70, 46.70, p[0], p[1], home[0], home[1], 30.001)) }
        assertTrue(g.directionCone(24.70, 46.70, 24.70, 46.70, 30.0, 15.0).isEmpty())
        val north = listOf(g.destinationPoint(24.70, 46.70, 0.0, 3.0), g.destinationPoint(24.70, 46.70, 5.0, 4.0), g.destinationPoint(24.70, 46.70, 355.0, 4.0))
        val south = listOf(g.destinationPoint(24.70, 46.70, 180.0, 3.0), g.destinationPoint(24.70, 46.70, 175.0, 4.0), g.destinationPoint(24.70, 46.70, 185.0, 4.0))
        assertEquals(1, g.onTheWayCount(24.70, 46.70, home[0], home[1], 30.0, listOf(north, south)))
        assertEquals("a wide angle takes both", 2, g.onTheWayCount(24.70, 46.70, home[0], home[1], 180.0, listOf(north, south)))

        val w = app.sabbaq.core.engine.zones.ZoneCacheWarm
        assertEquals("[]", w.corridorZones(EngineConfig()))
        val smart = EngineConfig(smartDestActive = true, smartDestLat = home[0], smartDestLng = home[1])
        assertEquals("the way home is warmed", 1, g.polygons(w.corridorZones(smart)).size)
        assertEquals("named for the phone's own files only", w.HOME_WAY, g.polygons(w.corridorZones(smart)).single().name)
        assertEquals("[]", w.corridorZones(smart.copy(smartDestActive = false)))
    }
}

/** Gemini 279 #133 and #269: Bolt's and Petra's shadow entries go into their policy lists; the trip length off Jeeny's card. */
class Gemini279LearningAndTripTest {
    @Test fun n133_ride_app_entry_lands_in_its_policy_list() {
        val base = EngineConfig()
        val withWord = ShadowCheck.withListEntry(base, "bolt.accept_words", "Take ride")
        assertTrue(withWord.policy.list("bolt.accept_words").contains("Take ride"))
        assertFalse("the built-in list is untouched", base.policy.list("bolt.accept_words").contains("Take ride"))
        val withId = ShadowCheck.withListEntry(withWord, "petra.accept_ids", "btn_take")
        assertTrue("entries add up", withId.policy.list("bolt.accept_words").contains("Take ride") && withId.policy.list("petra.accept_ids").contains("btn_take"))
        assertEquals(listOf('b', 'x', 'p', 'y'), ShadowCheck.RIDE_APP_LISTS.values.toList())
    }

    @Test fun n133_no_entries_no_hits() {
        val shadow = app.sabbaq.core.SharedLexicon(version = 3)
        assertTrue(ShadowCheck.rideAppHits(RideApp.BOLT, EngineConfig(), shadow, notOffer = false) { error("never read") }.isEmpty())
        assertTrue("Jeeny has no ride-app lists", ShadowCheck.rideAppHits(RideApp.JEENY,
            EngineConfig(), shadow.copy(rideApp = mapOf("bolt.accept_words" to listOf("x"))), notOffer = false) { error("never read") }.isEmpty())
    }

    @Test fun n133_a_hit_reports_its_letter_and_index() {
        val shadow = app.sabbaq.core.SharedLexicon(version = 4, rideApp = mapOf("petra.accept_words" to listOf("nope", "خذها")))
        val btn = Gemini279CoreTest.Btn()
        val hits = ShadowCheck.rideAppHits(RideApp.PETRA, EngineConfig(), shadow, notOffer = false) { cfg ->
            if (cfg.policy.list("petra.accept_words").contains("خذها")) ParsedRide(price = 9.0, minutes = 4, acceptNode = btn) else null
        }
        assertEquals(listOf("shadow_hit:4:p1"), hits.map { it.reason })
        assertEquals("lv=4,c=p,i=1", hits.single().detail)
    }

    @Test fun n269_trip_length_off_a_jeeny_card() {
        fun row(top: Int) = app.sabbaq.core.Bounds(0, top, 1080, top + 60)
        val card = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "مدة الرحلة", rect = app.sabbaq.core.Bounds(0, 1500, 500, 1560)),
            FakeNode(text = "18 دقيقة · 9.5 كم", rect = app.sabbaq.core.Bounds(540, 1505, 1080, 1555)),
            FakeNode(text = "يبعُد 4 دقائق", rect = row(1300))))
        val ride = ParsedRide(price = 30.0, minutes = 4, acceptNode = Gemini279CoreTest.Btn())
        val on = EngineConfig(profitOn = true, minHourlyRate = 40.0)
        val read = TripLength.fill(ride, card, on)
        assertEquals(18, read.tripMinutes)
        assertEquals(9.5, read.tripKm!!, 0.001)
        assertTrue("no condition needs it: nothing walked", TripLength.fill(ride, card, EngineConfig()) === ride)
        val noRow = FakeNode(rect = app.sabbaq.core.Bounds(0, 0, 1080, 2400), children = listOf(FakeNode(text = "يبعُد 4 دقائق", rect = row(1300))))
        assertEquals("a card without the row leaves the trip unknown", null, TripLength.fill(ride, noRow, on).tripMinutes)
    }
}
