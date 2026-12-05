package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every way monitoring is turned off goes through Settings.stopMonitoring, which records the cause:
 * a driver's offers met «service_paused» for a whole night (2026-11-01, 111 offers) and nothing in
 * the telemetry said what had stopped it.
 */
class MonitoringOffCauseTest {
    @Test fun monitoring_is_only_turned_off_with_a_recorded_cause() {
        val direct = listOf(File("src/main/java"), File("../admin/src/main/java")).asSequence().flatMap { it.walkTopDown() }
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, line -> if (Regex("""monitoringWanted\s*=\s*false""").containsMatchIn(line)) "${f.name}:${i + 1}" else null } }
            .toList()
        assertEquals(listOf("Settings.kt:" + settingsLine()), direct)
    }

    private fun settingsLine(): Int =
        File("src/main/java/app/sabbaq/Settings.kt").readLines().indexOfFirst { it.trim() == "monitoringWanted = false" } + 1
}
