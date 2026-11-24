package app.sabbaq.fleet

import app.sabbaq.core.engine.ParsedRide
import app.sabbaq.core.engine.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The remote engine goes live only when it reads what the built-in engine reads; any decided field differing is named. */
class RemoteEngineTest {
    private val button = object : UiNode {
        override val text: String? = "قبول"; override val description: String? = null; override val viewId: String? = null
        override val className: String? = null; override val isClickable = true; override val isEnabled = true; override val childCount = 0
        override fun child(index: Int): UiNode? = null; override fun parent(): UiNode? = null
        override fun bounds() = app.sabbaq.core.Bounds(0, 0, 10, 10)
        override fun findByViewId(viewId: String): List<UiNode> = emptyList(); override fun click() = false
    }
    private val offer = ParsedRide(price = 25.5, minutes = 4, destination = "حي النرجس", acceptNode = button)

    @Test fun the_same_reading_agrees() {
        assertNull(RemoteEngine.differs(offer, offer.copy()))
        assertNull(RemoteEngine.differs(null, null))
    }

    @Test fun each_decided_field_is_named() {
        assertEquals("offer", RemoteEngine.differs(offer, null))
        assertEquals("offer", RemoteEngine.differs(offer, offer.copy(acceptNode = null)))
        assertEquals("price", RemoteEngine.differs(offer, offer.copy(price = 25.0)))
        assertEquals("minutes", RemoteEngine.differs(offer, offer.copy(minutes = null)))
        assertEquals("destination", RemoteEngine.differs(offer, offer.copy(destination = null)))
        assertEquals("trip", RemoteEngine.differs(offer, offer.copy(isActiveRide = true)))
    }
}
