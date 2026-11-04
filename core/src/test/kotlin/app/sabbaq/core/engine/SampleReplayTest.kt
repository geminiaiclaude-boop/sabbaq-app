package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A redacted sample, read again on the administrator's phone, gives what the live screen gave,
 * so a draft engine policy can be tried on the field's screens before any phone gets it.
 */
class SampleReplayTest {
    private fun replayOf(root: FakeNode): SampleReplay.Node {
        val sample = ScreenSampler.capture(root, ScreenSampler.vocabulary())
        val nodes = sample.nodes.map { n ->
            SampleReplay.Node(n.text, n.className, n.viewId, n.clickable, n.enabled, Bounds(n.bounds[0], n.bounds[1], n.bounds[2], n.bounds[3]), n.depth)
        }
        return SampleReplay.tree(nodes)!!
    }

    private fun card(buttonText: String): FakeNode {
        val label = FakeNode(text = buttonText, className = "android.widget.Button", isClickable = true, rect = Bounds(100, 2200, 980, 2290))
        val frame = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(80, 2180, 1000, 2310), children = listOf(label))
        return FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "يبعد 4 دقائق", rect = row(1400)),
            FakeNode(text = "⃁ 25.50", rect = row(1500)),
            FakeNode(text = "حي النرجس، الرياض", rect = row(1600)),
            frame,
        ))
    }

    @Test fun the_tree_puts_each_node_under_the_node_that_holds_it() {
        val root = replayOf(card("قبول العرض"))
        assertEquals(4, root.childCount)
        val frame = root.child(3)!!
        assertEquals(1, frame.childCount)
        assertSame(frame, frame.child(0)!!.parent())
    }

    @Test fun a_sample_reads_as_the_live_screen_did() {
        val live = JeenyScreenReader(EngineConfig()) { 0L }.read(card("قبول العرض"), 2400, collectAddresses = true)!!
        val replay = SampleReplay.read(replayOf(card("قبول العرض")), "jeeny", EngineConfig())
        assertTrue(replay.offer)
        assertEquals(live.minutes, replay.minutes)
        assertEquals(live.price, replay.price)
    }

    @Test fun a_draft_policy_is_tried_on_a_sample_before_any_phone_gets_it() {
        val sample = replayOf(card("خذها"))
        val before = SampleReplay.read(sample, "jeeny", EngineConfig())
        assertFalse(before.accept)
        assertEquals("no_accept", before.miss)
        val draft = EnginePolicy.parse(Json.parseToJsonElement("""{"version":9,"body":{"lists":{"jeeny.accept":{"add":["خذها"]}}}}""") as JsonObject).getOrThrow()
        assertTrue(SampleReplay.read(sample, "jeeny", EngineConfig(policy = draft)).offer)
    }

    @Test fun no_root_is_no_tree() {
        assertNull(SampleReplay.tree(emptyList()))
        assertNull(SampleReplay.tree(listOf(SampleReplay.Node(null, "x", "", false, true, Bounds(0, 0, 1, 1), 1))))
    }
}
