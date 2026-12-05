package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** A long ready-zones list in pages of ten with «السابق» and «التالي» (owner, 2026-11-11); a short one is one page. */
class ListPagesTest {
    @Test fun a_short_list_is_one_page() {
        assertEquals(1, ListPages.count(0))
        assertEquals(1, ListPages.count(10))
        assertEquals((1..7).toList(), ListPages.slice((1..7).toList(), 0))
    }

    @Test fun a_long_list_is_cut_in_tens() {
        val items = (1..23).toList()
        assertEquals(3, ListPages.count(23))
        assertEquals((11..20).toList(), ListPages.slice(items, 1))
        assertEquals(listOf(21, 22, 23), ListPages.slice(items, 2))
        assertEquals(emptyList<Int>(), ListPages.slice(items, 5))
    }
}
