package app.sabbaq.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 33-22: a gone offer is told by the ride app's own words, and nothing else reads as one. */
class OfferExpiryDetectorTest {
    private fun node(text: String?, vararg kids: UiNode): UiNode = object : UiNode {
        override val text = text
        override val description: String? = null
        override val className: String? = "android.widget.TextView"
        override val viewId: String? = null
        override val isClickable = false
        override val isEnabled = true
        override val childCount = kids.size
        override fun child(index: Int): UiNode? = kids.getOrNull(index)
        override fun parent(): UiNode? = null
        override fun bounds() = app.sabbaq.core.Bounds(0, 0, 1, 1)
        override fun findByViewId(viewId: String): List<UiNode> = emptyList()
        override fun click() = false
    }

    @Test fun the_ride_app_words_say_gone() {
        assertTrue(OfferExpiryDetector.found(node(null, node("هذا العرض لم يعد متاحًا"))))
        assertTrue(OfferExpiryDetector.found(node(null, node("This offer is no longer available"))))
        assertFalse(OfferExpiryDetector.found(node(null, node("Offer expired!"))))
        assertTrue(OfferExpiryDetector.found(node(null, node("انتهى الوقت")), listOf("انتهى الوقت")))
        assertFalse(OfferExpiryDetector.found(node(null, node("قبول العرض"), node("25.50 ر.س"))))
        assertFalse(OfferExpiryDetector.found(null))
    }
}
