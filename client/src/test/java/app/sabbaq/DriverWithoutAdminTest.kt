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
    private companion object {
        /** The panel's words that once lived in the shared strings under other prefixes (audit 24 M-01). */
        val PANEL_STRINGS = setOf("ma_pill_admin", "ma_drawer_admin", "ma_sec_admin", "login_title_admin", "login_err_not_admin", "login_progress_role")
    }

    private val repo = File("..").canonicalFile
    private fun kotlin(dir: String) = File(repo, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private val shared = kotlin("client/src/main/java") + kotlin("client/src/debug/java") + kotlin("app/src")

    @Test fun no_admin_package_in_the_shared_code_or_the_drivers_app() {
        for (dir in listOf("client/src/main/java/app/sabbaq/admin", "client/src/main/java/app/sabbaq/ui/admin", "app/src/main/java"))
            assertFalse(dir, File(repo, dir).exists())
        // Any reference to the administration's packages, imported or fully qualified, in the core too (audit 25 M-02).
        val core = kotlin("core/src/main/kotlin") + kotlin("core/src/jvm/kotlin") + kotlin("core/src/js/kotlin")
        val reference = Regex("""\bapp\.sabbaq\.(ui\.)?admin\b""")
        val offenders = (shared + core).filter { f ->
            val t = f.readText()
            reference.containsMatchIn(t) || "AdminPanel(" in t
        }.map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun the_drivers_app_has_no_admin_route() {
        val main = File(repo, "client/src/main/java/app/sabbaq/ui/MainActivity.kt").readText()
        // The states as a set, whatever the spacing (audit 25 N-03: one exact line was matched).
        val states = Regex("""enum\s+class\s+AppState\s*\{([^}]*)\}""").find(main)?.groupValues?.get(1)
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        assertEquals(setOf("WELCOME", "LOGIN", "DRIVER_PANEL"), states)
        assertFalse(Regex("""(?i)admin_?panel""").containsMatchIn(main))
        // The drivers' startup profile compiles none of the administration ahead of time (audit 25 M-03).
        assertFalse(Regex("(?i)admin").containsMatchIn(File(repo, "app/src/main/baseline-prof.txt").readText()))
        // No manifest of the drivers' app, its debug one included, names an administration component, in any case.
        for (m in listOf("app/src/main/AndroidManifest.xml", "app/src/debug/AndroidManifest.xml", "client/src/main/AndroidManifest.xml"))
            File(repo, m).takeIf { it.isFile }?.let { assertFalse(m, Regex("""(?i)app\.sabbaq\.(ui\.)?admin|AdminActivity|AdminApp""").containsMatchIn(it.readText())) }
        val bubble = File(repo, "client/src/main/java/app/sabbaq/fleet/FloatingBubble.kt").readText()
        assertFalse("the floating control opens the drivers' app only", "\"admin\"" in bubble || "الأدمن" in bubble)
        assertFalse(File(repo, "client/src/main/java/app/sabbaq/Settings.kt").readText().contains("var lastSignedInAdmin"))
    }

    @Test fun the_admin_strings_live_in_the_admin_app() {
        for (dir in listOf("values", "values-ar")) {
            val names = Regex("""<(?:string|plurals) name="([a-z0-9_]+)"""").findAll(File(repo, "client/src/main/res/$dir/strings.xml").readText())
                .map { it.groupValues[1] }.filter { it.startsWith("ad_") || it.startsWith("adm_") || it in PANEL_STRINGS }.toList()
            assertEquals(dir, emptyList<String>(), names)
        }
    }

    /**
     * No administration code in the shared code at all, the network layer included (audit 23 C-05: SupabaseClient.kt was
     * the one exception, and its admin RPC, table read, access check, receipts and admin session reached the drivers' APK).
     */
    @Test fun no_driver_path_calls_an_admin_function() {
        val admin = Regex("""\b(adminRpc|adminRead|adminAccess|AdminPage|adminDeleteFile|adminDeleteDriverFiles|adminDeleteSupportOrphans|adminDeleteReceiptOrphans|downloadReceipt|restoreAdminSession|persistAdminSession|isAdmin\(token|receiptOrphanPaths|writeCategories|supportCleanupAtMs|receiptCleanupAtMs)\b""")
        val offenders = shared.filter { admin.containsMatchIn(it.readText()) }.map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), offenders)
        // And no administration RPC called by name (a field the driver reads, «admin_read_at», «admin_whatsapp», or the
        // server's «admin_account» refusal, is the driver's own and stays).
        val rpc = Regex("""rpc/admin_|"is_admin"|"admin_(clear_file|support_orphans|receipt_orphans)"""")
        val named = shared.filter { rpc.containsMatchIn(it.readText()) }.map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), named)
    }

    /**
     * Audit 23 A-10…A-15, C-02, D-01, D-03: the panel's helpers moved to admin/ (the rejection verdict, the transfer
     * inputs, the social links' writing, the city list, the tabs' writing, the timing lookup) and the single-app
     * leftovers went; the core is checked too, since the drivers' APK carries it.
     */
    /**
     * Audit 24 H-01, H-02, M-02: the shell and the sign-in page take another app's words and check from it (ShellPanel,
     * RestrictedSignIn); no administration flag, session call or step of its own is left in the shared code.
     */
    @Test fun the_shared_screens_know_no_administration() {
        val flags = Regex("""\b(isAdmin: Boolean|isAdmin = |adminSignIn|persistAdminSession|restoreAdminSession|CheckingRole|checkAdmin|completeAdminLogin|adminResult|kindChoice|ma_pill_admin|ma_drawer_admin|ma_sec_admin|login_title_admin|login_err_not_admin|login_progress_role)\b""")
        val offenders = shared.filter { flags.containsMatchIn(it.readText()) }.map { it.relativeTo(repo).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun the_panels_helpers_live_in_the_admin_app() {
        val core = kotlin("core/src/main/kotlin") + kotlin("core/src/jvm/kotlin") + kotlin("core/src/js/kotlin")
        // MapPackStore.cities is the driver's own since Gemini 279 #40 (a driver with no position picks a city).
        val gone = Regex("""\b(fun summarize\(tallies|enum class Verdict|class Tally\(|fun parseMoney|fun cleanIban|fun cleanCliq|fun ibanChecksumOk|fun normalize\(kind|fun example\(kind|fun numberLink|fun writeCategories|fun value\(key: String\): Long|last_signed_in_admin|AUTH-NOT-ADMIN|accountRules = false)""")
        val offenders = (shared + core).filter { gone.containsMatchIn(it.readText()) }.map { it.relativeTo(repo).invariantSeparatorsPath }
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
        // And AppCompat's locale holder, declared off so LocaleManager keeps the language (Gemini 279 #23).
        assertEquals(listOf("app.sabbaq.admin.AdminInboxJob", "androidx.appcompat.app.AppLocalesMetadataHolderService"), services)
        assertTrue(admin.substringAfter("AppLocalesMetadataHolderService").substringBefore("</service>").contains("android:enabled=\"false\""))
        assertTrue("android.permission.BIND_JOB_SERVICE" in admin)
        // The push library is not merged at all: the drivers' app depends on it, not the shared code (audit 05 I-01).
        assertFalse("com.google.firebase" in admin)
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

    /** The shared R8 rules every app applies name nothing of the administration (Gemini 279 #220). */
    @Test fun shared_consumer_rules_name_no_administration() {
        val rules = java.io.File(java.io.File("..").canonicalFile, "client/consumer-rules.pro").readLines()
            .map { it.substringBefore('#') }.filter { it.isNotBlank() }
        assertTrue(rules.isNotEmpty())
        assertFalse(rules.joinToString(" | "), rules.any { Regex("(?i)admin").containsMatchIn(it) })
    }
}
