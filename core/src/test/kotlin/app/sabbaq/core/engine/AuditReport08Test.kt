package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit report 08 (readers, profiles and the decision): the items found true on the code of 2026-11-25. */
class AuditReport08Test {
    private val accept = FakeNode(text = "قبول", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))

    /** UPG-02: an Arabic keyboard separates the words with «،», «؛» or a new line; they were one word that matched nothing. */
    @Test fun a_list_is_cut_at_the_arabic_comma_the_semicolon_and_a_new_line() {
        assertEquals(listOf("المطار", "العليا", "النرجس", "الدرعيه"), DecisionEngine.keywords("المطار، العليا\nالنرجس؛الدرعية"))
        assertEquals(listOf("a", "b"), JeenyLexicon.split("a;b"))
        assertTrue(EngineConfig(destCheckEnabled = true, destKeywords = "،").includeActive.not())
        val include = EngineConfig(destCheckEnabled = true, destKeywords = "المطار، العليا")
        val olaya = ParsedRide(price = 20.0, minutes = 3, acceptNode = accept, addressAmbiguous = false,
            destination = "حي العليا", addresses = listOf("حي الملقا", "حي العليا"))
        assertTrue(DecisionEngine.decide(olaya, include).accept)
        val exclude = EngineConfig(destExcludeEnabled = true, destHomeMode = DestinationMode.EXCLUDE, destExcludeKeywords = "المطار، العليا")
        assertEquals("dest_excluded", DecisionEngine.decide(olaya, exclude).reason)
    }

    /** UPG-01: a rate line carries the accept word and is no accept control. */
    @Test fun a_rate_line_is_no_accept_control() {
        val lex = JeenyLexicon()
        for (t in listOf("acceptance rate: 92%", "نسبة القبول 92%", "معدل الرفض 3%")) assertTrue(t, lex.rule.found(t))
        val rate = FakeNode(text = "Acceptance rate: 92%", isClickable = true, rect = Bounds(60, 1900, 1020, 1990))
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "⃁ 22.50", rect = row(1300)), FakeNode(text = "يبعد 4 دقائق", rect = row(1400)), accept, rate))
        // Collecting addresses walks past the button, so the rate line after it is seen.
        assertSame(accept, JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400, collectAddresses = true)!!.acceptNode)
    }

    /** UPG-01: an Arabic payment word as a word, with Arabic's prefixes and endings; «نقدم» is no cash. */
    @Test fun an_arabic_payment_word_is_a_word_of_its_own() {
        val lex = JeenyLexicon()
        for (t in listOf("نقدم لك مكافأة إضافية", "انتقادات", "تقدير")) assertFalse(t, lex.cash.found(t))
        for (t in listOf("نقدا", "الدفع نقدي", "نقد", "والنقد", "الدفع النقدية")) assertTrue(t, lex.cash.found(t))
        for (t in listOf("بالبطاقة", "البطاقة الائتمانية", "بطاقة")) assertTrue(t, lex.card.found(t))
        assertFalse(lex.card.found("ride_offer_card_earnings"))
    }

    /** UPG-01: Bolt's noise words drop an address only as words: «حي الصافية» and «Cobalt Tower» are addresses. */
    @Test fun bolt_noise_words_are_whole_words() {
        for (address in listOf("حي الصافية، الرياض", "Cobalt Tower, Riyadh")) {
            val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
                FakeNode(text = "21.84 ر.س", viewId = "ee.mtakso.driver:id/categoryPriceInfo", rect = row(1300)),
                FakeNode(text = "3 دقيقة", rect = row(1400)),
                FakeNode(text = "حي النرجس، الرياض", rect = row(1500)),
                FakeNode(text = address, rect = row(1600)),
                FakeNode(text = "قبول", viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))))
            assertEquals(address, BoltScreenReader(EngineConfig()).read(root, 2400)!!.destination)
        }
    }

    /** UPG-04: Bolt's fare grouped by a thousands comma was read as a decimal («1,250 SAR» = 1.25). */
    @Test fun a_thousands_comma_in_a_bolt_fare_is_no_decimal() {
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "1,250 ر.س", viewId = "ee.mtakso.driver:id/categoryPriceInfo", rect = row(1300)),
            FakeNode(text = "3 دقيقة", rect = row(1400)),
            FakeNode(text = "قبول", viewId = "ee.mtakso.driver:id/acceptButton", isClickable = true, rect = Bounds(60, 2150, 1020, 2300))))
        assertEquals(1250.0, BoltScreenReader(EngineConfig()).read(root, 2400)!!.price!!, 1e-9)
        assertEquals(25.5, JeenyLexicon.amount("25,50")!!, 1e-9)
    }

    /** UPG-03: the control beside reject is found on its left too: an Arabic screen mirrors the row. */
    @Test fun the_control_beside_reject_is_found_on_either_side() {
        val reject = FakeNode(text = "رفض", isClickable = true, rect = Bounds(700, 2150, 980, 2300))
        val left = FakeNode(isClickable = true, rect = Bounds(100, 2150, 650, 2300))
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(text = "⃁ 22.50", rect = row(1300)), FakeNode(text = "يبعد 4 دقائق", rect = row(1400)),
            FakeNode(text = "حي العليا، الرياض", rect = row(1500)), left, reject))
        val ride = JeenyScreenReader(EngineConfig()) { 0L }.read(root, 2400, collectAddresses = true)
        assertNotNull(ride)
        assertSame(left, ride!!.acceptNode)
    }

    /** UPG-05: a round trip to the pickup's own place is still checked; an empty destination is an unread one. */
    @Test fun the_pickup_line_alone_leaves_the_exclude_check() {
        val exclude = EngineConfig(destExcludeEnabled = true, destHomeMode = DestinationMode.EXCLUDE, destExcludeKeywords = "مطار")
        val round = ParsedRide(price = 20.0, minutes = 3, acceptNode = accept, addressAmbiguous = false,
            pickup = "مطار الملك خالد", destination = "مطار الملك خالد", addresses = listOf("مطار الملك خالد", "مطار الملك خالد"))
        assertEquals("dest_excluded", DecisionEngine.decide(round, exclude).reason)

        val include = EngineConfig(destCheckEnabled = true, destKeywords = "العليا")
        val blank = ParsedRide(price = 20.0, minutes = 3, acceptNode = accept, addressAmbiguous = false, destination = " ")
        assertTrue(DecisionEngine.decide(blank, include).accept)
        assertFalse(DecisionEngine.decide(blank, include.copy(destIncludeRejectOnUnknown = true)).accept)
    }

    /** UPG-06: harakat, tatweel and invisible marks fold away on both sides; a hyphen between words is a space. */
    @Test fun one_folding_for_harakat_marks_and_separators() {
        assertEquals(ScreenProfiles.fold("يبعد دقائق"), ScreenProfiles.fold("يبعُـد دقائِق"))
        assertEquals(ScreenProfiles.fold("قبول"), ScreenProfiles.fold("قبول"))
        assertEquals(app.sabbaq.core.engine.zones.DistrictMatch.arabicKey("حي الشاطئ"),
            app.sabbaq.core.engine.zones.DistrictMatch.arabicKey("‏حي الشاطئ"))
        assertTrue(DecisionEngine.keywordHit(DecisionEngine.fold("Al-Olaya, Riyadh"), DecisionEngine.keywords("al olaya")))
        assertTrue(DecisionEngine.keywordHit(DecisionEngine.fold("Al Olaya, Riyadh"), DecisionEngine.keywords("al-olaya")))
        assertFalse(DecisionEngine.keywordHit(DecisionEngine.fold("Al-Malqa"), DecisionEngine.keywords("al olaya")))
    }

    /** UPG-07: a profile's payment word never matches an element's name («ride_offer_card_earnings»). */
    @Test fun a_profile_payment_word_skips_element_names() {
        val p = EnginePolicy.parse(kotlinx.serialization.json.Json.parseToJsonElement("""{"version":7,"body":{"schema":5,"profiles":[
            {"id":"jeeny_pay","app":"jeeny","mode":"live","when":[{"starts":"قبول العرض"}],"accept":{"find":[{"starts":"قبول العرض"}]},
             "payment":{"cash":[{"contains":"cash"}],"card":[{"contains":"card"}]}}]}}""") as kotlinx.serialization.json.JsonObject).getOrThrow()
        val root = FakeNode(rect = Bounds(0, 0, 1080, 2400), children = listOf(
            FakeNode(description = "ride_offer_card_earnings", rect = Bounds(0, 1200, 1080, 2400), children = listOf(
                FakeNode(text = "يبعد 4 دقائق", rect = row(1300)),
                FakeNode(text = "⃁ 25.50", rect = row(1400)),
                FakeNode(text = "Cash", rect = row(1500)),
                FakeNode(text = "قبول العرض", isClickable = true, rect = row(2200))))))
        val ride = RideApps.read(RideApp.JEENY, root, 2400, EngineConfig(policy = p), null, { 0L }, minutesSettled = true)!!
        assertEquals("jeeny_pay", ride.profileId)
        assertEquals(Payment.CASH, ride.payment)
    }

    /** UPG-09: «Unnamed Road» then «Riyadh» is one address; «5 min» at the end of an event is worth a read. */
    @Test fun latin_city_lines_join_and_a_bare_min_signals_an_offer() {
        assertEquals(listOf("Unnamed Road, Riyadh", "حي العليا"), SplitAddress.join(listOf("Unnamed Road", "Riyadh", "حي العليا")))
        assertTrue(OfferSignal.WORDS.any { it in "5 min" })
        assertTrue(OfferSignal.WORDS.any { it in "1.250 د.ا" })
    }
}
