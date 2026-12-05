package app.sabbaq.fleet

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #5: every sample was counted against the day's budget and its layout marked sent before an upload
 * whose result was dropped; offline or a busy server lost the sample (and a manual accept's proof) for the day.
 */
class SampleOutboxTest {
    private fun sample(n: Int) = buildJsonObject { put("signature", "s$n") }

    @Test fun an_offline_sample_is_uploaded_on_the_retry() = runBlocking {
        var disk: String? = null
        val box = SampleOutbox(read = { disk }, write = { disk = it })
        box.add(sample(1), nowMs = 1_000)
        val uploaded = mutableListOf<String>()
        var online = false
        val send: suspend (kotlinx.serialization.json.JsonObject) -> SampleOutbox.Sent = { body ->
            if (!online) SampleOutbox.Sent.KEEP
            else { uploaded += (body["signature"] as JsonPrimitive).content; SampleOutbox.Sent.DONE }
        }
        assertFalse("offline: kept", box.drain(2_000, send))
        assertEquals(1, box.size())
        online = true
        // A new process reads the same disk.
        val again = SampleOutbox(read = { disk }, write = { disk = it })
        assertTrue(again.drain(3_000, send))
        assertEquals(listOf("s1"), uploaded)
        assertEquals(0, again.size())
    }

    @Test fun the_box_is_bounded_to_the_daily_cap_and_drops_stale_samples() = runBlocking {
        var disk: String? = null
        val box = SampleOutbox(read = { disk }, write = { disk = it }, cap = 20, maxAgeMs = 10_000)
        (1..25).forEach { box.add(sample(it), nowMs = 1_000) }
        assertEquals(20, box.size())
        val sent = mutableListOf<String>()
        box.drain(2_000) { sent += (it["signature"] as JsonPrimitive).content; SampleOutbox.Sent.DONE }
        assertEquals("the oldest went first", (6..25).map { "s$it" }, sent)
        box.add(sample(99), nowMs = 1_000)
        assertTrue("older than maxAge: dropped, not sent", box.drain(20_000) { error("stale sample sent") })
    }

    @Test fun every_upload_path_goes_through_the_outbox() {
        val source = File("src/main/java/app/sabbaq/fleet/ScreenSamples.kt").readText()
        assertFalse("no fire-and-forget upload left", "scope.launch { SupabaseClient.ingestScreenSample(body) }" in source)
        assertEquals(4, Regex("""\bdeliver\(body\)""").findAll(source).count())
        assertTrue("BackgroundRetry.retry(RETRY_KEY)" in source)
    }
}
