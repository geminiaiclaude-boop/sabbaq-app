package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's rule (2026-11-03): Sabbaq is one version, the APK under development. A second
 * (store) build existed, with its own code paths; it was removed. This fails if build flavours,
 * a flavour source set or a code switch between builds come back.
 */
class OneVersionTest {
    private val repo = File("..").canonicalFile

    @Test fun the_build_has_no_flavours() {
        val gradle = File(repo, "app/build.gradle.kts").readText()
        assertFalse("build flavours are not allowed", gradle.contains("productFlavors") || gradle.contains("flavorDimensions"))
    }

    @Test fun there_is_no_second_source_set_or_build_switch() {
        val sets = File(repo, "app/src").listFiles().orEmpty().map { it.name }.toSet()
        assertTrue("only main, debug, test and androidTest: $sets", sets.all { it in setOf("main", "debug", "test", "androidTest") })
        val switches = File(repo, "app/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("DIRECT_DISTRIBUTION") }.map { it.name }.toList()
        assertTrue("no code switch between builds: $switches", switches.isEmpty())
    }

    @Test fun the_agents_rules_say_so() {
        assertTrue(File(repo, "AGENTS.md").readText().contains("One version only"))
    }
}
