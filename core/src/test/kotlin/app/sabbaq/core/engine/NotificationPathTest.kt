package app.sabbaq.core.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The offer notification path (handbook item 32, migration 0100): Jeeny's offer notification read as lines, its accept
 * and reject actions by title, the schema-11 switch and wait, the learning samples, the admin replay, and a newer policy
 * passed to an older engine package. Each test fails on the code before it (the reader, the keys and [EnginePolicy.forPackage]
 * did not exist).
 */
class NotificationPathTest {
    private val cfg = EngineConfig()
    private fun read(vararg lines: String) = JeenyNotificationReader(cfg).let { it to it.read(lines.toList()) }

    @Test fun the_offer_notification_gives_its_fare_and_time() {
        val (_, en) = read("City Ride • 5 mins", "ر.س 25.50")
        assertNotNull(en)
        assertEquals(5, en!!.minutes)
        assertEquals(25.5, en.price!!, 0.001)
        assertTrue("the notification never carries a destination", en.addressAmbiguous)
        assertNull("its accept is the notification's action, never a node", en.acceptNode)
        val (_, ar) = read("مشوار داخل المدينة • يبعد 4 دقائق", "SAR 18.75")
        assertEquals(4, ar!!.minutes)
        assertEquals(18.75, ar.price!!, 0.001)
    }

    /** Audit M-4 (2026-11-24): the earnings line's number is the fare without a currency mark. */
    @Test fun the_earnings_line_without_a_currency_is_the_fare() {
        val (_, ar) = read("مشوار داخل المدينة • يبعد 4 دقائق", "ستربح 25.50")
        assertEquals(25.5, ar!!.price!!, 0.001)
    }

    @Test fun a_trip_line_is_no_offer_and_an_unread_offer_is_a_sample() {
        val (trip, none) = read("Cancel ride", "ر.س 25.50")
        assertNull(none)
        assertEquals("not_offer_screen", trip.lastMiss)
        val (blank, nothing) = read("Ride offer", "Tap to view")
        assertNull(nothing)
        assertEquals("an offer notification that could not be read is a learning sample, not «no offer»", "no_data", blank.lastMiss)
    }

    @Test fun an_offer_without_its_time_is_still_decided_and_learned_from() {
        val (r, ride) = read("City Ride • قريب", "ر.س 25.50")
        assertNotNull(ride)
        assertNull(ride!!.minutes)
        assertEquals("a new wording of the time is sent to learn", "no_minutes", r.lastGap)
        assertNull(read("City Ride • 5 mins", "ر.س 25.50").first.lastGap)
    }

    @Test fun the_accept_and_reject_actions_are_told_by_their_titles() {
        // Jeeny 24.1.0's actions: R.string.accept «ACCEPT», R.string.reject «REJECT».
        assertTrue(JeenyNotificationReader.isAcceptAction("ACCEPT", cfg))
        assertTrue(JeenyNotificationReader.isAcceptAction("قبول", cfg))
        assertFalse(JeenyNotificationReader.isAcceptAction("REJECT", cfg))
        assertFalse(JeenyNotificationReader.isAcceptAction("", cfg))
        assertTrue(JeenyNotificationReader.isRejectAction("REJECT", cfg))
        assertFalse(JeenyNotificationReader.isRejectAction("ACCEPT", cfg))
    }

    @Test fun the_decision_is_the_window_engines_on_an_ambiguous_read() {
        val ride = read("City Ride • 5 mins", "ر.س 25.50").second!!
        assertTrue(DecisionEngine.decide(ride, EngineConfig()).accept)
        val tooCheap = DecisionEngine.decide(ride, EngineConfig(priceEnabled = true, minPrice = 30.0))
        assertFalse(tooCheap.accept)
        assertEquals("failed_price", tooCheap.reason)
    }

    @Test fun a_notification_sample_keeps_its_lines() {
        val sample = ScreenSampler.captureLines(listOf("City Ride • 5 mins", " ", "ر.س 25.50"), emptySet(), verbatim = true)
        assertEquals(listOf("City Ride • 5 mins", "ر.س 25.50"), sample.nodes.map { it.text })
        assertTrue(sample.nodes.all { it.className == "notif" && it.depth == 0 })
    }

    @Test fun the_admin_replay_reads_a_notification_sample_as_the_phone_does() {
        val read = SampleReplay.readNotification(listOf("City Ride • 5 mins", "ر.س 25.50"), EngineConfig())
        assertTrue(read.offer)
        assertEquals(5, read.minutes)
        assertTrue(SampleReplay.readNotification(listOf("Cancel ride"), EngineConfig()).trip)
    }

    private fun policy(body: String) = EnginePolicy.parse(Json.parseToJsonElement("""{"version":7,"body":$body}""").jsonObject)

    @Test fun schema_11_carries_the_switch_and_the_wait_and_older_schemas_do_not() {
        assertTrue(EnginePolicy.DEFAULT.switches.notificationAccept)
        assertEquals(EnginePolicy.NOTIF_GRACE_MS, EnginePolicy.DEFAULT.timing.notifGraceMs)
        val p = policy("""{"schema":11,"switches":{"notification_accept":false},"timing":{"notif_grace_ms":1200}}""").getOrThrow()
        assertFalse(p.switches.notificationAccept)
        assertEquals(1200L, p.timing.notifGraceMs)
        val old = (policy("""{"schema":10,"switches":{"notification_accept":false}}""").exceptionOrNull() as EnginePolicy.Invalid).errors
        assertTrue("schema_needs_11" in old)
        val far = (policy("""{"schema":11,"timing":{"notif_grace_ms":5000}}""").exceptionOrNull() as EnginePolicy.Invalid).errors
        assertTrue("timing:notif_grace_ms" in far)
    }

    @Test fun an_older_package_still_reads_a_newer_policy_without_its_phone_only_keys() {
        val raw = """{"version":7,"body":{"schema":11,"switches":{"notification_accept":false,"turbo":false},"timing":{"notif_grace_ms":900,"price_hold_ms":100}}}"""
        val forTen = EnginePolicy.forPackage(raw, 10)
        val parsed = EnginePolicy.parse(Json.parseToJsonElement(forTen).jsonObject).getOrThrow()
        assertFalse("its own switches stay", parsed.switches.turbo)
        assertEquals(100L, parsed.timing.priceHoldMs)
        val body = Json.parseToJsonElement(forTen).jsonObject["body"] as JsonObject
        assertEquals("10", body["schema"].toString())
        assertFalse("notification_accept" in (body["switches"] as JsonObject))
        assertFalse("notif_grace_ms" in (body["timing"] as JsonObject))
        assertEquals("a package that reads 11 gets it as it is", raw, EnginePolicy.forPackage(raw, 11))
        val unknown = """{"version":7,"body":{"schema":${EnginePolicy.SCHEMA + 1}}}"""
        assertEquals("a newer part that is not phone-only is never hidden", unknown, EnginePolicy.forPackage(unknown, 10))
    }
}
