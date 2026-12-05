package app.sabbaq.core.engine

import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 32-10: the snapshot is the sampler's redacted text, one line per element. */
class OfferTreeSnapshotTest {
    @Test fun lines_keep_kind_id_and_text() {
        val s = ScreenSampler.Sample(listOf(
            ScreenSampler.Node("android.widget.TextView", "com.x:id/fare", intArrayOf(0, 0, 1, 1), false, true, "25.50 ر.س", 1),
            ScreenSampler.Node("android.widget.Button", "", intArrayOf(0, 0, 1, 1), true, true, "قبول", 2),
        ), "sig")
        val text = OfferTreeSnapshot.render(s)
        assertTrue(text.contains("TextView #fare «25.50 ر.س»"))
        assertTrue(text.contains("    Button [tap] «قبول»"))
    }
}
