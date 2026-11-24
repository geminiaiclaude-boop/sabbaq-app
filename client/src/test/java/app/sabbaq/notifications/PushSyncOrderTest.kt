package app.sabbaq.notifications

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #12: the push handler ran the full sync (restore, licence with renewal and fingerprint, policy, then
 * the inbox) inside Android's ten seconds; a cut before the inbox left the very message the push announced for the
 * 30-minute periodic run. Now the inbox comes first and a cut sync hands the rest to a one-off job.
 */
class PushSyncOrderTest {
    private val job = File("src/main/java/app/sabbaq/notifications/NotificationSyncJob.kt").readText()
    private val push = File("src/main/java/app/sabbaq/notifications/PushSetup.kt").readText()

    @Test fun the_push_pulls_the_inbox_before_the_licence_and_the_policy() {
        val body = job.substring(job.indexOf("suspend fun syncPush("))
        val inbox = body.indexOf("NotificationCenter.refresh()")
        val raised = body.indexOf("SystemAlerts.raiseNew(context, known)")
        assertTrue(inbox in 0 until raised)
        assertTrue("raised before the licence check", raised < body.indexOf("SupabaseClient.revalidateLicense()"))
        assertTrue("and before the policy", raised < body.indexOf("EnginePolicyRepository.refresh()"))
    }

    @Test fun a_push_cut_by_the_limit_schedules_the_full_sync_at_once() {
        assertTrue("NotificationSyncJob.syncPush(applicationContext)" in push)
        assertTrue("if (finished == null) runCatching { NotificationSyncJob.runSoon(applicationContext) }" in push)
        assertTrue("ensureActive(); true" in push)
        val soon = job.substring(job.indexOf("fun runSoon("))
        assertTrue("setExpedited(true)" in soon.substring(0, 900))
    }
}
