package app.sabbaq

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's rule (2026-12-01, again 2026-12-05): the driver sets every condition; Sabbaq offers none ready-made — no
 * city pack, no preset of fares or minutes. «بداية من مدينتك» (CityStarterPacks) came back after the decision and was
 * removed; this fails if a ready condition pack returns to the drivers' code or texts.
 */
class NoReadyConditionsTest {
    private val repo = File("..").canonicalFile

    @Test fun no_city_pack_or_preset_of_conditions() {
        val roots = listOf("core/src/main", "client/src/main", "app/src/main")
        val banned = listOf("CityStarter", "StarterPack", "afe_city_start", "ConditionPreset", "ReadyConditions")
        val hits = roots.flatMap { root ->
            File(repo, root).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml", "json") }
                .flatMap { f -> banned.filter { f.readText().contains(it) }.map { "${f.relativeTo(repo).invariantSeparatorsPath}: $it" } }
                .toList()
        }
        assertTrue("ready-made conditions are back: $hits", hits.isEmpty())
    }
}
