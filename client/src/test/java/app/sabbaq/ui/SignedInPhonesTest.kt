package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 14 §8.1 (0137): the phones signed in to the account. */
class SignedInPhonesTest {
    @Test fun the_list_and_the_current_phone() {
        val l = SignedInPhones.parse("""[{"id":"a","used_at":"2026-11-27 10:00:00+00","device":"Mozilla/5.0 (Linux; Android 14; SM-A525F Build/UP1A)","current":true},
            {"id":"b","used_at":null,"device":null,"current":false}]""")!!
        assertEquals(2, l.size)
        assertTrue(l[0].current)
        assertEquals("SM-A525F", SignedInPhones.deviceName(l[0].device))
        assertNull(l[1].usedAt)
    }

    @Test fun an_answer_that_is_not_the_list_is_a_failure() {
        assertNull(SignedInPhones.parse("""{"message":"x"}"""))
        assertEquals(0, SignedInPhones.parse("[]")!!.size)
    }
}
