package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit A1-02: what names a person never leaves the phone in a learning sample, whatever its shape. */
class SamplerPersonDataTest {
    private val known = ScreenSampler.vocabulary()

    private fun screen(vararg nodes: FakeNode) = FakeNode(className = "android.widget.FrameLayout", rect = Bounds(0, 0, 1080, 2400), children = nodes.toList())

    private fun verbatimTexts(root: FakeNode) = ScreenSampler.capture(root, known, verbatim = true).nodes.mapNotNull { it.text }

    @Test fun a_rider_name_id_is_masked_even_without_a_rating() {
        val texts = verbatimTexts(screen(FakeNode(text = "Sara Ahmed", viewId = "com.petra:id/rider_name", rect = Bounds(0, 100, 500, 160)),
            FakeNode(text = "Ahmed Saleh", viewId = "ee.mtakso.driver:id/activeOrderClientName", rect = Bounds(0, 200, 500, 260))))
        assertFalse(texts.any { "Sara" in it || "Ahmed" in it })
    }

    @Test fun a_name_with_its_rating_first_or_a_dash_or_six_words_is_masked() {
        assertEquals("★4.9 aaaa aaaaa", ScreenSampler.verbatim("★4.9 Sara Ahmed"))
        assertFalse(ScreenSampler.verbatim("أحمد - 5")!!.contains("أحمد"))
        assertFalse(ScreenSampler.verbatim("محمد بن عبدالله بن سعد آل فلان 4.9")!!.contains("محمد"))
        // A place before a number is no name.
        assertEquals("شارع 5", ScreenSampler.verbatim("شارع 5"))
    }

    @Test fun short_links_never_leave_the_phone() {
        assertEquals("كلمني", ScreenSampler.verbatim("كلمني wa.me/966500000000"))
        assertEquals(null, ScreenSampler.verbatim("t.me/someone"))
        assertEquals("25.50 SAR", ScreenSampler.verbatim("25.50 SAR"))
    }

    @Test fun a_chat_screen_is_redacted_not_kept_word_for_word() {
        val chat = screen(FakeNode(description = "chat_screen_root", rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "انا عند البوابة الشمالية", rect = Bounds(0, 500, 1000, 560)))))
        val texts = verbatimTexts(chat)
        assertFalse(texts.contains("انا عند البوابة الشمالية"))
        assertTrue(texts.isNotEmpty())
    }
}
