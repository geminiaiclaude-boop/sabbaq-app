package app.sabbaq.telemetry

import app.sabbaq.core.engine.EnginePolicy
import app.sabbaq.core.engine.RideApps
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review infra #9: the ride app's version was looked up under a hard-coded package list, blind to the packages the
 * policy adds for an app that moved (target_app_version=null for those phones), and with only one spelling of
 * Petra's package (com.PetraRide_Captain) while the engine also knows com.petraride_captain.
 */
class InstalledVersionPackagesTest {
    @Test fun the_policy_s_packages_and_both_petra_spellings_are_looked_up() {
        val moved = "com.jeeny.captain"
        val policy = EnginePolicy.parse(Json.parseToJsonElement(
            """{"version":7,"body":{"schema":6,"lists":{"apps.jeeny_packages":{"add":["$moved"]}}}}""") as JsonObject).getOrThrow()
        try {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
            assertFalse(moved in TelemetryRepository.candidatePackages("jeeny"))
            RideApps.usePolicy(policy)
            val jeeny = TelemetryRepository.candidatePackages("jeeny")
            assertTrue(moved in jeeny && RideApps.JEENY_PACKAGE in jeeny)
            val petra = TelemetryRepository.candidatePackages("petra")
            assertTrue("com.PetraRide_Captain" in petra && "com.petraride_captain" in petra)
            assertTrue("Sabbaq itself is never a candidate", TelemetryRepository.candidatePackages("jeeny").none { it.isEmpty() || it.startsWith("app.sabbaq") })
        } finally {
            RideApps.usePolicy(EnginePolicy.DEFAULT)
        }
    }

    @Test fun a_new_policy_drops_the_cached_versions() {
        val repo = File("src/main/java/app/sabbaq/fleet/EnginePolicyRepository.kt").readText()
        assertTrue("TelemetryRepository.packagesChanged()" in repo)
        val telemetry = File("src/main/java/app/sabbaq/telemetry/TelemetryRepository.kt").readText()
        assertFalse("no second copy of the packages", "\"com.PetraRide_Captain\"" in telemetry)
    }
}
