package app.sabbaq.admin

import app.sabbaq.ui.admin.AdminOutgoing
import app.sabbaq.ui.admin.DriverPageTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The report 19 items built after their first verdicts (2026-11-27): the driver page's tabs, the outbox, the narrowed export. */
class AuditOpenItemsTest {
    private fun src(path: String) = File("src/main/java/app/sabbaq/$path").readText().replace("\r\n", "\n")

    /** §7.2أ: every card of the driver page is in one tab, «all» shows every one and is the default. */
    @Test fun driver_page_tabs() {
        assertTrue(DriverPageTab.entries.all { DriverPageTab.ALL.shows(it) })
        assertTrue(DriverPageTab.JOURNEY.shows(DriverPageTab.JOURNEY))
        assertFalse(DriverPageTab.JOURNEY.shows(DriverPageTab.ACCOUNT))
        val page = src("ui/admin/AdminDriversSection.kt").substringAfter("private fun AdminDriverPage(").substringBefore("\n}\n")
        assertTrue("rememberSaveable(driverId) { mutableStateOf(DriverPageTab.ALL) }" in page)
        // Every keyed card but the header is behind a tab: none is missed when a new card is added.
        val keys = Regex("""item\(key = "([a-z_]+)"\)""").findAll(page).map { it.groupValues[1] }.toList() - setOf("loading", "header")
        assertTrue(keys.size >= 14)
        for (k in keys) assertTrue(k, Regex("""tab\.shows\(DriverPageTab\.[A-Z]+\)(?: &&[^
]*?)?\) item\(key = "$k"\)""").containsMatchIn(page))
    }

    /** §7.3أ: a reply shows at once in words of its own state, keeps its id for a retry, and the field is free meanwhile. */
    @Test fun the_support_outbox() {
        val s = src("ui/admin/AdminSupportSection.kt")
        val model = src("ui/admin/AdminModels.kt")
        assertTrue("fun add(item: AdminOutgoing) { outbox = outbox + item }" in model)
        assertTrue("reply = \"\"; staged = null; uploadedPath = null; pendingClientId = null\n                    model.deliver(item, session)" in s)
        assertTrue("sendEnabled = conversation != null && SupportConversation.bodyFor(reply, staged != null) != null," in s)
        assertTrue("AdminRepository.reply(item.thread, item.clientId, item.body," in model)
        assertTrue("update(item.clientId) { it.copy(uploadedPath = path) }" in model)
        // §7.1: sent on the activity's model, so turning the phone does not cut a send half-way.
        assertTrue("viewModelScope.launch" in model)
        assertTrue("val model = adminModel<AdminSupportModel>()" in s && "var staged by model::staged" in s)
        assertFalse("rememberCoroutineScope" in model)
        // The server's copy replaces the bubble: one already in the conversation is not shown twice.
        assertTrue("shown?.messages?.none { it.clientId == o.clientId } != false" in s)
        val o = AdminOutgoing("t", "c", "hi", null)
        assertFalse(o.failed)
        assertEquals("c", o.copy(failed = true).clientId)
        for (key in listOf("ad_outgoing_sending", "ad_outgoing_failed", "ad_outgoing_retry", "ad_outgoing_discard"))
            for (res in listOf("values", "values-ar")) assertTrue("$res $key", "name=\"$key\"" in File("src/main/res/$res/strings.xml").readText())
    }

    /**
     * §7.1: the panel is not rebuilt by turning the phone, a resize or a keyboard, so no section loses what it holds or
     * cuts an action under way; the support outbox, whose send must outlive even a rebuild, is on the activity's model.
     * Language and dark mode still rebuild it (each reads its strings and colours once).
     */
    @Test fun the_panel_keeps_its_state() {
        val m = File("src/main/AndroidManifest.xml").readText()
        val activity = m.substringAfter("android:name=\"app.sabbaq.admin.AdminActivity\"").substringBefore(">")
        val changes = Regex("""android:configChanges="([^"]+)"""").find(activity)!!.groupValues[1].split("|").toSet()
        assertTrue(changes.containsAll(setOf("orientation", "screenSize", "screenLayout", "smallestScreenSize", "keyboardHidden")))
        assertFalse("locale" in changes || "uiMode" in changes)
    }

    /** §8.9: the export takes the table's search and filter; the whole fleet asks as before. */
    @Test fun the_narrowed_export() {
        val repo = src("admin/AdminRepository.kt")
        assertTrue("val narrowed = search.isNotBlank() || filter != DriverFilter.ALL" in repo)
        assertTrue("if (narrowed) { put(\"p_search\", AdminInputs.normalizeDigits(search).trim().take(40)); put(\"p_filter\", filter.wire) }" in repo)
        assertTrue("AdminRepository.exportDrivers(out, q, f, progress)" in src("ui/admin/AdminDriversSection.kt"))
        val sql = File("../supabase/migrations/0142_audit_open_items.sql").readText()
        assertTrue("p_search text, p_filter text) returns jsonb" in sql)
        assertTrue("'searched', v_search is not null" in sql)
    }
}
