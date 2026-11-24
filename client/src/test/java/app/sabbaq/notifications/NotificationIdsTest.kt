package app.sabbaq.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every phone notification has its own id: two that share one replace each other (the paused-offer reminder took the
 * floating button's 1004, the setup reminder the update notice's 1005), and with the same request code and intent
 * their PendingIntents are one, so a tap opened the wrong page.
 */
class NotificationIdsTest {
    private val sources = listOf(File("src/main/java"), File("../admin/src/main/java")).flatMap { it.walkTopDown().toList() }
        .filter { it.isFile && it.extension == "kt" }
    private val idConst = Regex("""const val (\w*(?:NOTIFICATION|REMINDER)\w*ID)\s*=\s*([\d_]+)""")
    private val literalNotify = Regex("""\.notify\(\s*([\d_]+)\s*,""")

    @Test fun every_notification_id_in_the_app_is_its_own() {
        assertTrue("run from the app module", sources.isNotEmpty())
        val ids = ArrayList<Pair<String, Int>>()
        for (f in sources) {
            val text = f.readText()
            idConst.findAll(text).forEach { ids += "${f.name}:${it.groupValues[1]}" to it.groupValues[2].replace("_", "").toInt() }
            literalNotify.findAll(text).forEach { ids += "${f.name}:notify" to it.groupValues[1].replace("_", "").toInt() }
        }
        assertTrue("the scan finds the app's notifications", ids.size >= 10)
        val clashes = ids.groupBy { it.second }.filterValues { it.size > 1 }
        assertEquals("ids used twice: $clashes", emptyMap<Int, List<Pair<String, Int>>>(), clashes)
    }

    @Test fun the_update_notice_is_its_own_pending_intent() {
        val updater = sources.first { it.name == "UpdateNotifier.kt" }.readText()
        assertTrue("the update intent carries its own action", ".setAction(ACTION_OPEN_UPDATE)" in updater)
    }
}
