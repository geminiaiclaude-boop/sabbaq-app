package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's rule (2026-11-03): Sabbaq is one version, the APK under development. A second
 * (store) build existed, with its own code paths; it was removed. This fails if build flavours,
 * a flavour source set or a code switch between builds come back. The administration's app (admin/,
 * owner 2026-11-23) is another app, not a second version of the drivers' one: it holds no flavour either.
 */
class OneVersionTest {
    private val repo = File("..").canonicalFile
    private val modules = listOf("app", "client", "admin")

    @Test fun the_build_has_no_flavours() {
        for (module in modules) {
            val gradle = File(repo, "$module/build.gradle.kts").readText()
            assertFalse("$module: build flavours are not allowed", gradle.contains("productFlavors") || gradle.contains("flavorDimensions"))
        }
    }

    @Test fun there_is_no_second_source_set_or_build_switch() {
        for (module in modules) {
            val sets = File(repo, "$module/src").listFiles().orEmpty().map { it.name }.toSet()
            assertTrue("$module: only main, debug, test and androidTest: $sets", sets.all { it in setOf("main", "debug", "test", "androidTest") })
            val switches = File(repo, "$module/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }
                .filter { it.readText().contains("DIRECT_DISTRIBUTION") }.map { it.name }.toList()
            assertTrue("$module: no code switch between builds: $switches", switches.isEmpty())
        }
    }

    @Test fun the_agents_rules_say_so() {
        assertTrue(File(repo, "AGENTS.md").readText().contains("One version only"))
    }
}
