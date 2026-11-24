package app.sabbaq.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Owner, 2026-11-17: «طلبات الدفع بالتحويل» had parts cut off. Its four status chips sat in a plain Row, wider than a
 * phone's card, so the last ones were clipped and could not be pressed. Chips made from a list wrap (FlowRow) or scroll.
 */
class ChipRowsWrapTest {
    private val chip = Regex("""\b(SabbaqChip|FilterChip)\(""")
    private val container = Regex("""\b(Row|FlowRow|LazyRow|Column)\(""")

    /** Each chip drawn in a loop whose nearest container is a plain Row that does not scroll. */
    private fun clipped(text: String): List<Int> {
        val lines = text.lines()
        val found = mutableListOf<Int>()
        lines.forEachIndexed { i, line ->
            if (!chip.containsMatchIn(line) || "fun " in line) return@forEachIndexed
            val from = (i downTo maxOf(0, i - 6)).firstOrNull { "forEach" in lines[it] } ?: return@forEachIndexed
            val at = (from downTo maxOf(0, from - 4)).firstOrNull { container.containsMatchIn(lines[it]) } ?: return@forEachIndexed
            val row = lines[at]
            if (Regex("""(^|[^A-Za-z.])Row\(""").containsMatchIn(row) && "horizontalScroll" !in row) found += at + 1
        }
        return found.distinct()
    }

    @Test fun chips_from_a_list_wrap_or_scroll_everywhere() {
        // The shared screens and the administration app's (admin/, owner 2026-11-23): both are checked, never one alone.
        val roots = listOf(File("src/main/java/app/sabbaq/ui"), File("../admin/src/main/java/app/sabbaq/ui"))
        roots.forEach { assertTrue("missing ${it.path}", it.isDirectory) }
        val offenders = roots.asSequence().flatMap { it.walkTopDown() }.filter { it.extension == "kt" }
            .flatMap { f -> clipped(f.readText()).map { "${f.name}:$it" } }.toList()
        assertEquals("chip rows that clip on a phone: $offenders", emptyList<String>(), offenders)
    }

    @Test fun the_check_catches_the_payment_requests_row_as_it_was() {
        val before = """
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("pending" to "a", "approved" to "b").forEach { (key, label) ->
                    SabbaqChip(selected = status == key, onClick = { status = key }, label = { Text(label) })
                }
            }
        """.trimIndent()
        assertEquals(listOf(1), clipped(before))
        assertTrue(clipped(before.replace("Row(horizontalArrangement", "FlowRow(horizontalArrangement")).isEmpty())
        assertTrue(clipped(before.replace("Row(horizontalArrangement", "Row(Modifier.horizontalScroll(s), horizontalArrangement")).isEmpty())
    }

    @Test fun the_payment_requests_status_chips_wrap() {
        val card = File("../admin/src/main/java/app/sabbaq/ui/admin/AdminPaymentsCard.kt").readText()
        val at = card.indexOf("listOf(\"pending\" to")
        assertTrue("FlowRow(" in card.substring(card.lastIndexOf('\n', card.lastIndexOf('\n', at) - 1), at))
    }
}
