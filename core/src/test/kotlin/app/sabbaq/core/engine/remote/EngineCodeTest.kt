package app.sabbaq.core.engine.remote

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.EngineConfig
import app.sabbaq.core.engine.EngineConfigStore
import app.sabbaq.core.engine.FakeNode
import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.RideApp
import app.sabbaq.core.engine.RideApps
import app.sabbaq.core.engine.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The remote engine's boundary changes nothing: a screen read through it (the app's tree out as data, the engine's
 * answer back) is the same reading as the built-in reader's, and the node to tap is the app's own live node.
 */
class EngineCodeTest {
    private fun offer() = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), viewId = "com.jeeny.driver:id/root", children = listOf(
        FakeNode("يبعُد 4 دقائق", rect = Bounds(210, 1146, 1080, 1281)),
        FakeNode("يبعُد 2.3كم", rect = Bounds(210, 1281, 1080, 1366)),
        FakeNode("ستربح", rect = Bounds(873, 1450, 996, 1523)),
        FakeNode("⃁ 15.57", rect = Bounds(236, 1559, 912, 1649)),
        FakeNode("Al Khalidiyah District - King Abdul Aziz Road, 8377", rect = Bounds(0, 1882, 936, 1955)),
        FakeNode("Al Bawadi - Near Quraysh, 3022", rect = Bounds(0, 2015, 936, 2088)),
        FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(60, 2136, 1020, 2280),
            children = listOf(FakeNode("قبول العرض", rect = Bounds(401, 2167, 680, 2249)))),
    ))

    private fun direct(root: UiNode, config: EngineConfig): ParsedRide? =
        RideApps.read(RideApp.JEENY, root, 2400, config, null, { 0L }, collectAddresses = true, minutesSettled = true)

    private fun throughBoundary(root: UiNode, config: EngineConfig): EngineCode.Answer {
        assertEquals("ok", EngineCode.configure(EngineConfigStore.encode(config), ""))
        val (tree, nodes) = EngineCode.encodeTree(root, 600)
        return EngineCode.decodeRide(EngineCode.read("jeeny", "24.1.0", 2400, tree, minutesSettled = true, collectAddresses = true), nodes)
    }

    @Test fun an_offer_reads_the_same_and_taps_the_live_node() {
        val root = offer()
        val config = EngineConfig()
        val built = direct(root, config)!!
        val remote = throughBoundary(root, config).ride!!
        assertEquals(built.copy(acceptNode = null, markers = emptyList()), remote.copy(acceptNode = null, markers = emptyList(), decided = null))
        // The package decides the driver's conditions on the offer it read; the phone's decision then uses it as is.
        assertEquals(app.sabbaq.core.engine.DecisionEngine.decide(built, config), app.sabbaq.core.engine.DecisionEngine.decide(remote, config))
        assertEquals(true, remote.decided?.accept)
        assertSame("the node tapped is the app's own node that was read", built.acceptNode, remote.acceptNode)
        assertEquals(15.57, remote.price!!, 1e-9)
        assertEquals(4, remote.minutes)
    }

    @Test fun a_trip_and_a_miss_cross_too() {
        val chat = FakeNode(className = "android.view.View", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode("عرض الترجمة", isClickable = true, rect = Bounds(660, 1269, 960, 1413)),
            FakeNode("زحمة مواصلات. هتأخر 10 دقائق", rect = Bounds(60, 2004, 435, 2083)),
        ))
        assertTrue(throughBoundary(chat, EngineConfig()).ride!!.isActiveRide)
        val empty = FakeNode("ستربح", rect = Bounds(0, 0, 1080, 200))
        val miss = throughBoundary(empty, EngineConfig())
        assertNull(miss.ride?.acceptNode)
    }

    @Test fun an_engine_of_another_contract_is_refused() {
        val answer = EngineCode.decodeRide("""{"api":99,"ride":{"accept":0}}""", listOf(offer()))
        assertNull(answer.ride)
        assertEquals("api_mismatch", answer.missReason)
    }
}
