package app.sabbaq.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import app.sabbaq.core.engine.DeviceSetup
import app.sabbaq.core.engine.DeviceSetup.Family
import app.sabbaq.core.engine.DeviceSetup.Step
import app.sabbaq.service.SabbaqA11yService

/** The phone-maker settings on this phone: what is left, where each one opens, what to tell the driver. */
internal object DeviceSetupUi {
    val family: Family get() = DeviceSetup.familyOf(Build.MANUFACTURER, Build.BRAND)

    /** Steps with a screen to check; Android itself answers the battery step on some skins (ReadinessItem above it). */
    fun steps(): List<Step> = DeviceSetup.steps(family).filterNot { it == Step.BATTERY && DeviceSetup.batteryIsDirect(family) }

    /** The maker steps the setup guide asks: what stops Sabbaq on this maker's phones; the rest are recommendations. */
    fun guideSteps(): Set<Step> = when (family) {
        DeviceSetup.Family.SAMSUNG, DeviceSetup.Family.OTHER -> setOf(Step.BATTERY)
        else -> setOf(Step.BATTERY, Step.AUTOSTART)
    }

    fun isDone(step: Step): Boolean = Settings.deviceSetupDone(DeviceSetup.key(family, step))
    fun tried(step: Step): Boolean = Settings.deviceSetupTried(DeviceSetup.key(family, step))
    fun markManual(step: Step) = Settings.markDeviceSetupDone(DeviceSetup.key(family, step))
    fun autostartDone(): Boolean = Step.AUTOSTART in steps() && isDone(Step.AUTOSTART)
    fun pendingKeys(): List<String> = steps().filterNot(::isDone).map { DeviceSetup.key(family, it) }

    /**
     * Whether this phone has the maker's screen for [step] at all: the same maker ships it in some models and Android
     * versions only. The setup guide asks a step only when it does (owner, 2026-12-06: the app info page opened instead,
     * with nothing to do on it).
     */
    fun available(context: Context, step: Step): Boolean = intents(context, family, step).any { intent ->
        runCatching { intent.resolveActivity(context.packageManager) != null }.getOrDefault(false)
    }

    /**
     * Starts the check first, so the screen is read from the moment it opens. Returns whether a screen opened. Without
     * [orAppInfo] only the maker's own screen opens; the app info page is a fallback for «جاهزية الجهاز», not the guide.
     */
    fun open(context: Context, step: Step, orAppInfo: Boolean = true): Boolean {
        val service = SabbaqA11yService.instance
        // Without the service nothing can read the screen: offer the driver's own word right away.
        if (service != null) service.beginDeviceSetupCheck(step) else Settings.markDeviceSetupTried(DeviceSetup.key(family, step))
        val opened = (intents(context, family, step) + listOfNotNull(PowerSetup.appDetailsIntent(context).takeIf { orAppInfo })).any { intent ->
            runCatching { context.startActivity(SettingsHighlight.forApp(context, intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
        // Nothing to open on this phone: the step is passed, never left waiting on a screen that does not exist.
        if (!opened) Settings.markDeviceSetupTried(DeviceSetup.key(family, step))
        return opened
    }

    private fun component(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))

    private fun action(action: String, pkg: String) = Intent(action).setPackage(pkg)

    private fun details(context: Context) = PowerSetup.appDetailsIntent(context)

    private fun launch(context: Context, vararg packages: String) = packages.mapNotNull {
        runCatching { context.packageManager.getLaunchIntentForPackage(it) }.getOrNull()
    }

    private fun intents(context: Context, family: Family, step: Step): List<Intent> = when (family) {
        Family.XIAOMI -> when (step) {
            Step.BATTERY -> listOf(
                component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                    .putExtra("package_name", context.packageName).putExtra("package_label", "Sabbaq"),
                action("miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY", "com.miui.powerkeeper")
                    .putExtra("package_name", context.packageName).putExtra("package_label", "Sabbaq"),
            )
            else -> listOf(
                action("miui.intent.action.OP_AUTO_START", "com.miui.securitycenter"),
                component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                component("com.miui.securitycenter", "com.miui.securitycenter.permission.autostart.AutoStartManagementActivity"),
            )
        }
        Family.OPPO, Family.REALME -> when (step) {
            Step.CLEANUP -> listOf(Intent(AndroidSettings.ACTION_SETTINGS))
            else -> listOf(details(context))
        }
        Family.ONEPLUS -> when (step) {
            Step.AUTOSTART -> listOf(
                component("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
                component("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
                component("com.oplus.safe", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            )
            else -> listOf(details(context))
        }
        Family.VIVO -> when (step) {
            Step.AUTOSTART -> listOf(
                component("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            )
            else -> listOf(
                component("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
                component("com.iqoo.secure", "com.iqoo.secure.ui.powersaving.PowerSavingManagerActivity"),
            )
        }
        Family.HUAWEI -> listOf(
            component("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            component("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.bootstart.BootStartActivity"),
            component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        )
        Family.HONOR -> listOf(
            component("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            component("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"),
        )
        Family.TRANSSION -> when (step) {
            Step.BATTERY -> listOf(details(context))
            Step.AUTOSTART -> listOf(
                component("com.transsion.phonemaster", "com.cyin.himgr.applicationmanager.view.activities.AutoStartActivity"),
                component("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
                component("com.transsion.phonemaster", "com.transsion.phonemaster.startupmanager.StartupManagerActivity"),
                component("com.cyin.himgr", "com.cyin.himgr.applicationmanager.view.activities.AutoStartActivity"),
                component("com.cyin.himgr", "com.cyin.himgr.autostart.AutoStartActivity"),
                component("com.transsion.security", "com.transsion.security.autostart.AutoStartActivity"),
                component("com.transsion.phonemanager", "com.itel.autobootmanager.activity.AutoBootMgrActivity"),
            ) + launch(context, "com.transsion.phonemaster", "com.cyin.himgr")
            Step.CLEANUP -> listOf(
                component("com.transsion.phonemaster", "com.cyin.himgr.applicationmanager.view.activities.LockScreenCleanupActivity"),
                component("com.cyin.himgr", "com.cyin.himgr.applicationmanager.view.activities.LockScreenCleanupActivity"),
                component("com.cyin.himgr", "com.cyin.himgr.superclear.view.AccessWithListActivity"),
                component("com.transsion.phonemaster", "com.cyin.himgr.superclear.view.AccessWithListActivity"),
            ) + launch(context, "com.transsion.phonemaster", "com.cyin.himgr", "com.transsion.security", "com.transsion.phonemanager")
        }
        Family.SAMSUNG -> when (step) {
            Step.CLEANUP -> listOf(
                action("com.samsung.android.sm.ACTION_RAM_EXCEPTED_APPS", "com.samsung.android.lool"),
                action("com.samsung.android.sm.ACTION_RAM", "com.samsung.android.lool"),
                action("com.samsung.android.sm.ACTION_DASHBOARD", "com.samsung.android.lool"),
            )
            else -> listOf(
                action("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY", "com.samsung.android.lool").putExtra("activity_type", 2),
                action("com.samsung.android.sm.ACTION_DASHBOARD", "com.samsung.android.lool"),
            )
        }
        Family.OTHER -> emptyList()
    }

    /** The administration's words for this maker's step (OemSetupGuides, audit 31-16), when it wrote them. */
    private fun remote(step: Step) = app.sabbaq.fleet.OemSetupGuides.of(family.name.lowercase(), step.name.lowercase())

    fun title(step: Step): String = remote(step)?.let { if (ar) it.titleAr else it.titleEn } ?: builtInTitle(step)

    fun how(step: Step): String = remote(step)?.let { if (ar) it.howAr else it.howEn } ?: builtInHow(step)

    private fun builtInTitle(step: Step): String = when (step) {
        Step.BATTERY -> if (ar) "قيود البطارية لهذا الجهاز" else "This phone's battery limits"
        Step.AUTOSTART -> when (family) {
            Family.SAMSUNG -> if (ar) "منع وضع سبّاق في السكون" else "Keep Sabbaq from sleeping"
            Family.HUAWEI, Family.HONOR -> if (ar) "إدارة تشغيل التطبيق" else "App launch management"
            Family.REALME -> if (ar) "السماح بنشاط الخلفية" else "Allow background activity"
            else -> if (ar) "التشغيل التلقائي" else "Auto-start"
        }
        Step.CLEANUP -> when (family) {
            Family.REALME -> if (ar) "التجميد السريع" else "Quick freeze"
            Family.SAMSUNG -> if (ar) "استثناء سبّاق من تنظيف الذاكرة" else "Exclude Sabbaq from memory cleanup"
            else -> if (ar) "التنظيف عند قفل الشاشة" else "Cleanup on screen lock"
        }
    }

    private fun builtInHow(step: Step): String = when (step) {
        Step.BATTERY -> when (family) {
            Family.OPPO, Family.ONEPLUS -> if (ar) "افتح استخدام البطارية وفعّل «السماح بالنشاط في الخلفية». يتأكد سبّاق وحده." else "Open battery usage and allow background activity. Sabbaq confirms it by itself."
            Family.VIVO -> if (ar) "اسمح لسبّاق باستهلاك عالٍ للطاقة في الخلفية. يتأكد سبّاق وحده." else "Allow Sabbaq high background power use. Sabbaq confirms it by itself."
            else -> if (ar) "اختر «بدون قيود» لسبّاق. يتأكد سبّاق وحده." else "Choose «No restrictions» for Sabbaq. Sabbaq confirms it by itself."
        }
        Step.AUTOSTART -> when (family) {
            Family.SAMSUNG -> if (ar) "إن لم تفتح سبّاق مدة قد تضعه سامسونج في السكون فيتوقف. أضفه إلى «التطبيقات التي لا تخلد للنوم». يتأكد سبّاق وحده." else "Left unopened a while, Samsung may put Sabbaq to sleep and it stops. Add it to «Never sleeping apps». Sabbaq confirms it by itself."
            Family.HUAWEI, Family.HONOR -> if (ar) "أطفئ الإدارة التلقائية لسبّاق، واترك خياراتها اليدوية مفعلة. يتأكد سبّاق وحده." else "Turn off automatic management for Sabbaq and keep its manual options on. Sabbaq confirms it by itself."
            Family.REALME -> if (ar) "اسمح لسبّاق بالنشاط في الخلفية. يتأكد سبّاق وحده." else "Allow Sabbaq to run in the background. Sabbaq confirms it by itself."
            else -> if (ar) "فعّل التشغيل التلقائي لسبّاق. يتأكد سبّاق وحده." else "Turn on auto-start for Sabbaq. Sabbaq confirms it by itself."
        }
        Step.CLEANUP -> when (family) {
            Family.REALME -> if (ar) "التجميد السريع قد يوقف سبّاق. أطفئه لسبّاق. يتأكد سبّاق وحده." else "Quick freeze may stop Sabbaq. Turn it off for Sabbaq. Sabbaq confirms it by itself."
            Family.SAMSUNG -> if (ar) "«مسح الآن» في الذاكرة قد يغلق سبّاق. أضفه إلى «التطبيقات المستبعدة» ليبقى يعمل. يتأكد سبّاق وحده." else "«Clean now» in memory may close Sabbaq. Add it to «Excluded apps» to keep it running. Sabbaq confirms it by itself."
            else -> if (ar) "تنظيف الجوال عند قفل الشاشة قد يغلق سبّاق. امنعه لسبّاق. يتأكد سبّاق وحده." else "Cleaning on screen lock may close Sabbaq. Stop it for Sabbaq. Sabbaq confirms it by itself."
        }
    }

    fun notConfirmed(): String = if (ar) "لم يتأكد سبّاق من الشاشة. إن فعّلته فاضغط «فعّلته بنفسي»." else "Sabbaq could not confirm it from the screen. If you set it, press «I set it myself»."
    fun done(): String = if (ar) "تم" else "Done"

    private val ar get() = LocaleManager.isArabic()
}
