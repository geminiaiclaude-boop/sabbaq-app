package app.sabbaq

import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.UiNode
import app.sabbaq.fleet.RemoteEngine
import app.sabbaq.fleet.RemoteEngineStore
import app.sabbaq.service.engine.HostBacklog
import app.sabbaq.service.engine.HostOrder
import app.sabbaq.service.engine.RemotePlan
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 10 on the phone's side of the remote engine, each test failing on the code before its fix. */
class AuditReport10AppTest {
    private fun src(path: String) = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .map { java.io.File(it, "client/src/main/java/$path") }.first { it.isFile }.readText()

    private fun answer(seq: Long?, tag: String): JsonObject = buildJsonObject { seq?.let { put("seq", it) }; put("tag", tag) }
    private fun List<JsonObject>.tags() = map { (it["tag"] as JsonPrimitive).content }

    // UPG-07: a read's answer came back from the reader thread after a later answer had already run.
    @Test fun upg07_answers_run_in_the_packages_order() {
        val order = HostOrder()
        assertEquals(listOf("a"), order.offer(answer(10, "a")).tags())
        assertTrue("an answer ahead of the one due waits", order.offer(answer(12, "c")).isEmpty())
        assertTrue(order.waiting)
        assertEquals("the one due runs, then the one that waited", listOf("b", "c"), order.offer(answer(11, "b")).tags())
        assertFalse(order.waiting)
        assertTrue(order.offer(answer(14, "e")).isEmpty())
        assertEquals("a lost answer: the held ones run as they are", listOf("e"), order.flush().tags())
        assertEquals(listOf("f"), order.offer(answer(15, "f")).tags())
        assertEquals("an older package numbers nothing", listOf("x"), order.offer(answer(null, "x")).tags())
        assertTrue(order.offer(answer(17, "h")).isEmpty())
        assertEquals("a new isolate starts again at one", listOf("h", "n1"), order.offer(answer(1, "n1")).tags())
    }

    // UPG-03: an event the package could not take fell to the phone's own cycle; it now waits in order, the newest event only.
    @Test fun upg03_inputs_wait_in_order() {
        val b = HostBacklog()
        fun input(e: String, id: String) = buildJsonObject { put("e", e); put("id", id) }
        b.add(input("event", "1")); b.add(input("event", "2")); b.add(input("timer", "t")); b.add(input("event", "3"))
        assertEquals(3, b.size)
        val ids = ArrayList<String>()
        while (!b.isEmpty) { ids += (b.first()!!["id"] as JsonPrimitive).content; b.removeFirst() }
        assertEquals(listOf("2", "t", "3"), ids)
    }

    @Test fun upg03_the_phone_never_runs_its_cycle_beside_the_package() {
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        val onEvent = h.substringAfter("    fun onEvent(event: AccessibilityEvent) {").substringBefore("val type = event.eventType")
        assertTrue("a hosted event returns whatever the package answered", "if (hosting()) {" in onEvent && "return" in onEvent.substringAfter("if (hosting()) {"))
        assertFalse("the old fall-through", "&& hostEvent(event)) return" in h)
        assertTrue("a busy package's input waits", "hostBacklog.add(stampedInput)" in h)
    }

    // UPG-05: a node of a window behind another app's was tapped on the package's word.
    @Test fun upg05_a_window_behind_another_app_is_never_tapped() {
        val h = (src("app/sabbaq/service/engine/EngineHost.kt") + "\n" + src("app/sabbaq/service/engine/EngineHostRemote.kt"))
        assertTrue("\"ride\" -> rideAppRoot(cfg)?.also { behind = it.second }?.first" in h)
        assertTrue("if (behind) put(\"bg\", true)" in h)
        assertTrue("put(\"method\", \"not_dispatched:background\")" in h)
    }

    // UPG-04: going back to the running package while another was queued left no package at all.
    @Test fun upg04_a_stale_load_does_nothing_and_shadow_raises_no_floor() {
        val r = src("app/sabbaq/fleet/RemoteEngine.kt")
        val load = r.substringAfter("private fun load(context: Context").substringBefore("close(\"replaced\")")
        assertTrue("if (wanted != ref) return" in load)
        assertTrue("if (ref.live) raiseFloor(context, ref.version)" in r)
        assertTrue("a sandbox connecting late is closed", "connecting.addListener({ runCatching { connecting.get().close() } }, loader)" in r)
        assertTrue("restarts without end are stopped", "report(\"rc_blocked\"" in r)
    }

    // UPG-12: a package tapping the whole card instead of its button agreed with the built-in engine.
    @Test fun upg12_another_tap_target_is_a_difference() {
        fun node(top: Int) = object : UiNode {
            override val text: String? = "قبول"; override val description: String? = null; override val viewId: String? = null
            override val className: String? = null; override val isClickable = true; override val isEnabled = true; override val childCount = 0
            override fun child(index: Int): UiNode? = null; override fun parent(): UiNode? = null
            override fun bounds() = app.sabbaq.core.Bounds(0, top, 1080, top + 100)
            override fun findByViewId(viewId: String): List<UiNode> = emptyList(); override fun click() = false
        }
        val button = ParsedRide(price = 25.5, minutes = 4, acceptNode = node(2100))
        assertNull(RemoteEngine.differs(button, button.copy(acceptNode = node(2100))))
        assertEquals("accept_target", RemoteEngine.differs(button, button.copy(acceptNode = node(1000))))
        assertEquals("meta", RemoteEngine.differs(button, button.copy(rating = 4.9)))
    }

    // UPG-10: a wait only the package makes was counted as neither the fare's nor the destination's.
    @Test fun upg10_the_packages_own_wait_parts() {
        assertEquals(0L to 250L, RemotePlan.parts(250L, 0L, 250L, 0L, 0L))
        assertEquals("bounded by the hold", 250L to 0L, RemotePlan.parts(250L, 9_999L, 0L, 0L, 0L))
        assertEquals("an older package: the phone's plan says", 120L to 0L, RemotePlan.parts(120L, null, null, 120L, 0L))
        assertEquals(0L to 0L, RemotePlan.parts(120L, null, null, 0L, 0L))
    }

    // UPG-08: the package was read whole into memory to check it; it is checked as it streams.
    @Test fun upg08_the_package_is_checked_as_it_streams() {
        val bytes = "engine body".toByteArray()
        val copied = java.io.ByteArrayOutputStream()
        assertEquals("0e45d7b1e4d0859325f3f726cb2104235556c6b6eae04f49883f3bc33d4af2e6",
            RemoteEngineStore.digestOf(bytes.inputStream(), 1024) { buf, n -> copied.write(buf, 0, n) })
        assertEquals("engine body", copied.toString(Charsets.UTF_8.name()))
        assertNull("past the limit", RemoteEngineStore.digestOf(ByteArray(2048).inputStream(), 1024))
        val store = src("app/sabbaq/fleet/RemoteEngineStore.kt")
        assertFalse("no whole copy of the package", "out.toByteArray()" in store || "readBytes()" in store)
    }
}
