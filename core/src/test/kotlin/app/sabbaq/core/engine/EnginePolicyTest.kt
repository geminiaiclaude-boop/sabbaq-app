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
 * The administration's engine policy (0031): what it may change without an app update, what it
 * may not, and that the readers and the flow actually follow it.
 */
class EnginePolicyTest {
    private fun parse(body: String, version: Int = 3): Result<EnginePolicy> =
        EnginePolicy.parse(Json.parseToJsonElement("""{"version":$version,"body":$body}""") as JsonObject)

    private fun policy(body: String) = parse(body).getOrThrow()

    private fun errors(body: String, version: Int = 3): List<String> =
        (parse(body, version).exceptionOrNull() as EnginePolicy.Invalid).errors

    @Test fun no_policy_is_the_reference_engine_word_for_word() {
        val p = EnginePolicy.DEFAULT
        assertEquals(JeenyLexicon.ACCEPT, p.list("jeeny.accept"))
        assertEquals(BoltScreenReader.ACCEPT_IDS, p.list("bolt.accept_ids"))
        assertEquals(listOf(50L, 150L, 400L), p.timing.rereadDelaysMs)
        assertEquals(OfferFlow.POST_ACCEPT_TIMEOUT_MS, p.timing.postAcceptTimeoutMs)
        assertEquals(OfferFlow.WATCHDOG_MS, p.timing.watchdogMs)
        assertEquals(OfferFlow.SAME_RIDE_COOLDOWN_MS, p.timing.sameRideCooldownMs)
        assertEquals(OfferFlow.POST_CLICK_SUPPRESS_MS, p.timing.postClickSuppressMs)
        assertEquals(OfferFlow.GLOBAL_CLICK_COOLDOWN_MS, p.timing.globalClickCooldownMs)
        assertEquals(OfferFlow.LATE_CAPTURE_DELAY_MS, p.timing.lateCaptureDelayMs)
        assertEquals(OfferFlow.TURBO_SAME_OFFER_MS, p.timing.turboSameOfferMs)
        assertEquals("ep0", p.tag)
    }

    @Test fun a_full_policy_parses() {
        val p = policy("""{"schema":1,"lists":{"jeeny.accept":{"add":["خذها"],"remove":["take"]},"petra.accept_ids":{"add":["accept_btn"]}},
            "timing":{"reread_delays_ms":[100,300,700],"post_accept_timeout_ms":8000},"switches":{"root_tap":false}}""")
        assertEquals(3, p.version)
        assertTrue("خذها" in p.list("jeeny.accept"))
        assertFalse("take" in p.list("jeeny.accept"))
        assertEquals(listOf("accept_button", "accept_btn"), p.list("petra.accept_ids"))
        assertEquals(listOf(100L, 300L, 700L), p.timing.rereadDelaysMs)
        assertEquals(8250L, p.timing.watchdogMs)
        assertFalse(p.switches.rootTap)
        assertTrue(p.switches.turbo)
        assertEquals("ep3", p.tag)
    }

    @Test fun anything_unknown_or_out_of_bounds_refuses_the_whole_policy() {
        assertTrue("unknown_list:jeeny.acept" in errors("""{"lists":{"jeeny.acept":{"add":["x"]}}}"""))
        assertTrue("unknown:list" in errors("""{"list":{}}"""))
        assertTrue("unknown_switch:rooot" in errors("""{"switches":{"rooot":false}}"""))
        assertTrue("unknown_timing:speed" in errors("""{"timing":{"speed":1}}"""))
        assertTrue("timing:post_accept_timeout_ms" in errors("""{"timing":{"post_accept_timeout_ms":100}}"""))
        assertTrue("timing:post_accept_timeout_ms" in errors("""{"timing":{"post_accept_timeout_ms":"8000"}}"""))
        assertTrue("timing:reread_delays_ms" in errors("""{"timing":{"reread_delays_ms":[100,200,300,400]}}"""))
        assertTrue("timing:reread_delays_ms" in errors("""{"timing":{"reread_delays_ms":[10]}}"""))
        assertTrue("switch:turbo" in errors("""{"switches":{"turbo":"off"}}"""))
        assertTrue("entry:petra.accept_ids" in errors("""{"lists":{"petra.accept_ids":{"add":["accept button"]}}}"""))
        assertTrue("entry:jeeny.accept" in errors("""{"lists":{"jeeny.accept":{"add":["${"x".repeat(41)}"]}}}"""))
        assertTrue("list:jeeny.accept" in errors("""{"lists":{"jeeny.accept":{"add":[${(1..61).joinToString(",") { "\"w$it\"" }}]}}}"""))
        assertTrue("version" in errors("""{}""", version = 0))
        assertTrue("schema" in errors("""{"schema":${EnginePolicy.SCHEMA + 1}}"""))
    }

    @Test fun a_reader_can_never_be_left_without_words() {
        val all = JeenyLexicon.STRONG_ACCEPT.joinToString(",") { "\"$it\"" }
        assertTrue("empty:jeeny.strong_accept" in errors("""{"lists":{"jeeny.strong_accept":{"remove":[$all]}}}"""))
    }

    private fun renamedButtonScreen(): Pair<FakeNode, FakeNode> {
        val button = FakeNode(text = "خذها", className = "android.widget.Button", isClickable = true, rect = Bounds(80, 2180, 1000, 2310))
        return FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = row(1400)),
            FakeNode(text = "⃁ 25.50", rect = row(1500)),
            button,
        )) to button
    }

    @Test fun a_renamed_jeeny_button_is_fixed_by_publishing_its_word() {
        val (root, button) = renamedButtonScreen()
        assertNull("the built-in words miss it", JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400)?.acceptNode)
        val fixed = EngineConfig(policy = policy("""{"lists":{"jeeny.accept":{"add":["خذها"]}}}"""))
        assertSame(button, JeenyScreenReader(fixed) { 0L }.read(root, 2400)!!.acceptNode)
    }

    @Test fun a_new_trip_phrase_turns_a_screen_into_a_trip() {
        val (root, _) = renamedButtonScreen()
        val p = policy("""{"lists":{"jeeny.accept":{"add":["خذها"]},"jeeny.active_ride":{"add":["خذها"]}}}""")
        assertTrue(JeenyScreenReader(EngineConfig(policy = p)) { 0L }.read(root, 2400)!!.isActiveRide)
    }

    @Test fun a_renamed_petra_id_is_fixed_by_publishing_the_id() {
        val accept = FakeNode(text = "موافق", viewId = "com.PetraRide_Captain:id/accept_btn", isClickable = true, rect = Bounds(560, 2150, 1020, 2300))
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "1.68 د.أ", viewId = "com.PetraRide_Captain:id/trip_price", rect = row(1300)),
            FakeNode(text = "3.95 دقيقة", viewId = "com.PetraRide_Captain:id/pickup_eta", rect = row(1400)),
            FakeNode(text = "رفض", viewId = "com.PetraRide_Captain:id/decline_btn", isClickable = true, rect = Bounds(60, 2150, 500, 2300)),
            accept,
        ))
        assertNull(PetraScreenReader().read(root, 2400))
        val p = policy("""{"lists":{"petra.accept_ids":{"add":["accept_btn"]},"petra.reject_ids":{"add":["decline_btn"]},
            "petra.price_ids":{"add":["trip_price"]},"petra.time_ids":{"add":["pickup_eta"]}}}""")
        val ride = PetraScreenReader(p).read(root, 2400)
        assertNotNull(ride)
        assertSame(accept, ride!!.acceptNode)
        assertEquals(1.68, ride.price!!, 1e-9)
        assertEquals(4, ride.minutes)
    }

    @Test fun the_flow_follows_the_published_timings() {
        var now = 10_000L
        fun offer() = ParsedRide(price = 20.0, minutes = 4, acceptNode = FakeNode(text = "قبول", rect = Bounds(0, 0, 10, 10)),
            addressAmbiguous = true, clickX = 540, clickY = 2200)
        fun run(cfg: EngineConfig): FlowAction {
            val flow = OfferFlow({ now })
            now = 10_000L
            flow.onFrame(offer(), cfg, true, true, 10, now, { PostAcceptOutcome.Inconclusive }) { }
            now += 1200
            return flow.onFrame(offer(), cfg, true, true, 10, now, { PostAcceptOutcome.Inconclusive }) { }
        }
        assertEquals(FlowAction.Idle("post_click_suppressed"), run(EngineConfig()))
        val quick = EngineConfig(policy = policy("""{"timing":{"post_click_suppress_ms":1000,"same_ride_cooldown_ms":500}}"""))
        assertTrue(run(quick) is FlowAction.Tap)
    }

    @Test fun switches_turn_a_fallback_off() {
        // The accept found beside the reject button (an icon-only accept) is a fallback the policy can switch off.
        val icon = FakeNode(className = "android.widget.ImageView", isClickable = true, rect = Bounds(600, 2150, 1000, 2300))
        val root = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = row(1300)),
            FakeNode(text = "⃁ 25.50", rect = row(1400)),
            FakeNode(text = "حي النرجس، الرياض", rect = row(1500)),
            FakeNode(text = "رفض", isClickable = true, rect = Bounds(80, 2150, 520, 2300)),
            icon,
        ))
        assertSame(icon, JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400, collectAddresses = true)?.acceptNode)
        val off = EngineConfig(policy = policy("""{"switches":{"beside_reject_fallback":false}}"""))
        assertNull(JeenyScreenReader(off) { 0L }.read(root, 2400, collectAddresses = true)?.acceptNode)
    }

    @Test fun samples_keep_new_labels_but_never_address_like_words() {
        val p = policy("""{"lists":{"jeeny.accept":{"add":["خذها"]},"jeeny.noise":{"add":["حي الملقا"]}}}""")
        assertEquals(listOf("خذها"), p.samplerWords)
    }

    @Test fun the_compiled_lexicon_is_reused_until_the_policy_changes() {
        val cfg = EngineConfig()
        assertSame(cfg.lexicon(), cfg.copy(minPrice = 5.0).lexicon())
        val p = policy("""{"lists":{"jeeny.accept":{"add":["خذها"]}}}""")
        assertFalse(cfg.lexicon() === cfg.copy(policy = p).lexicon())
    }
}
