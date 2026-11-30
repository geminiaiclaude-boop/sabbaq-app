package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Riyadh's district boundaries as Overpass returned them on 2026-10-31 (trimmed to Al Olaya, its
 * municipality and two other districts): «استخدم حدود العليا» finds Al Olaya from the stored
 * boundaries, without asking the public map servers that took 22-40 s or nothing.
 */
class RiyadhDistrictsTest {
    private val body = listOf(
        "{\"elements\":[{\"type\":\"relation\",\"id\":8835054,\"tags\":{\"admin_level\":\"9\",\"boundary\":\"administrative\",\"name\":\"بلدية العليا\",\"name:en\":\"Municipality of Ol",
        "aya\"},\"members\":[{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.69399,\"lon\":46.72552},{\"lat\":24.69433,\"lon\":46.72729},{\"lat\":24.69475,\"lon\":46.729",
        "58},{\"lat\":24.69485,\"lon\":46.73004}]},{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.68469,\"lon\":46.738},{\"lat\":24.68683,\"lon\":46.73346},{\"lat\":24",
        ".69528,\"lon\":46.73161},{\"lat\":24.69578,\"lon\":46.73249},{\"lat\":24.69631,\"lon\":46.7333},{\"lat\":24.69696,\"lon\":46.73429},{\"lat\":24.69826,\"lon\":46.73625},",
        "{\"lat\":24.70024,\"lon\":46.73923},{\"lat\":24.70211,\"lon\":46.74205},{\"lat\":24.70414,\"lon\":46.74512},{\"lat\":24.70504,\"lon\":46.74656},{\"lat\":24.70564,\"lon\":",
        "46.74754},{\"lat\":24.70677,\"lon\":46.74936},{\"lat\":24.70757,\"lon\":46.75065},{\"lat\":24.70882,\"lon\":46.75268},{\"lat\":24.70961,\"lon\":46.75395},{\"lat\":24.71",
        "236,\"lon\":46.75833},{\"lat\":24.71348,\"lon\":46.76014},{\"lat\":24.71449,\"lon\":46.76169}]},{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.761,\"lon\":46.",
        "64724},{\"lat\":24.75708,\"lon\":46.64921},{\"lat\":24.74882,\"lon\":46.65339},{\"lat\":24.74653,\"lon\":46.65456},{\"lat\":24.7446,\"lon\":46.65553},{\"lat\":24.74076,",
        "\"lon\":46.65746},{\"lat\":24.73743,\"lon\":46.65915},{\"lat\":24.73052,\"lon\":46.66265},{\"lat\":24.72779,\"lon\":46.66403},{\"lat\":24.71817,\"lon\":46.66888},{\"lat\"",
        ":24.71728,\"lon\":46.66934},{\"lat\":24.71616,\"lon\":46.66989},{\"lat\":24.71468,\"lon\":46.67062},{\"lat\":24.71365,\"lon\":46.67112},{\"lat\":24.71233,\"lon\":46.671",
        "81},{\"lat\":24.69006,\"lon\":46.68308},{\"lat\":24.67882,\"lon\":46.68876},{\"lat\":24.6784,\"lon\":46.68895},{\"lat\":24.67764,\"lon\":46.68936},{\"lat\":24.67554,\"lo",
        "n\":46.69045},{\"lat\":24.67404,\"lon\":46.69116},{\"lat\":24.67311,\"lon\":46.69163},{\"lat\":24.67203,\"lon\":46.6922},{\"lat\":24.67149,\"lon\":46.69253},{\"lat\":24.",
        "67103,\"lon\":46.69286},{\"lat\":24.67069,\"lon\":46.69314},{\"lat\":24.67034,\"lon\":46.69346},{\"lat\":24.66972,\"lon\":46.69415},{\"lat\":24.66825,\"lon\":46.69576}]",
        "},{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.761,\"lon\":46.64724},{\"lat\":24.76228,\"lon\":46.65028},{\"lat\":24.76337,\"lon\":46.65284},{\"lat\":24.763",
        "78,\"lon\":46.65378},{\"lat\":24.76918,\"lon\":46.66664},{\"lat\":24.76991,\"lon\":46.66838},{\"lat\":24.77035,\"lon\":46.66938},{\"lat\":24.77751,\"lon\":46.68638},{\"l",
        "at\":24.78409,\"lon\":46.70204},{\"lat\":24.78506,\"lon\":46.70435},{\"lat\":24.78669,\"lon\":46.70817},{\"lat\":24.79026,\"lon\":46.71674},{\"lat\":24.79262,\"lon\":46.",
        "7223}]},{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.71449,\"lon\":46.76169},{\"lat\":24.71522,\"lon\":46.76126},{\"lat\":24.71708,\"lon\":46.76031},{\"lat",
        "\":24.7188,\"lon\":46.75944},{\"lat\":24.72194,\"lon\":46.75786},{\"lat\":24.72706,\"lon\":46.75529},{\"lat\":24.72949,\"lon\":46.75406},{\"lat\":24.73615,\"lon\":46.750",
        "71},{\"lat\":24.74005,\"lon\":46.74874},{\"lat\":24.7434,\"lon\":46.74704},{\"lat\":24.74536,\"lon\":46.74605},{\"lat\":24.75038,\"lon\":46.74351},{\"lat\":24.75469,\"lo",
        "n\":46.7413},{\"lat\":24.75979,\"lon\":46.73883},{\"lat\":24.76196,\"lon\":46.73765},{\"lat\":24.76603,\"lon\":46.73558},{\"lat\":24.76952,\"lon\":46.73384},{\"lat\":24.",
        "77618,\"lon\":46.73059},{\"lat\":24.77761,\"lon\":46.72988},{\"lat\":24.78113,\"lon\":46.72809},{\"lat\":24.78484,\"lon\":46.72621},{\"lat\":24.79262,\"lon\":46.7223}]}",
        "]},{\"type\":\"relation\",\"id\":13254417,\"tags\":{\"admin_level\":\"10\",\"boundary\":\"administrative\",\"name\":\"العليا\",\"name:en\":\"Al Olaya District\"},\"members\":[{",
        "\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.67882,\"lon\":46.68876},{\"lat\":24.67824,\"lon\":46.68738},{\"lat\":24.67723,\"lon\":46.68499},{\"lat\":24.6771",
        "4,\"lon\":46.68476},{\"lat\":24.67675,\"lon\":46.68379},{\"lat\":24.67644,\"lon\":46.68282},{\"lat\":24.67622,\"lon\":46.68208},{\"lat\":24.67587,\"lon\":46.68081},{\"la",
        "t\":24.67563,\"lon\":46.67951},{\"lat\":24.67546,\"lon\":46.6784},{\"lat\":24.67545,\"lon\":46.67821},{\"lat\":24.67578,\"lon\":46.6782},{\"lat\":24.67605,\"lon\":46.678",
        "22},{\"lat\":24.67733,\"lon\":46.67834},{\"lat\":24.6777,\"lon\":46.67837},{\"lat\":24.67812,\"lon\":46.67837},{\"lat\":24.67851,\"lon\":46.67833},{\"lat\":24.67896,\"lo",
        "n\":46.67824},{\"lat\":24.67928,\"lon\":46.67815},{\"lat\":24.67967,\"lon\":46.67798},{\"lat\":24.68116,\"lon\":46.67722},{\"lat\":24.68218,\"lon\":46.67671},{\"lat\":24",
        ".6847,\"lon\":46.67546},{\"lat\":24.68594,\"lon\":46.67484},{\"lat\":24.68788,\"lon\":46.67387},{\"lat\":24.69155,\"lon\":46.67198},{\"lat\":24.69281,\"lon\":46.67138},",
        "{\"lat\":24.69492,\"lon\":46.67033},{\"lat\":24.69833,\"lon\":46.66859},{\"lat\":24.69848,\"lon\":46.66851},{\"lat\":24.69974,\"lon\":46.66788},{\"lat\":24.70214,\"lon\":",
        "46.66667},{\"lat\":24.70505,\"lon\":46.66518},{\"lat\":24.70543,\"lon\":46.66499},{\"lat\":24.70759,\"lon\":46.66392},{\"lat\":24.70838,\"lon\":46.66352},{\"lat\":24.71",
        "022,\"lon\":46.6678},{\"lat\":24.71134,\"lon\":46.67048},{\"lat\":24.71205,\"lon\":46.67196},{\"lat\":24.71257,\"lon\":46.67309},{\"lat\":24.71654,\"lon\":46.68194},{\"l",
        "at\":24.71641,\"lon\":46.68201},{\"lat\":24.71436,\"lon\":46.68309},{\"lat\":24.7142,\"lon\":46.68317},{\"lat\":24.70792,\"lon\":46.68648},{\"lat\":24.70632,\"lon\":46.6",
        "8733},{\"lat\":24.70658,\"lon\":46.68796},{\"lat\":24.7075,\"lon\":46.6902},{\"lat\":24.7076,\"lon\":46.69045},{\"lat\":24.70595,\"lon\":46.69125},{\"lat\":24.70185,\"lo",
        "n\":46.69191},{\"lat\":24.69331,\"lon\":46.69614},{\"lat\":24.69689,\"lon\":46.70334},{\"lat\":24.6861,\"lon\":46.6991},{\"lat\":24.68532,\"lon\":46.69893},{\"lat\":24.6",
        "8432,\"lon\":46.69924},{\"lat\":24.68342,\"lon\":46.69967},{\"lat\":24.67878,\"lon\":46.70191},{\"lat\":24.67744,\"lon\":46.70245},{\"lat\":24.67664,\"lon\":46.7028},{\"",
        "lat\":24.67586,\"lon\":46.70316}]},{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.67469,\"lon\":46.70273},{\"lat\":24.67396,\"lon\":46.70216},{\"lat\":24.672",
        "54,\"lon\":46.70091},{\"lat\":24.67149,\"lon\":46.69983},{\"lat\":24.67017,\"lon\":46.69833},{\"lat\":24.67006,\"lon\":46.6982},{\"lat\":24.66998,\"lon\":46.6981},{\"lat",
        "\":24.66997,\"lon\":46.69809},{\"lat\":24.66991,\"lon\":46.69803},{\"lat\":24.66934,\"lon\":46.69736},{\"lat\":24.66825,\"lon\":46.69576},{\"lat\":24.66972,\"lon\":46.69",
        "415},{\"lat\":24.67034,\"lon\":46.69346},{\"lat\":24.67069,\"lon\":46.69314},{\"lat\":24.67103,\"lon\":46.69286},{\"lat\":24.67149,\"lon\":46.69253},{\"lat\":24.67203,\"",
        "lon\":46.6922},{\"lat\":24.67311,\"lon\":46.69163},{\"lat\":24.67314,\"lon\":46.69161},{\"lat\":24.67404,\"lon\":46.69116},{\"lat\":24.67554,\"lon\":46.69045},{\"lat\":2",
        "4.67764,\"lon\":46.68936},{\"lat\":24.6784,\"lon\":46.68895},{\"lat\":24.67882,\"lon\":46.68876}]}]},{\"type\":\"relation\",\"id\":13253978,\"tags\":{\"admin_level\":\"10\"",
        ",\"boundary\":\"administrative\",\"name\":\"القدس\",\"name:en\":\"Al Qouds District\"},\"members\":[{\"type\":\"way\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.74005,\"lon\":4",
        "6.74874},{\"lat\":24.7434,\"lon\":46.74704},{\"lat\":24.74536,\"lon\":46.74605},{\"lat\":24.75038,\"lon\":46.74351},{\"lat\":24.75469,\"lon\":46.7413},{\"lat\":24.75979",
        ",\"lon\":46.73883},{\"lat\":24.76048,\"lon\":46.74046},{\"lat\":24.76166,\"lon\":46.74326},{\"lat\":24.76209,\"lon\":46.74437},{\"lat\":24.76265,\"lon\":46.74587},{\"lat",
        "\":24.76355,\"lon\":46.74821},{\"lat\":24.76456,\"lon\":46.7509},{\"lat\":24.76534,\"lon\":46.75293},{\"lat\":24.76564,\"lon\":46.75373},{\"lat\":24.76619,\"lon\":46.755",
        "16},{\"lat\":24.7669,\"lon\":46.75703},{\"lat\":24.76717,\"lon\":46.75777},{\"lat\":24.7677,\"lon\":46.75912},{\"lat\":24.75686,\"lon\":46.7672},{\"lat\":24.75625,\"lon\"",
        ":46.76762},{\"lat\":24.75597,\"lon\":46.76783},{\"lat\":24.75567,\"lon\":46.76805},{\"lat\":24.7531,\"lon\":46.76996},{\"lat\":24.74005,\"lon\":46.74874}]}]},{\"type\":",
        "\"relation\",\"id\":13253979,\"tags\":{\"admin_level\":\"10\",\"boundary\":\"administrative\",\"name\":\"الروضة\",\"name:en\":\"Al Rawdah District\"},\"members\":[{\"type\":\"wa",
        "y\",\"role\":\"outer\",\"geometry\":[{\"lat\":24.74005,\"lon\":46.74874},{\"lat\":24.7531,\"lon\":46.76996},{\"lat\":24.75139,\"lon\":46.77128},{\"lat\":24.75063,\"lon\":46.",
        "77186},{\"lat\":24.75061,\"lon\":46.77187},{\"lat\":24.74703,\"lon\":46.77454},{\"lat\":24.73752,\"lon\":46.7816},{\"lat\":24.73018,\"lon\":46.787},{\"lat\":24.72794,\"l",
        "on\":46.78339},{\"lat\":24.72491,\"lon\":46.77851},{\"lat\":24.71449,\"lon\":46.76169},{\"lat\":24.71522,\"lon\":46.76126},{\"lat\":24.71708,\"lon\":46.76031},{\"lat\":2",
        "4.7188,\"lon\":46.75944},{\"lat\":24.72194,\"lon\":46.75786},{\"lat\":24.72706,\"lon\":46.75529},{\"lat\":24.72949,\"lon\":46.75406},{\"lat\":24.73615,\"lon\":46.75071}",
        ",{\"lat\":24.74005,\"lon\":46.74874}]}]}]}",
    ).joinToString("")

    @Test fun the_olaya_point_lies_in_the_olaya_district_not_its_municipality() {
        val districts = CityIndex.parseDistricts(body)
        // Olaya, Al Quds, Al Rawdah. The municipality's map stops 4.6 km short of closing (longer than any edge it draws):
        // a chord across its districts, so it is no outline (audit 27 M-02); Olaya's 137 m gap closes.
        assertEquals(3, districts.size)
        val d = CityIndex.districtAround(districts, 24.693086, 46.684508)
        assertNotNull(d)
        assertEquals(10, d!!.level)
        assertTrue(d.name, d.name.contains("العليا"))
        assertTrue(d.ring.size in 3..60)
    }

    @Test fun a_timed_out_server_is_no_answer_not_an_empty_city() {
        assertTrue(CityIndex.overpassGaveUp("""{"elements":[],"remark":"runtime error: Query timed out in \"query\" at line 1 after 26 seconds."}"""))
        assertTrue(CityIndex.overpassGaveUp("<html>busy</html>"))
        assertTrue(!CityIndex.overpassGaveUp("""{"elements":[]}"""))
        // Audit A2-08: JSON without an elements list is no answer.
        assertTrue(CityIndex.overpassGaveUp("""{"remark":"busy"}"""))
    }

    @Test fun stored_districts_round_trip_and_a_point_outside_all_finds_none() {
        val districts = CityIndex.parseDistricts(body)
        val back = CityIndex.decodeDistricts(CityIndex.encodeDistricts("الرياض", 1_000L, districts))!!
        assertEquals("الرياض", back.first)
        assertEquals(districts.size, back.third.size)
        assertEquals(districts.map { it.name }, back.third.map { it.name })
        assertNull(CityIndex.districtAround(back.third, 21.5, 39.2))
        assertTrue(CityIndex.districtsQuery(GeoBox(24.45, 46.45, 25.05, 47.05)).contains("(24.45,46.45,25.05,47.05)"))
    }
}
