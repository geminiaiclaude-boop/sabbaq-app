package app.sabbaq.ui.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The administration review (2026-11-20, review admin): each test reads the screen source the way the panel is built
 * and fails on the code before its fix.
 */
class AdminReviewFixesTest {
    private fun src(name: String) = File("src/main/java/app/sabbaq/ui/admin/$name").readText().replace("\r\n", "\n")
    private val adminFiles get() = File("src/main/java/app/sabbaq/ui/admin").listFiles()!!.filter { it.extension == "kt" }

    /** The source of the lambda or block that starts at [anchor], up to its matching close. */
    private fun block(text: String, anchor: String): String {
        val start = text.indexOf(anchor)
        assertTrue("missing: $anchor", start >= 0)
        val open = text.indexOf('{', start)
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '{') depth++
            if (text[i] == '}') { depth--; if (depth == 0) return text.substring(start, i + 1) }
        }
        return text.substring(start)
    }

    // #17 (HIGH): a rollout-percentage chip sent the rollout on one tap; at 100 % the guard promotes it within minutes.
    @Test fun widening_a_rollout_asks_first_and_says_what_100_percent_does() {
        val s = src("AdminEngineSection.kt")
        val chip = s.substring(s.indexOf("listOf(10, 25, 50, 100).forEach"), s.indexOf("ad_make_it_active_for_every"))
        assertTrue("the chip opens the question", "widenAsk = candidate to pct" in chip)
        assertFalse("no rollout from the chip itself", "rollout(" in chip)
        val ask = block(s, "widenAsk?.let")
        assertTrue(ask.contains("AdminConfirm(") && "AdminEngine.rollout(" in ask)
        assertTrue("100 % names the guard's promotion", "if (pct >= 100) stringResource(R.string.ad_widen_ask_all" in ask)
    }

    // #19: the draft was plain `remember` and «start empty» / «start from the active one» overwrote it silently.
    @Test fun the_engine_draft_is_saved_and_not_replaced_without_a_yes() {
        val s = src("AdminEngineSection.kt")
        assertTrue("var draft by rememberSaveable(stateSaver = DraftSaver)" in s)
        assertTrue("fun replaceDraft(next: EngineDraft) { if (draft == draftSource) putDraft(next) else replaceAsk = next }" in s)
        assertFalse("no button replaces the draft directly", Regex("""onClick = \{[^}]*draft = EngineDraft""").containsMatchIn(s))
        assertTrue(block(s, "replaceAsk?.let").contains("AdminConfirm("))
    }

    // #20: a failed stats load read «no data yet».
    @Test fun failed_engine_numbers_are_said_with_a_retry() {
        val s = src("AdminEngineSection.kt")
        assertFalse("AdminEngine.stats(24).onSuccess" in s)
        assertTrue("if (s == null && failed)" in s && "admin-engine-stats-retry" in s)
    }

    // #21: a failed pilot search discarded its reason and looked like «no such driver».
    @Test fun no_failure_notice_is_thrown_away() {
        val dropped = adminFiles.filter { Regex("""onFailure \{ session\.failureOf\(it, ""\) \}""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList<String>(), dropped)
    }

    // #12, #13: extend, reactivate and lift the block ran on one tap; one note went with every later action.
    @Test fun every_access_action_asks_first_and_the_note_is_cleared_after_use() {
        val s = src("AdminDriversSection.kt")
        val card = block(s, "private fun AdminDriverAccessCard(")
        val buttons = card.substring(0, card.indexOf("confirm?.let { what ->"))
        listOf("grantDays(", "setStatus(", "unblockAccount(", "endAccess(", "blockAccount(").forEach {
            assertFalse("$it is reached only from the confirmation", it in buttons)
        }
        assertTrue("""result = success("✓ ${'$'}done"); note = """"" in card)
        assertTrue("the confirmation shows the note", "R.string.ad_ask_with_note" in card)
    }

    // #14: the access note and the one-driver announcement were lost by opening «diagnose the complaint».
    @Test fun driver_drafts_survive_leaving_the_page() {
        assertTrue("var note by rememberSaveable(driverId)" in src("AdminDriversSection.kt"))
        assertTrue("var body by androidx.compose.runtime.saveable.rememberSaveable(driverId)" in src("AdminDriverTools.kt"))
        val panel = src("AdminPanel.kt")
        assertTrue("sections keep their saved state", "pages.SaveableStateProvider(shownSection.name)" in panel)
    }

    // #15: the number check and the password code ran on one tap.
    @Test fun the_number_actions_ask_first() {
        val s = src("AdminDriversSection.kt")
        val account = s.substring(s.indexOf("d.phoneAccount?.let { pa ->"), s.indexOf("resetCode?.let { code ->"))
        assertFalse("verifyPhone(d.row.id" in account || "passwordResetCode(" in account)
        assertTrue("phoneAsk = \"reset\"" in account && "AdminConfirm(" in account)
    }

    // #27: the 15-minute lock replaced the workspace and dropped every draft below it.
    @Test fun the_idle_lock_covers_the_workspace_instead_of_replacing_it() {
        val panel = src("AdminPanel.kt")
        // Kept under the cover, out of reach of touch, TalkBack and the back key (audit A6-03).
        assertTrue("if (access == Access.GRANTED || (everGranted && access != Access.DENIED)) Box(" in panel)
        assertTrue(") { AdminWorkspace(session) }" in panel && "clearAndSetSemantics {}" in panel)
        assertFalse("session.locked != null -> AdminGate" in panel)
        assertTrue("if (covered) AdminCover(" in panel)
    }

    // #22: the lexicon confirmation was one fixed sentence; it names what is added and removed now.
    @Test fun the_lexicon_confirmation_names_the_words_it_changes() {
        val old = app.sabbaq.core.SharedLexicon(version = 3, accept = listOf("قبول", "خذها"), time = listOf("دقيقة"))
        val changes = app.sabbaq.admin.AdminFleet.lexiconChanges(old, listOf(listOf("قبول"), listOf("دقيقة", "min"), emptyList(), emptyList()))
        val text = app.sabbaq.admin.AdminFleet.lexiconChangeText(changes, ar = true)
        assertTrue(text, "«خذها»" in text && "«min»" in text)
        assertTrue(app.sabbaq.admin.AdminFleet.lexiconChanges(old, listOf(old.accept, old.time, emptyList(), emptyList())).isEmpty())
        val card = src("AdminFleetCards.kt")
        assertTrue("AdminAsk(AdminAsk.Kind.LEXICON, AdminFleet.lexiconChangeText(changes, ar))" in card)
    }

    // #23: every reload overwrote the four lexicon fields being edited.
    @Test fun a_reload_keeps_the_lexicon_words_being_typed() {
        val card = src("AdminFleetCards.kt")
        assertTrue("if (now[i] == loaded[i]) fresh[i] else now[i]" in card)
        assertFalse("accept = r.lexicon.accept.joinToString" in card)
    }

    // #24: version report and samples drew their failure in the card; proposals and accept learning were swallowed.
    @Test fun fleet_card_failures_float_and_are_not_read_as_empty() {
        val card = src("AdminFleetCards.kt")
        assertFalse("AdminFleet.proposals().onSuccess" in card || "acceptLearning().onSuccess" in card)
        assertFalse("no failure is drawn inside a fleet card", "message?.let { Text(it" in card)
        assertTrue("if (proposalsFailed)" in card)
    }

    // #25: only the first 8 builds, 10 makers and 8 exit reasons were drawn, with no hint of more.
    @Test fun long_fleet_lists_say_how_many_more() {
        val card = src("AdminFleetCards.kt")
        assertFalse("r.versions.take(8).forEach" in card || "r.makers.take(10).forEach" in card || "kills.take(8).forEach" in card)
        assertTrue("MoreToggle(r.versions.size - 8, allVersions)" in card && "MoreToggle(kills.size - 8, allKills)" in card)
    }

    // #28: a failed load of four statistics cards removed the card (the waiting repair request among them).
    @Test fun a_failed_statistics_card_stays_with_a_retry() {
        val s = src("AdminStatsSection.kt")
        listOf("autohealLog()", "serverHealth()", "journey(app.sabbaq.admin.DriverJourneys.NEW, 30)", "rideAppStats(days, asked)").forEach {
            assertFalse("$it is kept as its Result", "$it.getOrNull()" in s)
        }
        listOf("autoheal", "server", "onboarding", "ride-apps").forEach { assertTrue(it, "\"$it\", {" in s) }
    }

    // #29: the confirmed-accept verdict had no minimum sample: 1 of 2 taps read «needs action».
    @Test fun two_taps_give_no_confirm_verdict() {
        assertEquals(app.sabbaq.admin.AppStats.Health.NO_DATA, app.sabbaq.admin.AppStats.confirmHealth(50, 2))
        assertEquals(app.sabbaq.admin.AppStats.Health.GOOD, app.sabbaq.admin.AppStats.confirmHealth(90, 20))
    }

    // #10: a failed administrators load stayed «loading» with no retry.
    @Test fun a_failed_administrators_load_offers_a_retry() {
        val s = src("AdminControlCards.kt")
        val card = block(s, "internal fun AdminAdminsCard(")
        assertTrue("if (state is AdminUiState.Failed)" in card && "admin-admins-retry" in card)
    }

    // #38: every new message pulled the administrator to the bottom while reading older ones.
    @Test fun a_new_message_does_not_pull_a_reader_down() {
        val s = src("AdminSupportSection.kt")
        assertFalse("LaunchedEffect(count) { if (count > 0) listState.animateScrollToItem(count - 1) }" in s)
        assertTrue("app.sabbaq.ui.SupportScroll.follow(" in s)
        assertFalse("reading row 3 of 40 stays", app.sabbaq.ui.SupportScroll.follow(3, 40, newestIsMine = false))
        assertTrue("an own reply follows", app.sabbaq.ui.SupportScroll.follow(3, 40, newestIsMine = true))
    }

    // #42: paid geocoding was switched by the plain save, and a failed Places load left its switch dead without a word.
    @Test fun paid_geocoding_asks_and_a_places_failure_is_said() {
        val s = src("AdminGeocodeCard.kt")
        assertTrue("if (state?.enabled != enabled) asking = AdminAsk(if (enabled) AdminAsk.Kind.GEOCODE_ON else AdminAsk.Kind.GEOCODE_OFF, run = save)" in s)
        assertFalse("placesSettings().getOrNull()" in s)
        assertTrue("if (placesFailed)" in s)
    }
}
