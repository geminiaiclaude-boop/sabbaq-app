package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0059: which ride apps the drivers use, and the driver page's country, city and zone state. */
class RideAppsAndRegionTest {
    private fun stats(json: String) = RideAppStats.parse(Json.parseToJsonElement(json) as JsonObject)

    @Test fun the_focus_names_the_app_most_drivers_use_and_a_weak_one() {
        val s = stats("""{"days":7,"reporting":30,"active":40,"multi":6,"apps":[
            {"provider":"petra","installed":3,"seeing_offers":2,"taps":0,"confirmed":0,"versions":[]},
            {"provider":"jeeny","installed":25,"installed_paying":14,"seeing_offers":28,"seeing_paying":15,"offers":900,"taps":120,"confirmed":110,
             "versions":[{"version":"24.1.0","drivers":12}]},
            {"provider":"bolt","installed":8,"seeing_offers":6,"taps":20,"confirmed":6,"versions":[]}]}""")
        assertEquals(listOf("jeeny", "bolt", "petra"), s.apps.map { it.provider })
        assertEquals(28L, RideAppStats.drivers(s.apps.first()))
        val focus = RideAppStats.focus(s)
        assertTrue(focus, "جيني" in focus && "28" in focus && "15 مشترك" in focus)
        assertTrue("Bolt confirms 30%: named as weak", "بولت" in focus && "30%" in focus)
        assertEquals("24.1.0" to 12L, s.apps.first().versions.single())
    }

    @Test fun no_data_is_said_plainly() {
        assertTrue(RideAppStats.focus(stats("""{"days":7,"apps":[]}""")).startsWith("لا بيانات"))
    }

    @Test fun the_region_report_reads_and_says_what_to_check() {
        val r = DriverRegion("SA", true, DriverRegion.pairs("city=riyadh,fix=500,in=0:1,ex=2:1,sh=16:1,pl=0"),
            rideApps = DriverRegion.pairs("j=1:24.1.0,b=0,p=2"))
        val lines = DriverRegion.lines(r, "الرياض").toMap()
        assertEquals("الرياض", lines["المدينة"])
        assertEquals("8 ساعة", lines["عمر موقع السائق"])
        assertEquals("2 · مفعّلة", lines["مناطق أتجنبها"])
        val hints = DriverRegion.hints(r)
        assertTrue(hints.toString(), hints.any { "أقدم من 6 ساعات" in it })
        assertTrue(hints.any { "ذاكرة الأماكن فارغة" in it })
        assertTrue(hints.any { "«مناطق أذهب إليها» بلا أي منطقة" in it })
        assertEquals("جيني 24.1.0 · بولت: غير مثبت · بترا: مثبت حيث لا يقرؤه سبّاق", DriverRegion.rideAppsLine(r.rideApps))
        assertEquals("السعودية", DriverRegion.countryLabel("SA"))
        assertEquals("السعودية (من رقم الجوال)", DriverRegion.countryLine(r))
        // A Google sign-in has no phone number: the mobile network's country the phone reports wins over the default.
        val google = DriverRegion("SA", false, DriverRegion.pairs("cc=jo,city=unknown"))
        assertEquals("الأردن (من شبكة الجوال)", DriverRegion.countryLine(google))
        assertEquals("السعودية (افتراضية: لا رقم جوال)", DriverRegion.countryLine(DriverRegion("SA", false)))
    }

    @Test fun the_city_files_on_the_phone_are_shown_and_missing_ones_named() {
        val ok = DriverRegion("SA", true, DriverRegion.pairs("city=makkah,fix=0,in=0:0,ex=5:1,sh=0:0,pl=4000,nm=4392,ds=180,mp=1,rz=1"))
        val lines = DriverRegion.lines(ok, "مكة").toMap()
        assertEquals("على الجوال", lines["خريطة المدينة دون اتصال"])
        assertEquals("4392 مكان", lines["ملف أسماء الشوارع والأماكن"])
        assertEquals("180 حي", lines["حدود الأحياء"])
        assertEquals("1", lines["المناطق الجاهزة لمدينته على الجوال"])
        assertTrue(DriverRegion.hints(ok).toString(), DriverRegion.hints(ok).none { "لم تصل" in it || "لم تُحمَّل" in it })

        val missing = DriverRegion("SA", true, DriverRegion.pairs("city=makkah,fix=0,in=0:0,ex=5:1,sh=0:0,pl=4000,nm=0,ds=0,mp=0,rz=0"))
        val hints = DriverRegion.hints(missing)
        assertTrue(hints.toString(), hints.any { "ملف أسماء شوارع المدينة لم يصل" in it })
        assertTrue(hints.any { "حدود أحياء المدينة لم تصل" in it })
        assertTrue(hints.any { "خريطة المدينة دون اتصال لم تُحمَّل" in it })
        assertEquals("لم تصل إلى الجوال", DriverRegion.lines(missing, "مكة").toMap()["ملف أسماء الشوارع والأماكن"])

        // An older app's report has no file fields: no file lines and no false «not arrived».
        val old = DriverRegion("SA", true, DriverRegion.pairs("city=makkah,fix=0,in=0:0,ex=5:1,sh=0:0,pl=4000"))
        assertTrue(DriverRegion.lines(old, "مكة").none { it.first == "حدود الأحياء" })
        assertTrue(DriverRegion.hints(old).none { "لم تصل" in it })
    }

    @Test fun an_unknown_city_and_no_report_are_explained() {
        val none = DriverRegion()
        assertTrue(DriverRegion.lines(none, null).isEmpty())
        assertTrue(DriverRegion.hints(none).single().startsWith("لم يصل تقرير المنطقة"))
        val noCity = DriverRegion(region = DriverRegion.pairs("city=unknown,fix=none,in=0:0,ex=1:1,sh=0:0,pl=none"))
        assertTrue(DriverRegion.hints(noCity).any { "مدينة السائق غير معروفة" in it })
        assertTrue(DriverRegion.hints(noCity).any { "لا موقع محفوظ" in it })
    }
}
