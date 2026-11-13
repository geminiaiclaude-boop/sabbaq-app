package app.sabbaq.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «Allow restricted settings» shows in the app info menu only after one try to turn the service on; the guide sent
 * drivers to the menu first and they found nothing (2026-11-13: 9 of 23 new drivers stopped before Accessibility).
 * The first step and the first button open Accessibility, and the floating button opens the guide on such a phone.
 */
class RestrictedGuideOrderTest {
    private fun src(path: String) = File(path).takeIf { it.exists() }?.readText() ?: File("app/$path").readText()

    @Test fun the_first_step_is_the_try_that_reveals_the_option() {
        val ar = src("src/main/res/values-ar/strings.xml")
        val step1 = Regex("<string name=\"rad_step1\">([^<]*)</string>").find(ar)!!.groupValues[1]
        assertTrue(step1, "إمكانية الوصول" in step1 && "إعداد محظور" in step1)
        val dialog = src("src/main/java/app/sabbaq/ui/RestrictedAccessibilityDialog.kt")
        assertTrue(dialog.contains("rad_open_a11y_btn") && dialog.contains("onOpenAccessibility"))
        assertTrue(src("src/main/java/app/sabbaq/fleet/FloatingBubble.kt").contains("MainActivity.ROUTE_A11Y_GUIDE"))
    }
}
