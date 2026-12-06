package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.sabbaq.ui.theme.SabbaqTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The administration panel's own screens on a real Android runtime, with no account and no server (Gemini 279 #95: the
 * admin app had no interactive test, only a start check). Each test drives the real composable.
 */
@RunWith(AndroidJUnit4::class)
class AdminFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    @Before fun clean() { AdminToast.reset() }

    /** #80: the lock or a failed check offers sign-out, so an unconfirmable lock never strands the administrator. */
    @Test fun the_lock_offers_sign_out_and_retry() {
        var signedOut = false
        var retried = 0
        compose.setContent { SabbaqTheme { AdminGate("locked", retry = { retried++ }, retryText = "go", signOut = { signedOut = true }) } }
        compose.onNodeWithTag("admin-retry").performClick()
        assertEquals(1, retried)
        compose.onNodeWithTag("admin-gate-sign-out").assertIsDisplayed().performClick()
        assertTrue(signedOut)
    }

    @Test fun no_sign_out_where_none_is_given() {
        compose.setContent { SabbaqTheme { AdminGate("failed", retry = {}) } }
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasTestTag("admin-gate-sign-out")).fetchSemanticsNodes().isEmpty())
    }

    /** An error stays until it is read and tapped; a success goes by itself (audit 18 M4, handbook 17). */
    @Test fun an_error_stays_a_success_goes() {
        compose.mainClock.autoAdvance = false
        compose.setContent { SabbaqTheme { AdminToastHost() } }
        compose.runOnIdle { AdminToast.show(failure("refused")) }
        compose.mainClock.advanceTimeBy(AdminToast.SHOW_MS + 1_000)
        compose.onNodeWithText("refused").assertIsDisplayed()
        compose.onNodeWithTag("admin-toast").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertNull(AdminToast.current) }
        compose.runOnIdle { AdminToast.show(success("saved")) }
        compose.mainClock.advanceTimeBy(AdminToast.SHOW_MS + 1_000)
        compose.runOnIdle { assertNull(AdminToast.current) }
    }

    /** A confirmation runs its action once and closes; «cancel» runs nothing. */
    @Test fun a_confirmation_runs_once_and_cancel_runs_nothing() {
        var ran = 0
        var shown by androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { SabbaqTheme { if (shown) AdminConfirm("Title", "Body", "Do it", onConfirm = { ran++ }, onDismiss = { shown = false }) } }
        compose.onNodeWithText("Do it").performClick()
        compose.runOnIdle { assertEquals(1, ran); assertTrue(!shown) }
        compose.runOnIdle { shown = true }
        compose.onNodeWithText(text(app.sabbaq.R.string.ss_cancel)).performClick()
        compose.runOnIdle { assertEquals(1, ran) }
    }

    /** A list at the server's cap says so; below it nothing is added. */
    @Test fun the_cap_note_shows_only_at_the_cap() {
        var shownCount by androidx.compose.runtime.mutableStateOf(99)
        compose.setContent { SabbaqTheme { AdminCapNote(shownCount, 100) } }
        val note = text(app.sabbaq.admin.R.string.ad_list_capped).substringBefore("%").trim().take(12)
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasText(note, substring = true)).fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { shownCount = 100 }
        compose.onNode(androidx.compose.ui.test.hasText(note, substring = true)).assertIsDisplayed()
    }

    /**
     * «الإعلانات» and one driver's announcement draw the drivers' announcement card as a preview inside the page's scrolling
     * list; the card scrolls itself, and an unbounded vertical scroll there threw and closed the admin app (2026-12-05).
     */
    @Test fun the_announcement_preview_draws_inside_a_scrolling_list() {
        val long = (1..60).joinToString("\n") { "سطر $it" }
        compose.setContent {
            SabbaqTheme {
                androidx.compose.foundation.lazy.LazyColumn {
                    item {
                        app.sabbaq.ui.AnnouncementCard(app.sabbaq.notifications.Announcement(0, "عنوان المعاينة", long, "campaign",
                            listOf(app.sabbaq.notifications.AnnouncementButton("افتح", "app:account"))), onButton = {}, onClose = {})
                    }
                }
            }
        }
        compose.onNodeWithText("عنوان المعاينة").assertIsDisplayed()
    }

    @Test fun the_announcement_preview_draws_inside_a_scrolling_column() {
        compose.setContent {
            SabbaqTheme {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    app.sabbaq.ui.AnnouncementCard(app.sabbaq.notifications.Announcement(0, "معاينة السائق", "نص", "campaign", emptyList()),
                        onButton = {}, onClose = {})
                }
            }
        }
        compose.onNodeWithText("معاينة السائق").assertIsDisplayed()
    }

    /**
     * Every section and part of the panel draws, one after another, with no account and no server: a section that throws
     * while composing or measuring closes the whole admin app (2026-12-05, «الإعلانات»), and no test opened them before.
     */
    @Test fun every_section_draws_without_a_server() {
        val session = AdminSession()
        val names = listOf("home", "stats", "drivers", "payment-requests", "revenue", "codes", "bank", "agents", "support",
            "notifications", "announcements", "social", "road-alerts", "diagnosis", "switches", "offer", "engine", "referrals",
            "releases", "places", "learning", "profiles", "admins", "audit", "security")
        var shown by androidx.compose.runtime.mutableIntStateOf(0)
        compose.setContent {
            SabbaqTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                    androidx.compose.runtime.key(shown) {
                        when (names[shown]) {
                            "home" -> AdminHomeSection(null, null, false, onRefresh = {}, go = {})
                            "stats" -> AdminStatsSection(session, {})
                            "drivers" -> AdminDriversSection(session, { null }, {})
                            "payment-requests" -> AdminScrollPage { AdminPaymentRequestsCard(session) }
                            "revenue" -> AdminScrollPage { AdminRevenueCard(session) }
                            "codes" -> AdminCodesSection(session) {}
                            "bank" -> AdminScrollPage { AdminPaymentSettingsCard(session) }
                            "agents" -> AdminAgentsSection(session) {}
                            "support" -> AdminSupportSection(session, { null }, {}, onUnread = {})
                            "notifications" -> AdminNotificationsSection(session, { null })
                            "announcements" -> AdminAnnouncementsSection(session)
                            "social" -> AdminSocialLinksSection(session)
                            "road-alerts" -> AdminRoadAlertsSection(session)
                            "diagnosis" -> AdminTelemetrySection(session, { null }, {})
                            "switches" -> AdminSwitchesSection(session)
                            "offer" -> AdminPolicySection(session, PolicyPart.OFFER)
                            "engine" -> AdminEngineSection(session)
                            "referrals" -> AdminPolicySection(session, PolicyPart.REFERRALS)
                            "releases" -> AdminPolicySection(session, PolicyPart.RELEASES)
                            "places" -> AdminPolicySection(session, PolicyPart.PLACES)
                            "learning" -> AdminPolicySection(session, PolicyPart.LEARNING)
                            "profiles" -> AdminProfilesSection(session)
                            "admins" -> AdminAdminsCard(session)
                            "audit" -> AdminAuditSection(session)
                            "security" -> AdminSecuritySection(onLockNow = {})
                        }
                    }
                }
            }
        }
        for (i in names.indices) {
            compose.runOnIdle { shown = i }
            // A section that throws fails here, by name.
            runCatching { compose.waitForIdle() }.onFailure { throw AssertionError("section ${names[i]} failed to draw", it) }
        }
    }
}
