package app.sabbaq.stats

import app.sabbaq.telemetry.TelemetryRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #8: signing out cleared the session, the inbox and support only; the decision log (fares and limits),
 * «أرقامك» and the queued telemetry carried no account, so a second account on the phone inherited all three and the
 * first account's events were uploaded under the second one's session.
 */
class AccountSwitchTest {
    @Test fun only_another_account_wipes_the_history() {
        assertTrue(AccountScope.switched("a", "b"))
        assertFalse("the same account keeps its history", AccountScope.switched("a", "a"))
        assertFalse("history from before the stamp belongs to the first account seen", AccountScope.switched(null, "a"))
    }

    @Test fun queued_telemetry_is_never_uploaded_under_another_account() {
        assertTrue(TelemetryRepository.queueOwnerChanged("a", "b"))
        assertFalse(TelemetryRepository.queueOwnerChanged("a", "a"))
        assertFalse(TelemetryRepository.queueOwnerChanged(null, "a"))
        assertFalse("signed out: nothing is uploaded, nothing dropped", TelemetryRepository.queueOwnerChanged("a", null))
        val repo = File("src/main/java/app/sabbaq/telemetry/TelemetryRepository.kt").readText()
        val flush = repo.substring(repo.indexOf("private suspend fun flush("))
        assertTrue("every flush claims the queue first", flush.substring(0, 200).contains("claimQueue(target)"))
    }

    @Test fun every_licence_answer_checks_the_owner() {
        val app = File("src/main/java/app/sabbaq/App.kt").readText()
        assertTrue("AccountScope.onAccount(this, SupabaseClient.accountKey())" in app)
        val scope = File("src/main/java/app/sabbaq/stats/AccountScope.kt").readText()
        assertTrue("OfferStatsStore.clear(context)" in scope && "OfferDecisionLogStore.clear(context)" in scope)
    }
}
