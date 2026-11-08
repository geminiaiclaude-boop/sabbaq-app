package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import app.sabbaq.core.engine.DeviceSetup.Family
import app.sabbaq.core.engine.DeviceSetup.Step
import app.sabbaq.core.engine.zones.ZoneAliases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverOptionsTest {
    private fun row(top: Int, left: Int = 40) = Bounds(left, top, left + 300, top + 60)
    private fun root(vararg kids: FakeNode) = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = kids.toList())
    private fun toggle(top: Int, on: Boolean) = FakeNode(className = "android.widget.Switch", isCheckable = true, isChecked = on, isClickable = true, rect = row(top, 800))

    // Trip mode.
    @Test fun petra_goes_offline_in_order_and_stops() {
        val go = FakeNode(text = "انتقل إلى وضع عدم الإتاحة", isClickable = true)
        assertSame(go, (TripMode.petraStep(root(go)) as TripStep.Tap).node)
        val confirm = FakeNode(text = "تأكيد", isClickable = true)
        assertSame(confirm, (TripMode.petraStep(root(FakeNode(text = "هل تريد الانتقال إلى عدم الإتاحة؟"), confirm)) as TripStep.Tap).node)
        assertTrue(TripMode.petraStep(root(FakeNode(text = "أنا غير متاح"))) is TripStep.Done)
    }

    @Test fun an_unknown_screen_is_never_touched() {
        assertTrue(TripMode.petraStep(root(FakeNode(text = "قبول", isClickable = true))) is TripStep.Wait)
        assertTrue("a lone confirm on a trip is not ours", TripMode.petraStep(root(FakeNode(text = "تأكيد", isClickable = true))) is TripStep.Wait)
        assertTrue(TripMode.jeenyStep(root(FakeNode(text = "قبول", isClickable = true)), false) is TripStep.Wait)
    }

    @Test fun jeeny_opens_its_menu_chooses_busy_and_ends_the_connection() {
        val arrow = FakeNode(description = "Arrow Icon", isClickable = true)
        val status = FakeNode(text = "أنت متاح الآن")
        assertSame(arrow, (TripMode.jeenyStep(root(status, arrow), false) as TripStep.Tap).node)
        val cover = FakeNode(isClickable = true, rect = Bounds(0, 1000, 1080, 1100))
        val busy = FakeNode(text = "مشغول", rect = Bounds(100, 1020, 400, 1080))
        val tap = TripMode.jeenyStep(root(status, FakeNode(children = listOf(busy, cover))), true) as TripStep.Tap
        assertSame("a plain label under a clickable sibling", cover, tap.node)
        val end = FakeNode(text = "إنهاء الاتصال", isClickable = true)
        assertSame(end, (TripMode.jeenyStep(root(end), true) as TripStep.Tap).node)
        assertTrue(TripMode.jeenyStep(root(FakeNode(text = "أنت غير متاح الآن")), true) is TripStep.Done)
    }

    @Test fun trip_mode_pairs_only_jeeny_and_petra() {
        assertEquals(RideApp.PETRA, TripMode.otherApp(RideApp.JEENY))
        assertEquals(RideApp.JEENY, TripMode.otherApp(RideApp.PETRA))
        assertNull(TripMode.otherApp(RideApp.BOLT))
    }

    // Families.
    @Test fun every_family_is_told_apart() {
        assertEquals(Family.XIAOMI, DeviceSetup.familyOf("Xiaomi", "Redmi"))
        assertEquals(Family.XIAOMI, DeviceSetup.familyOf("POCO"))
        assertEquals(Family.OPPO, DeviceSetup.familyOf("OPPO", "oppo"))
        assertEquals(Family.REALME, DeviceSetup.familyOf("OPPO", "realme"))
        assertEquals(Family.ONEPLUS, DeviceSetup.familyOf("OnePlus"))
        assertEquals(Family.VIVO, DeviceSetup.familyOf("vivo", "iQOO"))
        assertEquals(Family.HUAWEI, DeviceSetup.familyOf("HUAWEI"))
        assertEquals(Family.HONOR, DeviceSetup.familyOf("HONOR"))
        assertEquals(Family.TRANSSION, DeviceSetup.familyOf("INFINIX MOBILITY", "Infinix"))
        assertEquals(Family.TRANSSION, DeviceSetup.familyOf("TECNO"))
        assertEquals(Family.SAMSUNG, DeviceSetup.familyOf("samsung"))
        assertEquals(Family.OTHER, DeviceSetup.familyOf("Google"))
    }

    @Test fun each_family_has_its_steps_and_packages() {
        for (f in Family.values().filter { it != Family.OTHER }) {
            assertTrue(f.name, Step.AUTOSTART in DeviceSetup.steps(f))
            assertTrue(f.name, DeviceSetup.packages(f).isNotEmpty())
        }
        assertEquals(listOf(Step.BATTERY), DeviceSetup.steps(Family.OTHER))
    }

    // Reading the settings.
    private fun appRow(on: Boolean) = arrayOf(FakeNode(text = "سبّاق", rect = row(500)), toggle(505, on))

    @Test fun autostart_is_true_only_with_this_apps_switch_on() {
        val title = FakeNode(text = "التشغيل التلقائي", rect = row(100))
        assertTrue(DeviceSetup.isCorrect(Family.XIAOMI, Step.AUTOSTART, root(title, *appRow(true))))
        assertFalse(DeviceSetup.isCorrect(Family.XIAOMI, Step.AUTOSTART, root(title, *appRow(false))))
        val other = root(title, FakeNode(text = "واتساب", rect = row(500)), toggle(505, true))
        assertFalse("another app's switch", DeviceSetup.isCorrect(Family.XIAOMI, Step.AUTOSTART, other))
        assertFalse("the right switch on the wrong screen", DeviceSetup.isCorrect(Family.XIAOMI, Step.AUTOSTART, root(*appRow(true))))
    }

    @Test fun battery_rules_by_skin() {
        val choice = FakeNode(text = "بدون قيود", isSelected = true, rect = row(300))
        assertTrue(DeviceSetup.isCorrect(Family.XIAOMI, Step.BATTERY, root(choice)))
        assertFalse(DeviceSetup.isCorrect(Family.XIAOMI, Step.BATTERY, root(FakeNode(text = "بدون قيود", rect = row(300)))))
        assertTrue(DeviceSetup.isCorrect(Family.OPPO, Step.BATTERY, root(FakeNode(text = "السماح بالنشاط في الخلفية", rect = row(300)), toggle(305, true))))
        assertFalse(DeviceSetup.isCorrect(Family.OPPO, Step.BATTERY, root(FakeNode(text = "السماح بالنشاط في الخلفية", rect = row(300)), toggle(305, false))))
        assertTrue(DeviceSetup.isCorrect(Family.TRANSSION, Step.BATTERY, root(FakeNode(text = "سبّاق", rect = row(100)), choice)))
        assertFalse("no app on the page", DeviceSetup.isCorrect(Family.TRANSSION, Step.BATTERY, root(choice)))
    }

    @Test fun switches_that_must_be_off() {
        val freeze = FakeNode(text = "التجميد السريع", rect = row(100))
        assertTrue(DeviceSetup.isCorrect(Family.REALME, Step.CLEANUP, root(freeze, *appRow(false))))
        assertFalse(DeviceSetup.isCorrect(Family.REALME, Step.CLEANUP, root(freeze, *appRow(true))))
        val launch = FakeNode(text = "تشغيل التطبيقات", rect = row(100))
        assertTrue("manual launch means its switch is off", DeviceSetup.isCorrect(Family.HUAWEI, Step.AUTOSTART, root(launch, *appRow(false))))
        assertFalse(DeviceSetup.isCorrect(Family.HONOR, Step.AUTOSTART, root(launch, *appRow(true))))
    }

    @Test fun samsung_lists_this_app_outside_the_picker() {
        val list = FakeNode(text = "Never sleeping apps", rect = row(100))
        val app = FakeNode(text = "Sabbaq", rect = row(500))
        assertTrue(DeviceSetup.isCorrect(Family.SAMSUNG, Step.AUTOSTART, root(list, app)))
        assertFalse(DeviceSetup.isCorrect(Family.SAMSUNG, Step.AUTOSTART, root(list, FakeNode(text = "Select apps", rect = row(200)), app)))
        assertFalse(DeviceSetup.isCorrect(Family.SAMSUNG, Step.AUTOSTART, root(list)))
    }

    @Test fun moving_uses_menu_entries_and_never_a_switch() {
        val entry = FakeNode(text = "استخدام البطارية", isClickable = true, rect = row(300))
        assertSame(entry, DeviceSetup.nextEntry(Family.OPPO, Step.BATTERY, root(entry), emptySet())!!.second)
        assertNull("each entry once", DeviceSetup.nextEntry(Family.OPPO, Step.BATTERY, root(entry), setOf("استخدام البطارية")))
        val onSwitch = FakeNode(text = "البطارية", isClickable = true, rect = row(300))
        assertNull("a row with a switch", DeviceSetup.nextEntry(Family.OPPO, Step.BATTERY, root(onSwitch, toggle(305, true)), emptySet()))
        val list = FakeNode(text = "سبّاق", isClickable = true, rect = row(500))
        assertSame("a plain list opens this app", list, DeviceSetup.nextEntry(Family.OPPO, Step.BATTERY, root(list), emptySet())!!.second)
    }

    @Test fun a_failed_check_reports_the_screen_shape_and_no_text() {
        val shape = DeviceSetup.shape(root(FakeNode(text = "واتساب", rect = row(500)), toggle(505, false)))
        assertEquals("app=0,tog=1", shape)
        assertEquals("app=1,tog=1", DeviceSetup.shape(root(*appRow(true))))
        assertFalse("واتساب" in shape)
    }

    // Aliases.
    private val zones = """[{"name":"A","active":true,"points":[[0,0],[0,1],[1,1]],"aliases":["الجامعة الاردنية","UJ"]},
        {"name":"B","active":false,"points":[[0,0],[0,1],[1,1]],"aliases":["العبدلي"]}]"""

    @Test fun an_alias_matches_whole_words_of_active_zones() {
        assertTrue(ZoneAliases.matches("قرب الجامعة الأردنية، عمان", zones))
        assertTrue(ZoneAliases.matches("Gate 3 UJ campus", zones))
        assertFalse("inside a longer word", ZoneAliases.matches("Bujairi Terrace", zones))
        assertFalse("a stopped zone", ZoneAliases.matches("مول العبدلي", zones))
        assertFalse(ZoneAliases.matches(null, zones))
        assertFalse("no aliases at all", ZoneAliases.matches("الجامعة", """[{"name":"A","points":[]}]"""))
        assertFalse("broken text", ZoneAliases.matches("الجامعة", "aliases["))
    }

    @Test fun aliases_are_cleaned_when_saved() {
        assertEquals(listOf("UJ", "الجامعة"), ZoneAliases.clean(listOf(" UJ ", "uj", "ا", "الجامعة", "")))
        assertEquals(ZoneAliases.MAX_PER_ZONE, ZoneAliases.clean((1..30).map { "name$it" }).size)
    }

    // Support report.
    @Test fun the_report_says_the_state_and_nothing_about_a_person() {
        val text = SupportReport.build(SupportReport.Facts("2.0.6", "samsung SM-A1", "14 (34)", Family.SAMSUNG, "605f2620-aaaa-bbbb", "subscribed", true, true, false,
            false, true, true, listOf("samsung_autostart"), "JEENY", listOf("jeeny"), "ep3", true, false, true, "5s", null, null, "service_paused", "no_minutes", "2026-11-07 10:00"))
        assertTrue("Service running: false" in text)
        assertTrue("Account: 605f2620\n" in text)
        assertFalse("aaaa" in text)
        assertTrue("Pending setup: samsung_autostart" in text)
        assertEquals("-", SupportReport.shortAccount(null))
    }

    // Petra and Bolt against the other engine.
    @Test fun petra_bare_numbers_on_their_own_ids() {
        val ride = PetraScreenReader().read(root(
            FakeNode(text = "6.5", viewId = "x:id/estimated_trip_price", rect = row(1200)),
            FakeNode(text = "5", viewId = "x:id/estimated_time_to_pick_up", rect = row(1300)),
            FakeNode(text = "قبول", viewId = "x:id/accept_button", isClickable = true, rect = row(2200))), 2400)
        assertEquals(6.5, ride!!.price!!, 0.001)
        assertEquals(5, ride.minutes)
    }

    @Test fun petra_jd_and_a_split_card_fare() {
        fun price(vararg kids: FakeNode) = PetraScreenReader().read(root(*kids, FakeNode(text = "4 دقائق", viewId = "x:id/estimated_time_to_pick_up", rect = row(1500)),
            FakeNode(text = "قبول", viewId = "x:id/accept_button", isClickable = true, rect = row(2200))), 2400)!!.price
        assertEquals(7.0, price(FakeNode(text = "7 JD", rect = row(1200)))!!, 0.001)
        assertEquals(8.25, price(FakeNode(text = "8.25", rect = row(1200, 40)), FakeNode(text = "د.أ", rect = row(1204, 400)))!!, 0.001)
    }

    @Test fun bolt_keeps_trying_longer() {
        assertEquals(8, PostClickRetry.delays("bolt").size)
        assertEquals(560L, PostClickRetry.delays("bolt").last())
        assertEquals(3, PostClickRetry.delays("jeeny").size)
        assertEquals(150L, PartialFrame.priceHoldMs(true, null, true, 0L, EnginePolicy.DEFAULT.timing.boltPriceHoldMs))
    }

    // Privacy of the sample.
    @Test fun a_name_before_a_rating_or_a_street_before_its_number_stays_masked() {
        fun beside(raw: String) = ScreenSampler.redact(raw, clickable = false, known = emptySet(), besideNumber = true)
        assertEquals("اااا 4.9", beside("أحمد 4.9"))
        assertEquals("اااا 5", beside("أحمد 5"))
        assertEquals("اااا 15", beside("شارع 15"))
        assertEquals("15 اااا", beside("15 شارع"))
        assertEquals("5 دقيقتين", beside("5 دقيقتين"))
        assertEquals("25.50 ريالن", beside("25.50 ريالن"))
        assertEquals("ريالن 25.50", beside("ريالن 25.50"))
    }
}
