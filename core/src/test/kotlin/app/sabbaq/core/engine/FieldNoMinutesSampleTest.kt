package app.sabbaq.core.engine

import app.sabbaq.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Jeeny 24.1.0 offer from the field (sample `miss_no_minutes`, build 2.0.3-20261111.1324, 2026-11-14): fare
 * «⃁ 6.93», «قبول العرض» and «يبعُد دقائق» with no minutes number. Four drivers sent 13 such samples in a week.
 * Redacted as the phone sent it: `depth|class|view id|clickable|enabled|left top right bottom|text`.
 */
class FieldNoMinutesSampleTest {
    private val sample = """
0|FrameLayout||0|1|0 0 1080 2400|
1|DrawerLayout|drawer_layout|0|1|0 0 1080 2400|
2|ViewGroup|app_bar_main|0|1|0 0 1080 2400|
3|ComposeView|no_internet_compose_view|0|1|0 0 1080 0|
3|ViewGroup|container|0|1|0 0 1080 2400|aaaaaaaaaaaaaa
4|View||0|1|0 0 0 0|
4|ComposeView|unread_support_tickets|0|1|540 0 540 0|
4|ComposeView|review_prompt|0|1|540 0 540 0|
4|ComposeView|verified_composable|0|1|36 0 1044 0|
4|ComposeView|destination_tooltip_composable|0|1|569 0 569 0|
4|ComposeView|map_view_compose|0|1|0 0 1080 2400|
4|ComposeView||0|1|0 0 1080 2400|
4|View|destination_tooltip_touch_listener|0|1|0 0 1080 2400|
4|FrameLayout||1|1|0 0 1080 2400|
4|ComposeView|ride_finder|0|1|0 2190 0 2400|
4|ComposeView|session_summary_bottom_sheet|0|1|0 2400 1080 2400|
4|ComposeView|drm_offline_confirmation_sheet|0|1|0 2400 1080 2400|
4|ComposeView|cancel_by_passenger_bottom_sheet|0|1|0 2400 1080 2400|
4|ComposeView|switch_bottom_sheet_composable|0|1|0 2400 1080 2400|
4|ComposeView|home_composable|0|1|0 2400 1080 2400|
5|View||0|1|540 0 540 0|
5|View||0|1|540 0 540 0|
5|View||0|1|36 0 36 0|
5|View||0|1|569 0 569 0|
5|View||0|1|0 0 1080 2400|
5|View||0|1|0 0 1080 2400|
5|View||1|1|0 0 1080 2400|ااااا aaaaaa
5|View||0|1|0 2190 0 2190|
5|View||0|1|0 2400 0 2400|
5|View||0|1|0 2400 0 2400|
5|View||0|1|0 2400 0 2400|
5|View||0|1|0 2400 0 2400|
5|View||0|1|0 2400 0 2400|
6|View||0|1|0 997 1080 2400|aaaaaaaaaaaaaaaaaaa
6|View||1|1|488 799 592 972|اااا ااااااا
7|View||1|0|0 997 1080 2400|
8|View||0|1|0 997 1080 2400|aaaaaaaaaaaaaaaaaaa
8|View||0|1|0 997 1080 1366|aaaaaaaaaaaaaaaaaaaaaaaa
8|View||0|1|0 1366 1080 1834|aaaaaaaaaaaaaaaaaaaaaaa
8|View||0|1|0 1834 1080 2088|aaaaaaaaaaaaaaaaaaaaaaaaa
8|View||1|1|60 2136 1020 2280|
9|View||0|1|210 1057 1080 1146|aaaaaaaaaaaaaaaaaaaaaaa
9|TextView||0|1|210 1146 1080 1281|يبعُد دقائق
9|TextView||0|1|210 1281 1080 1366|aaaaaaaaaaaaaaaaaaaa
9|View||1|1|60 1057 210 1207|aaaaaaaaaaaaaaaaaa
9|View||0|1|0 1366 1080 1834|aaaaaaaaaaaaaaaaaaaaa
9|View||0|1|936 1883 1020 1955|aaaaaaaaaaaaaaaaaaa
9|TextView||0|1|4 1882 936 1955|aa aaaaaa - aaaa aaaaaa aaaa, 6728
9|View||0|1|936 1955 1020 2015|aaaaaaaaaaaaaaaaaaaaaaaaa
9|View||0|1|936 2016 1020 2088|aaaaaaaaaaaaaaaaaaaa
9|TextView||0|1|0 2015 936 2088|aaaa 3127 aaaaaaaaa aaa aaaaaaa, aa aaaa
9|View||0|1|60 2136 1020 2280|aaaaaaaaaaaaaaaaaa
9|View||0|1|309 2136 1020 2280|aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
9|TextView||0|1|401 2167 680 2249|قبول العرض
10|View||0|1|613 1057 1020 1146|aaaaaaaaaaaaaaaaaaaa
10|TextView||0|1|873 1450 996 1523|ااااا
10|View||0|1|936 1574 996 1634|aaaaaaaaaaaaaaaaaaaaa
10|TextView||0|1|282 1559 912 1649|⃁ 6.93
10|View||0|1|222 1574 282 1634|aaaaaaaaaaaaaaaaaa
10|TextView||0|1|84 1568 198 1641|1.05a
10|TextView||0|1|228 1685 996 1750|صافي ااااااا ااا اااااا اااااا اااااا اا
11|TextView||0|1|613 1057 1020 1146|ااااا اااا ااااااا
""".trim()

    private fun root(): SampleReplay.Node = SampleReplay.tree(sample.lines().map { line ->
        val f = line.split('|')
        val b = f[5].split(' ').map { it.toInt() }
        SampleReplay.Node(f[6].ifEmpty { null }, f[1], f[2].ifEmpty { null }, f[3] == "1", f[4] == "1", Bounds(b[0], b[1], b[2], b[3]), f[0].toInt())
    })!!

    @Test fun an_offer_without_a_minutes_number_is_an_offer_with_unknown_minutes() {
        // With a time condition the frame without the number waits for it (c4a88d99, 2026-11-24: Jeeny draws the number a
        // moment later); without one it is decided at once as an offer with unknown minutes.
        assertEquals("no_minutes", SampleReplay.read(root(), "jeeny", EngineConfig(timeEnabled = true, maxTime = 10), "24.1.0").miss)
        for (config in listOf(EngineConfig(), EngineConfig(priceEnabled = true, minPrice = 5.0))) {
            val read = SampleReplay.read(root(), "jeeny", config, "24.1.0")
            println("offer=${read.offer} price=${read.price} min=${read.minutes} miss=${read.miss}")
            assertTrue("missed: ${read.miss}", read.offer)
            assertEquals(6.93, read.price!!, 0.001)
            assertNull(read.minutes)
        }
    }
}
