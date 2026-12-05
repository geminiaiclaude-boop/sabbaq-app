package app.sabbaq.ui.admin

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/** Gemini 279 #191: a send time typed with Arabic-Indic digits is the same time. */
class SendTimeDigitsTest {
    @Test fun arabic_digits_are_a_time() {
        val day = LocalDate.of(2026, 12, 3)
        assertEquals(SendTime.at(1, "21:30", ZoneOffset.UTC, day), SendTime.at(1, "٢١:٣٠", ZoneOffset.UTC, day))
        assertEquals(21 to 30, SendTime.parts("٢١:٣٠"))
    }
}
