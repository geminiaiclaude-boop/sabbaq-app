package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The administration's road alert place, from what can be copied on a phone (0219). */
class AdminPointTest {
    @Test fun coordinates_as_google_maps_shows_them() {
        assertEquals(AdminPoint.Point(24.7136, 46.6753), AdminPoint.parse("24.7136, 46.6753"))
        assertEquals(AdminPoint.Point(21.4858, 39.1925), AdminPoint.parse(" 21.4858,39.1925 "))
        // Arabic digits and the Arabic decimal and comma marks.
        assertEquals(AdminPoint.Point(24.71, 46.67), AdminPoint.parse("٢٤٫٧١، ٤٦٫٦٧"))
    }

    @Test fun links_that_carry_the_coordinates() {
        assertEquals(AdminPoint.Point(24.7136, 46.6753), AdminPoint.parse("https://www.google.com/maps/place/X/@24.7136,46.6753,15z"))
        assertEquals(AdminPoint.Point(24.7136, 46.6753), AdminPoint.parse("https://maps.google.com/?q=24.7136,46.6753"))
        assertEquals(AdminPoint.Point(24.7136, 46.6753), AdminPoint.parse("https://www.google.com/maps/search/?api=1&query=24.7136%2C46.6753"))
    }

    @Test fun nothing_else_is_a_place() {
        assertNull(AdminPoint.parse(""))
        assertNull(AdminPoint.parse("King Fahd Road"))
        assertNull(AdminPoint.parse("0, 0"))
        assertNull(AdminPoint.parse("95.1, 46.6"))
        // A short share link holds no coordinates: refused, and said why.
        assertNull(AdminPoint.parse("https://maps.app.goo.gl/AbCdEf123"))
        assertTrue(AdminPoint.isShortLink("https://maps.app.goo.gl/AbCdEf123"))
    }
}
