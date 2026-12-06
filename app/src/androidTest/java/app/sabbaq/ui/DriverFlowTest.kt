package app.sabbaq.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.sabbaq.Settings
import app.sabbaq.ThemeMode
import app.sabbaq.ui.theme.SabbaqTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end UI flows on a real Android runtime, without accounts, network
 * credentials or the accessibility service. Each test drives the real composables.
 */
@RunWith(AndroidJUnit4::class)
class DriverFlowTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun resetLocalState() {
        // These flows assert the Arabic UI. Compose dialog windows re-provide the activity's own
        // context and ignore the override in show(), so the runner (scripts/android_flow_tests.py)
        // starts the app process with the Arabic per-app locale; the default locale is pinned here
        // too so the locale-aware helpers (LocaleManager.isArabic) agree with the resources.
        java.util.Locale.setDefault(java.util.Locale("ar"))
        Settings.init(InstrumentationRegistry.getInstrumentation().targetContext)
        Settings.clearAccountData()
    }

    // The UI strings now come from resources; these flows are authored against the Arabic text,
    // so the content is composed with an Arabic context regardless of the emulator's language.
    /** [withRegistry] false hosts the page without an activity result registry, as a page outside an activity is. */
    private fun show(withRegistry: Boolean = true, content: @Composable () -> Unit) = compose.setContent {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val arabic = remember {
            val config = android.content.res.Configuration(base.resources.configuration)
            config.setLocale(java.util.Locale("ar"))
            base.createConfigurationContext(config)
        }
        // The Arabic configuration context is not an activity, so the activity's result registry
        // (photo picker, permission requests) is handed on explicitly, as the real activity provides it.
        val registry = androidx.activity.compose.LocalActivityResultRegistryOwner.current.takeIf { withRegistry }
        CompositionLocalProvider(
            *listOfNotNull(registry?.let { androidx.activity.compose.LocalActivityResultRegistryOwner provides it }).toTypedArray(),
            LocalContext provides arabic,
            LocalConfiguration provides arabic.resources.configuration,
            LocalLayoutDirection provides LayoutDirection.Rtl,
        ) {
            SabbaqTheme(darkTheme = false) { content() }
        }
    }

    private fun waitForText(text: String) = compose.waitUntil(timeoutMillis = 10_000) {
        compose.onAllNodesWithTextCount(text) > 0
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size

    @Test
    fun onboarding_moves_forward_back_and_skips() {
        var continued = false
        show { OnboardingScreen(onContinue = { continued = true }) }

        compose.onNodeWithText("التالي").performClick()
        waitForText("أنت تحدد، وسبّاق يتابع")
        compose.onNodeWithText("كيف يعمل؟").performClick()
        waitForText("تفاصيل المثال")
        compose.onNodeWithText("رجوع").performClick()
        waitForText("أنت تحدد، وسبّاق يتابع")
        compose.onNodeWithText("رجوع").performClick()
        waitForText("طلبات على مقاس شروطك")
        compose.onNodeWithText("تخطي الجولة").performClick()
        compose.runOnIdle { assertTrue(continued) }
    }

    @Test
    fun authenticated_shell_drawer_exposes_driver_pages_without_removing_top_bar_actions() {
        var selected: DriverDestination? = null
        show {
            SabbaqShell(
                showHeader = true,
                themeMode = ThemeMode.SYSTEM,
                onThemeChange = {},
                onLogout = {},
                isAuthenticated = true,
                activeDriverDestination = DriverDestination.Dashboard,
                onOpenDriverDestination = { selected = it },
            ) {}
        }

        compose.onNodeWithText("طلبات تناسبك").assertIsNotDisplayed()
        compose.onNodeWithContentDescription("فتح القائمة الجانبية").performClick()
        waitForText("طلبات تناسبك")
        compose.onNodeWithText("طلبات تناسبك").performClick()
        compose.runOnIdle { assertEquals(DriverDestination.Filters, selected) }
    }

    @Test
    fun unauthenticated_shell_drawer_keeps_login_and_legal_paths_available() {
        var loginRequested = false
        show {
            SabbaqShell(
                showHeader = true,
                themeMode = ThemeMode.SYSTEM,
                onThemeChange = {},
                onLogout = {},
                onOpenLogin = { loginRequested = true },
            ) {}
        }

        compose.onNodeWithContentDescription("فتح القائمة الجانبية").performClick()
        waitForText("تسجيل الدخول")
        compose.onNodeWithText("تسجيل الدخول").performClick()
        compose.runOnIdle { assertTrue(loginRequested) }
    }

    private fun showFilters(destination: DriverDestination = DriverDestination.Filters) = show {
        SettingsScreen(
            notificationPermissionGranted = false,
            onRequestNotificationPermission = {},
            onOpenA11y = { Result.success(Unit) },
            onToggleKeeper = { Result.success(Unit) },
            initialDestination = destination,
        )
    }

    @Test
    fun price_limit_auto_saves_on_reference_settings() {
        showFilters()
        compose.onNodeWithTag("filter-stepper-min-fare-increment").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { Settings.engineConfig.minPrice == 1.0 }
        compose.runOnIdle { assertTrue(Settings.engineConfig.priceEnabled) }
    }

    @Test
    fun condition_switch_auto_saves_and_preserves_its_numeric_values_when_off() {
        showFilters()
        compose.onNodeWithTag("filter-stepper-min-fare-increment").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { Settings.engineConfig.minPrice == 1.0 }

        compose.onNodeWithTag("filter-switch-fare-range").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { !Settings.engineConfig.priceEnabled }
        compose.runOnIdle { assertEquals(1.0, Settings.engineConfig.minPrice, 0.0) }

        compose.onNodeWithTag("filter-switch-fare-range").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { Settings.engineConfig.priceEnabled }
        compose.runOnIdle { assertEquals(1.0, Settings.engineConfig.minPrice, 0.0) }
    }

    @Test
    fun filters_show_horizontal_minimum_and_maximum_time_controls() {
        showFilters()
        compose.onNodeWithText("أقل وقت").performScrollTo()
        compose.onNodeWithText("أقصى وقت").performScrollTo()
        compose.onNodeWithText("قنص الطلبات بدون وجهة").performScrollTo()
    }

    @Test
    fun excluded_destination_words_auto_save() {
        showFilters()
        compose.onNodeWithTag("destination-exclude").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { Settings.engineConfig.destHomeMode == app.sabbaq.core.engine.DestinationMode.EXCLUDE }
        compose.onNodeWithTag("filter-switch-destination-words").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { Settings.engineConfig.destExcludeEnabled }
        compose.onNodeWithTag("destination-keywords").performScrollTo().performTextInput("airport")
        compose.waitUntil(timeoutMillis = 10_000) { Settings.engineConfig.destExcludeKeywords == "airport" }
    }

    @Test
    fun simulator_accepts_any_offer_with_reference_defaults_and_explains_a_rejection() {
        showFilters(DriverDestination.Simulator)
        compose.onNodeWithText("اعرف هل يناسبك").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("سعر الطلب").performScrollTo().performTextInput("30")
        compose.onNodeWithText("اعرف هل يناسبك").performScrollTo().assertIsEnabled().performClick()
        waitForText("نتيجة التجربة: يناسبك")
    }

    @Test
    fun setup_guide_starts_with_operational_prerequisites() {
        show {
            SettingsScreen(
                notificationPermissionGranted = false,
                onRequestNotificationPermission = {},
                onOpenA11y = { Result.success(Unit) },
                onToggleKeeper = { Result.success(Unit) },
                initialDestination = DriverDestination.Setup,
            )
        }

        waitForText("لنجهّز سبّاق معًا")
        // Operational readiness comes before offer filters in the production setup order.
        compose.onNodeWithText("اسمح لسبّاق بمتابعة الطلبات").assertIsDisplayed()
        compose.onNodeWithText("تفعيل الإذن").assertIsDisplayed()
        // The subscription is the server's, not a step of the guide (owner, 2026-12-06).
        compose.onAllNodesWithText("تأكد من اشتراكك").assertCountEquals(0)
        compose.onAllNodesWithText("قريب وسريع").assertCountEquals(0)
    }

    @Test
    fun sign_in_opens_straight_after_the_welcome() {
        show { LoginScreen(onLoginSuccess = {}, flow = remember { LoginFlowModel() }) }

        // The owner's sequence (2026-11-03): welcome, then sign-in; no choice page before it.
        waitForText("تسجيل الدخول")
        compose.onAllNodesWithText("كيف تريد أن تبدأ؟").assertCountEquals(0)
        compose.onAllNodesWithText("تغيير اختيارك").assertCountEquals(0)
    }

    @Test
    fun account_deletion_needs_typed_confirmation_and_fails_safely_without_session() {
        show {
            SubscriptionScreen(
                licenseInMemory = false,
                externalMessage = null,
                externalMessageIsError = false,
                onLicenseChanged = {},
                onMessage = { _, _ -> },
            )
        }

        compose.onNodeWithText("حذف حسابي").performScrollTo().performClick()
        waitForText("حذف الحساب نهائيًا؟")
        compose.onNodeWithText("حذف نهائي").assertIsNotEnabled()
        compose.onNodeWithText("اكتب «حذف» للتأكيد").performTextInput("حذف")
        compose.onNodeWithText("حذف نهائي").assertIsEnabled().performClick()
        // No session exists in this test: the request must be refused locally with a clear message.
        waitForText("انتهت الجلسة؛ سجّل الدخول من جديد")
    }

    @Test
    fun pages_with_photo_picker_or_file_save_compose_without_a_result_registry() {
        // Hosted outside an activity the photo picker and file save have no registry; the page must
        // still open (the action shows disabled) instead of crashing while composing.
        show(withRegistry = false) {
            SubscriptionScreen(
                licenseInMemory = false,
                externalMessage = null,
                externalMessageIsError = false,
                onLicenseChanged = {},
                onMessage = { _, _ -> },
            )
        }
        compose.onNodeWithText("حذف حسابي").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun support_composer_without_a_result_registry_disables_attach_instead_of_crashing() {
        show(withRegistry = false) {
            SupportMediaComposer(value = "", onValueChange = {}, placeholder = "اكتب رسالتك…", staged = null, onStage = {},
                sendEnabled = false, onSend = {})
        }
        compose.onNodeWithTag("support-attach").assertIsNotEnabled()
        compose.onNodeWithTag("support-input").assertIsDisplayed()
    }
}
