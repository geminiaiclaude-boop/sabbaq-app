package app.sabbaq.telemetry

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #14: the stored crash became an APP_CRASH event only in the first heartbeat, 20 s after start; a
 * process dying within 20 s of every start (each crash overwrites the file) never reported its crash. init now queues
 * it before the loop's startup delay.
 */
class CrashQueuedAtStartTest {
    private val source = File("src/main/java/app/sabbaq/telemetry/TelemetryRepository.kt").readText()

    @Test fun init_queues_the_crash_before_the_startup_delay() {
        val init = source.substring(source.indexOf("fun init(context: Context)"), source.indexOf("private fun queueCrashNow("))
        val queued = init.indexOf("queueCrashNow(app)")
        assertTrue("init queues the crash", queued >= 0)
        assertTrue("before the loop (and its 20 s delay) starts", queued < init.indexOf("startLoop()"))
        val body = source.substring(source.indexOf("private fun queueCrashNow("))
        assertTrue("into the persistent queue", body.substring(0, 400).contains("crashEventOnce(id, app, System.currentTimeMillis())?.let { enqueue(listOf(it)); commitCrashMarker(app) }"))
    }
}
