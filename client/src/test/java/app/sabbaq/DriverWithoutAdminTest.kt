package app.sabbaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's decision (2026-11-23): the drivers' app ships without the administration panel, which is its own app
 * (admin/, app.sabbaq.admin). Nothing of the panel may come back into the shared code (client/) or the drivers' app
 * (app/): its screens, its strings, its route, or a call into the admin network functions from a driver's path.
 */
class DriverWithoutAdminTest {
    private val repo = File("..").canonicalFile
    private fun kotlin(dir: String) = File(repo, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private val shared = kotlin("client/src/main/java") + kotlin("client/src/debug/java") + kotlin("app/src")

    @Test fun no_admin_package_in_the_shared_code_or_the_drivers_app() {
        for (dir in listOf("client/src/main/java/app/sabbaq/admin", "client/src/main/java/app/sabbaq/ui/admin", "app/src/main/java"))
            assertFalse(dir, File(repo, dir).exists())
        val offenders = shared.filter { f ->
            val t = f.readText()
            Regex("""^package app\.sabbaq\.(ui\.)?admin\b""", RegexOption.MULTILINE).containsMatchIn(t) ||
                "app.sabbaq.ui.admin." in t || "import app.sabbaq.admin." in t || "AdminPanel(" in t
        }.map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun the_drivers_app_has_no_admin_route() {
        val main = File(repo, "client/src/main/java/app/sabbaq/ui/MainActivity.kt").readText()
        assertTrue("enum class AppState { WELCOME, LOGIN, DRIVER_PANEL }" in main)
        assertFalse("ADMIN_PANEL" in main)
        val bubble = File(repo, "client/src/main/java/app/sabbaq/fleet/FloatingBubble.kt").readText()
        assertFalse("the floating control opens the drivers' app only", "\"admin\"" in bubble || "الأدمن" in bubble)
        assertFalse(File(repo, "client/src/main/java/app/sabbaq/Settings.kt").readText().contains("var lastSignedInAdmin"))
    }

    @Test fun the_admin_strings_live_in_the_admin_app() {
        for (dir in listOf("values", "values-ar")) {
            val names = Regex("""<(?:string|plurals) name="([a-z0-9_]+)"""").findAll(File(repo, "client/src/main/res/$dir/strings.xml").readText())
                .map { it.groupValues[1] }.filter { it.startsWith("ad_") || it.startsWith("adm_") }.toList()
            assertEquals(dir, emptyList<String>(), names)
        }
    }

    /** The admin network functions stay in the network layer for the administration app; no driver path calls them. */
    @Test fun no_driver_path_calls_an_admin_function() {
        val admin = Regex("""\b(adminRpc|adminRead|adminDeleteFile|adminDeleteDriverFiles|adminDeleteSupportOrphans|adminDeleteReceiptOrphans)\(""")
        val offenders = shared.filter { it.name != "SupabaseClient.kt" && admin.containsMatchIn(it.readText()) }
            .map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun the_two_apps_declare_what_each_needs() {
        val driver = File(repo, "app/src/main/AndroidManifest.xml").readText()
        assertTrue("android:name=\"app.sabbaq.ui.MainActivity\"" in driver)
        assertTrue("android:name=\"app.sabbaq.service.SabbaqA11yService\"" in driver)
        assertFalse("Admin" in driver)
        val admin = File(repo, "admin/src/main/AndroidManifest.xml").readText()
        assertTrue("android:name=\"app.sabbaq.admin.AdminApp\"" in admin)
        assertTrue("android:name=\"app.sabbaq.admin.AdminActivity\"" in admin)
        // The administration app reads and taps nothing: its one service is the inbox job, and the push library's
        // merged components are removed; no accessibility, overlay, foreground service or installs.
        // Declared ones only: a merged library component removed with tools:node="remove" is not a service of the app.
        val services = Regex("""<service\s+android:name="([^"]+)"([^>]*)>""").findAll(admin).filterNot { "tools:node=\"remove\"" in it.groupValues[2] }.map { it.groupValues[1] }.toList()
        assertEquals(listOf("app.sabbaq.admin.AdminInboxJob"), services)
        assertTrue("android.permission.BIND_JOB_SERVICE" in admin)
        for (removed in listOf("com.google.firebase.iid.FirebaseInstanceIdReceiver", "com.google.firebase.messaging.FirebaseMessagingService",
                "com.google.firebase.provider.FirebaseInitProvider"))
            assertTrue(removed, Regex("""android:name="${Regex.escape(removed)}"[^>]*tools:node="remove"""").containsMatchIn(admin))
        for (word in listOf("BIND_ACCESSIBILITY_SERVICE", "BIND_NOTIFICATION_LISTENER_SERVICE", "SYSTEM_ALERT_WINDOW",
                "REQUEST_INSTALL_PACKAGES", "FOREGROUND_SERVICE", "ACCESS_BACKGROUND_LOCATION"))
            assertFalse(word, word in admin)
        // The shared code declares nothing of its own: each app's manifest says what it is.
        assertFalse("<application" in File(repo, "client/src/main/AndroidManifest.xml").readText())
    }

    @Test fun the_two_apps_have_their_own_ids_and_one_build_identity() {
        val driver = File(repo, "app/build.gradle.kts").readText()
        val admin = File(repo, "admin/build.gradle.kts").readText()
        assertTrue("applicationId = \"app.sabbaq.driver\"" in driver)
        assertTrue("applicationId = \"app.sabbaq.admin\"" in admin)
        for (it in listOf(driver, admin)) {
            assertTrue(it, "rootProject.extra[\"sabbaqVersionCode\"]" in it)
            assertTrue(it, "gradle/sabbaq-release.gradle.kts" in it)
        }
        assertFalse("the drivers' app does not depend on the administration's", "project(\":admin\")" in driver)
    }
}
