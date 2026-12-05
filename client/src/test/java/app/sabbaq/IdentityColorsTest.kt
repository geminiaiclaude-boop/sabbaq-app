package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The navy identity (owner, 2026-11-10) reaches what Android draws outside Compose too: notification
 * accents, the window behind the first frame and the launch splash, and the logo itself: navy with the green
 * accent (owner, 2026-11-10: the purple and yellow logo stood out against the new identity).
 */
class IdentityColorsTest {
    private val retired = listOf("4E2A84", "F5F2FA", "120B1F", "D3BFFF", "341862", "FFD21F")

    @Test fun no_retired_purple_or_yellow_anywhere() {
        // The shared code and the administration app's (admin/, owner 2026-11-23).
        val code = listOf("src/main/java", "../admin/src/main/java").map(::File).onEach { assertTrue(it.path, it.isDirectory) }
        val res = listOf("src/main/res", "../admin/src/main/res").map(::File)
        val hits = (code.asSequence().flatMap { it.walkTopDown() }.filter { it.extension == "kt" } +
            res.asSequence().flatMap { it.walkTopDown() }.filter { it.name == "themes.xml" || it.parentFile.name == "drawable" })
            .flatMap { f -> retired.filter { f.readText().contains(it, ignoreCase = true) }.map { "${f.path}: $it" } }
            .toList()
        assertEquals(emptyList<String>(), hits)
    }

    @Test fun the_chosen_look_reaches_android_from_the_first_frame() {
        val settings = File("src/main/java/app/sabbaq/Settings.kt").readText()
        assertTrue(settings.contains("applyNightMode(value)") && settings.contains("AppCompatDelegate.MODE_NIGHT_NO"))
        assertTrue(File("src/main/java/app/sabbaq/App.kt").readText().contains("Settings.applyNightMode()"))
        assertTrue(File("src/main/res/values-v31/themes.xml").readText().contains("windowSplashScreenBackground\">#1F2A37"))
    }
}
