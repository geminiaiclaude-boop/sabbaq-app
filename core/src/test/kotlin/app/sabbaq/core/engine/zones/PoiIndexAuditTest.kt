package app.sabbaq.core.engine.zones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The batch-12 audit's place-index findings (docs/AUDIT_BATCH12_VERDICTS.md), each failing on the old code. */
class PoiIndexAuditTest {
    /** A2-04: the kind returned is the chosen point's own; a same-spelt name is not mixed with skeleton guesses. */
    @Test fun a2_04_the_chosen_point_says_how_firm_it_is() {
        val index = PoiIndex.parse("""{
            "muhammad bin salman st":{"lat":24.7000,"lng":46.7000},
            "mahmoud bin salman st":{"lat":24.9000,"lng":46.9000}
        }""")!!
        val near = index.resolve("muhammad ibn salman road", 24.89, 46.89, 60.0)
        assertNotNull(near.point)
        assertEquals("the same-spelt street is chosen even when a guess lies nearer", 24.70, near.point!![0], 0.001)
        assertEquals("exact", near.matchType)
    }

    /** A2-09: «العليا» and «عليا» are one name; «المدينة» beside a district is a city, not the district's word. */
    @Test fun a2_09_the_article_does_not_split_one_name() {
        assertEquals("عليا", PoiIndex.withoutArticle("العليا"))
        assertEquals("الم", PoiIndex.withoutArticle("الم"))
        val index = PoiIndex.parse("""{"عليا":{"lat":24.6900,"lng":46.6850}}""")!!
        val olaya = index.resolve("العليا", 24.70, 46.70, 30.0)
        assertNotNull(olaya.point)
        assertEquals("fuzzy", olaya.matchType)
        assertEquals(PoiIndex.distinctToken(PoiIndex.tokens("حي العزيزيه مكه")), "عزيزيه")
    }
}
