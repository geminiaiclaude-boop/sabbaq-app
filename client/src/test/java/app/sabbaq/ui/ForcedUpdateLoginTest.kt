package app.sabbaq.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A forced update at sign-in is never a dead end (2026-11-11: a driver on the earlier test build 2.0.3-20261111.0824
 * saw «يلزم تحديث التطبيق» with no way forward and took it for the newest): the message names the installed version
 * and a button downloads and installs the update, or opens the download page.
 */
class ForcedUpdateLoginTest {
    private val login = app.sabbaq.SplitSources.read("src/main/java/app/sabbaq/ui/LoginScreen.kt")

    @Test fun the_update_message_names_the_installed_version() {
        // By the failure's code since Gemini 279 #18, not by the sentence.
        assertTrue(login.contains("ClientFailure.UPDATE_REQUIRED -> updateRequiredMessage(context)"))
        assertTrue(login.contains("R.string.login_err_update_required_v,") && login.contains("R.string.login_err_update_required_vv,"))
    }

    @Test fun the_sign_in_card_offers_the_update() {
        assertTrue(login.contains("onUpdate = if (!restrictedSignIn && errorMessage != null && SupabaseClient.appUpdateRequired)"))
        assertTrue(login.contains("Text(stringResource(R.string.login_update_now))"))
        // The installer runs with the application context; the download page is the one public link (audit A4).
        assertTrue(login.contains("app.sabbaq.fleet.ApkUpdater.update(context.applicationContext, release)"))
        assertTrue(login.contains("PublicLinks.open(context, PublicLinks.DOWNLOAD)"))
        assertTrue(File("src/main/java/app/sabbaq/ui/LegalLinks.kt").readText().contains("\"https://yahooyahoo99.github.io/download/\""))
    }

    @Test fun both_languages_have_the_texts() {
        for (dir in listOf("values", "values-ar")) {
            val strings = File("src/main/res/$dir/strings.xml").readText()
            for (name in listOf("login_err_update_required_v", "login_err_update_required_vv", "login_update_now", "login_update_downloading")) {
                assertTrue("$dir/$name", strings.contains("name=\"$name\""))
            }
        }
    }
}
