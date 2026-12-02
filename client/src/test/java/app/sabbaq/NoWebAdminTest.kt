package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's rule (2026-11-02): the administration lives in an Android app only. A web panel existed
 * that the owner never knew of, and features went to it instead of the app; it was removed. Since
 * 2026-11-23 the administration is its own app (admin/, the Gradle module :admin). This fails if any
 * web page or script for administration comes back, so new work goes to admin/src/main/java.
 */
class NoWebAdminTest {
    private val repo = File("..").canonicalFile

    @Test fun admin_is_the_android_administration_app() {
        val top = File(repo, "admin").listFiles().orEmpty().map { it.name }.filter { it != "build" }.sorted()
        assertEquals(listOf("build.gradle.kts", "proguard-rules.pro", "src", "tests"), top)
        assertEquals(listOf("admin-static.test.mjs"), File(repo, "admin/tests").list().orEmpty().toList())
        assertTrue(File(repo, "settings.gradle.kts").readText().contains("\":admin\""))
    }

    @Test fun no_web_page_or_script_anywhere_in_the_repository() {
        val skip = setOf(".git", "build", ".gradle", "node_modules", ".idea")
        // The guard itself, run by CI's node step.
        val guard = "admin/tests/admin-static.test.mjs"
        val pages = repo.walkTopDown().onEnter { it.name !in skip }
            // Every web page, script and style kind (audit 25 M-06: .mjs, .svelte, .scss, .php… passed).
            .filter { it.isFile && it.extension.lowercase() in setOf("html", "htm", "js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx", "vue", "svelte", "astro", "css", "scss", "sass", "less", "php", "wasm") }
            .map { it.relativeTo(repo).invariantSeparatorsPath }
            // The map assets are data only (json, pbf, png, txt): no exemption for a page or script among them (M-06).
            // Server code (Supabase Edge Functions), not a page anyone opens.
            .filterNot { it.startsWith("supabase/functions/") }
            // The remote engine's build checks, run by node on the developer's machine (docs/REMOTE_ENGINE_CODE.md), not a page.
            .filterNot { it.startsWith("scripts/engine_js/") }
            // The engine repair's session replay runs under node on the owner's machine (audit 10 UPG-15), no page.
            .filterNot { it.startsWith("scripts/engine_repair/") }
            .filterNot { it == guard }
            .toList()
        assertTrue("web files are not allowed (the administration is in the app only): $pages", pages.isEmpty())
    }

    @Test fun the_agents_rules_say_so() {
        assertTrue(File(repo, "AGENTS.md").readText().contains("No web administration panel"))
    }
}
