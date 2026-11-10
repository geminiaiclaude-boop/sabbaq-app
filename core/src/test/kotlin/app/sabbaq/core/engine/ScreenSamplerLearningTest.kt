package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The structure below is Jeeny's real offer screen, measured from the fleet's samples of 2026-11-07. */
class ScreenSamplerLearningTest {
    private val known = ScreenSampler.vocabulary()

    private fun offer(label: String, button: String = "android.view.View", buttonId: String? = null, address: String = "حي النرجس") = FakeNode(
        className = "android.widget.FrameLayout", isClickable = true, rect = Bounds(0, 0, 1080, 2400),
        children = listOf(FakeNode(className = "android.view.View", isClickable = true, rect = Bounds(0, 997, 1080, 2400), children = listOf(
            FakeNode(text = address, rect = Bounds(60, 1500, 1020, 1560)),
            FakeNode(className = button, viewId = buttonId, isClickable = true, rect = Bounds(60, 2136, 1020, 2280), children = listOf(
                FakeNode(text = label, rect = Bounds(401, 2173, 680, 2249)),
            )),
        ))),
    )

    private fun texts(root: FakeNode, labels: Boolean = true) =
        ScreenSampler.capture(root, known, offerLabels = labels).nodes.mapNotNull { it.text }

    @Test fun a_new_accept_word_on_jeenys_button_reaches_the_server() {
        assertTrue(texts(offer("خذ الرحلة")).contains("خذ الرحلة"))
    }

    @Test fun only_an_offer_screen_that_missed_its_button_keeps_the_label() {
        assertFalse(texts(offer("خذ الرحلة"), labels = false).contains("خذ الرحلة"))
    }

    @Test fun an_address_on_the_clickable_card_stays_masked() {
        assertFalse(texts(offer("خذ الرحلة")).contains("حي النرجس"))
    }

    @Test fun a_name_on_a_list_row_stays_masked() {
        assertFalse(texts(offer("محمد احمد", button = "android.widget.FrameLayout")).contains("محمد احمد"))
        assertFalse(texts(offer("محمد احمد", buttonId = "me.com.easytaxista:id/contact_row")).contains("محمد احمد"))
    }

    @Test fun a_label_with_digits_or_more_words_stays_masked() {
        assertFalse(texts(offer("0551234 محمد")).contains("0551234 محمد"))
        assertFalse(texts(offer("هذا نص طويل من اربع كلمات")).contains("هذا نص طويل من اربع كلمات"))
    }

    private fun beside(raw: String) = ScreenSampler.redact(raw, clickable = false, known = known, besideNumber = true)

    @Test fun a_new_time_or_currency_word_beside_a_number_stays_readable() {
        assertEquals("يبعُد 4 دقيقتين", beside("يبعُد 4 دقيقتين"))
        assertEquals("5 منت", beside("5 منت"))
        assertEquals("25.50 درهم", beside("25.50 درهم"))
        assertEquals("درهم 25.50", beside("درهم 25.50"))
        assertEquals("5mnt", beside("5mnt"))
    }

    @Test fun names_and_addresses_beside_a_number_stay_masked() {
        for (raw in listOf("محمد احمد 5", "شارع الملك 15", "حي النرجس شارع 15", "5")) {
            assertFalse(raw, raw.any { it in 'ء'..'ي' && it != 'ا' } && beside(raw) == raw)
        }
        assertEquals("اتصل", ScreenSampler.redact("اتصل", clickable = false, known = setOf("اتصل"), besideNumber = true))
    }

    @Test fun a_phone_number_stays_masked_beside_a_word() {
        val out = beside("احمد 0551234567")!!
        assertFalse(out, out.contains("احمد"))
        assertFalse(out, out.contains("055"))
    }

    @Test fun nothing_changes_without_the_new_switch() {
        assertEquals("5 ااا", ScreenSampler.redact("5 منت", clickable = false, known = known))
    }
}
