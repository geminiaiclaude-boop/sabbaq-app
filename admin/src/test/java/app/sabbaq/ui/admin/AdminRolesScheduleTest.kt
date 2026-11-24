package app.sabbaq.ui.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 0124's roles as the panel shows them, and 0123's send time. */
class AdminRolesScheduleTest {
    @Test fun a_limited_role_sees_only_its_sections_and_never_the_settings() {
        assertEquals(AdminSection.entries, AdminRoles.sections(AdminRoles.FULL))
        assertEquals("an unknown or missing role is full, as on a server before 0124", AdminRoles.FULL, AdminRoles.of(null))
        assertFalse(AdminSection.SETTINGS in AdminRoles.sections(AdminRoles.SUPPORT))
        assertFalse(AdminSection.PAYMENTS in AdminRoles.sections(AdminRoles.SUPPORT))
        assertFalse(AdminSection.SETTINGS in AdminRoles.sections(AdminRoles.PAYMENTS))
        assertFalse(AdminSection.COMMS in AdminRoles.sections(AdminRoles.PAYMENTS))
        assertEquals(listOf(CommsPart.SUPPORT), AdminRoles.commsParts(AdminRoles.SUPPORT))
        assertFalse("the bank details stay with a full administrator", PaymentsPart.BANK in AdminRoles.paymentsParts(AdminRoles.PAYMENTS))
    }

    @Test fun the_send_time_is_a_day_and_a_clock_time_within_the_servers_window() {
        val zone = ZoneId.of("Asia/Riyadh")
        val today = LocalDate.of(2026, 11, 22)
        assertEquals(Instant.parse("2026-11-23T06:00:00Z"), SendTime.at(1, "09:00", zone, today))
        assertEquals(Instant.parse("2026-11-22T18:30:00Z"), SendTime.at(0, "21:30", zone, today))
        assertNull(SendTime.at(0, "25:00", zone, today))
        assertNull(SendTime.at(0, "9", zone, today))
        val now = Instant.parse("2026-11-22T10:00:00Z")
        assertNotNull("in the past", SendTime.problem(Instant.parse("2026-11-22T09:00:00Z"), now, true))
        assertNotNull("not a minute ahead", SendTime.problem(now.plusSeconds(30), now, true))
        assertNotNull("beyond 90 days", SendTime.problem(now.plusSeconds(91L * 86_400), now, true))
        assertNull(SendTime.problem(now.plusSeconds(3600), now, true))
        assertTrue(SendTime.problem(null, now, true)!!.isNotEmpty())
    }
}
