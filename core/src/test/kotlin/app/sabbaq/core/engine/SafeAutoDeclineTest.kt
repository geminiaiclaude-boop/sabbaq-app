package app.sabbaq.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 33-23: never on a trip, never on an unread value, never a trip or accept button, off by default. */
class SafeAutoDeclineTest {
    private class N(override val text: String?, override val isClickable: Boolean, val kids: MutableList<N> = mutableListOf()) : UiNode {
        var up: N? = null
        override val description: String? = null
        override val className: String? = "android.widget.Button"
        override val viewId: String? = null
        override val isEnabled = true
        override val childCount get() = kids.size
        override fun child(index: Int): UiNode? = kids.getOrNull(index)
        override fun parent(): UiNode? = up
        override fun bounds() = app.sabbaq.core.Bounds(0, 0, 10, 10)
        override fun findByViewId(viewId: String): List<UiNode> = emptyList()
        override fun click() = true
        fun add(n: N): N { kids += n; n.up = this; return this }
    }

    private val accept = N("قبول العرض", true)
    private val decline = N("رفض", true)
    private val card = N(null, false).add(accept).add(decline)
    private val on = EngineConfig(autoDeclineRejected = true, priceEnabled = true, minPrice = 20.0)
    private val ride = ParsedRide(price = 10.0, minutes = 3, acceptNode = accept)

    @Test fun every_guard() {
        assertTrue(card.childCount == 2)
        val rejected = DecisionEngine.conditions(ride, on)
        assertTrue(SafeAutoDecline.eligible(ride, rejected, on))
        assertFalse(SafeAutoDecline.eligible(ride, rejected, on.copy(autoDeclineRejected = false)))
        assertFalse(SafeAutoDecline.eligible(ride.copy(isActiveRide = true), rejected, on))
        assertFalse(SafeAutoDecline.eligible(ride, Decision(false, false, false, false, "no_ride_data_detected"), on))
        assertFalse(EngineConfig().autoDeclineRejected)
    }

    @Test fun only_a_decline_label_in_the_card() {
        assertSame(decline, SafeAutoDecline.findDecline(accept))
        for (w in listOf("إلغاء الرحلة", "اتصال", "قبول", "Directions", "رفض الاتصال")) assertFalse(w, SafeAutoDecline.isDeclineLabel(w))
        val two = N(null, false).add(N("قبول", true)).add(N("رفض", true)).add(N("Decline", true))
        assertNull(SafeAutoDecline.findDecline(two.kids[0]))
    }
}
