package app.sabbaq.notifications

import app.sabbaq.voice.VoiceLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/**
 * Review infra #11 (and the currency part of #15): every accepted order said «ر.س»/"SAR" rounded to one decimal, so a
 * Petra fare of 2.750 dinars read «2.8 ر.س» in the notification and «2.8 ريال» in the voice.
 */
class FareCurrencyTest {
    private val now = 1_700_000_000_000L

    @Test fun a_petra_fare_is_in_dinars_with_its_decimals() {
        val body = NotificationTemplates.acceptedRide(BigDecimal("2.750"), null, now, provider = "petra").body
        assertTrue(body, body.contains("2.75 د.أ"))
        assertEquals("ضغطتُ قبول طلب بأجرة 2.75 دينار.", VoiceLines.offerAccepted(BigDecimal("2.750"), null, "petra"))
        assertEquals("1.125", FareText.amount(BigDecimal("1.125"), FareText.Currency.JOD))
    }

    @Test fun riyal_fares_keep_two_decimals_and_drop_trailing_zeros() {
        assertEquals("الأجرة 25.25 ر.س", NotificationTemplates.acceptedRide(BigDecimal("25.25"), null, now, provider = "jeeny").body)
        assertEquals("الأجرة 20 ر.س", NotificationTemplates.acceptedRide(BigDecimal("20.00"), null, now).body)
        assertEquals("unknown app stays riyal", FareText.Currency.SAR, FareText.currencyOf(null))
    }
}
