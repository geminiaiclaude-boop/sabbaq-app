package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's rule (2026-11-02): the administration lives in the app only. A web panel existed
 * that the owner never knew of, and features went to it instead of the app; it was removed. This
 * fails if any web page or script for administration comes back, so new work goes to ui/admin/.
 */
class NoWebAdminTest {
    private val repo = File("..").canonicalFile

    @Test fun admin_holds_nothing_but_the_ci_guard() {
        val left = File(repo, "admin").walkTopDown().filter { it.isFile }.map { it.relativeTo(repo).invariantSeparatorsPath }.toList()
        assertEquals(listOf("admin/tests/admin-static.test.mjs"), left)
    }

    @Test fun no_web_page_or_script_anywhere_in_the_repository() {
        val skip = setOf(".git", "build", ".gradle", "node_modules", ".idea")
        val pages = repo.walkTopDown().onEnter { it.name !in skip }
            .filter { it.isFile && it.extension.lowercase() in setOf("html", "htm", "js", "jsx", "ts", "tsx", "vue", "css") }
            .map { it.relativeTo(repo).invariantSeparatorsPath }
            .filterNot { it.startsWith("app/src/main/assets/map/") }
            // Server code (Supabase Edge Functions), not a page anyone opens.
            .filterNot { it.startsWith("supabase/functions/") }
            // The remote engine's build checks, run by node on the developer's machine (docs/REMOTE_ENGINE_CODE.md), not a page.
            .filterNot { it.startsWith("scripts/engine_js/") }
            .toList()
        assertTrue("web files are not allowed (the administration is in the app only): $pages", pages.isEmpty())
    }

    @Test fun the_agents_rules_say_so() {
        assertTrue(File(repo, "AGENTS.md").readText().contains("No web administration panel"))
    }
}
