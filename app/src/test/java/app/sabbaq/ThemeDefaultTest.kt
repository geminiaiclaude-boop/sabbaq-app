package app.sabbaq

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app opens light until the driver picks another look; the phone's dark mode does not decide (owner, 2026-11-10). */
class ThemeDefaultTest {
    private val source = File("src/main/java/app/sabbaq/Settings.kt").readText()
    private val getter = source.substringAfter("var themeMode: ThemeMode").substringBefore("set(value)")

    @Test fun an_unchosen_look_is_light() {
        assertTrue(getter, getter.contains("ThemeMode.LIGHT.name") && getter.contains(".getOrDefault(ThemeMode.LIGHT)"))
        assertFalse("the phone's mode is no longer the default", getter.contains("\"SYSTEM\"") || getter.contains("ThemeMode.SYSTEM"))
    }

    @Test fun the_driver_can_still_follow_the_phone() {
        assertTrue(source.contains("enum class ThemeMode { SYSTEM, LIGHT, DARK }"))
    }
}
