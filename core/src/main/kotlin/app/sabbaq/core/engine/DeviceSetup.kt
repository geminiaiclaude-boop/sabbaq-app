package app.sabbaq.core.engine

/**
 * Phone makers add their own power settings beyond Android's. These rules read those screens to tell whether the
 * driver really set them, instead of trusting a tap. They only read while the driver runs a check from Sabbaq,
 * they never tap a switch, and they move only through menu entries toward the setting. Words and packages come
 * from these skins' shipped screens; a skin that shows other words simply stays unverified.
 */
object DeviceSetup {
    enum class Family { XIAOMI, OPPO, REALME, ONEPLUS, VIVO, HUAWEI, HONOR, TRANSSION, SAMSUNG, OTHER }
    enum class Step { BATTERY, AUTOSTART, CLEANUP }

    const val SESSION_MS = 90_000L
    const val CHECK_MS = 250L
    const val AFTER_MOVE_MS = 220L
    const val MAX_MOVES = 6
    const val MAX_SCROLLS = 8
    private const val NODE_BUDGET = 700
    private const val ROW_PX = 48

    val APP_NAMES = listOf("سبّاق", "سباق", "sabbaq")

    fun familyOf(manufacturer: String?, brand: String? = null): Family {
        val s = (manufacturer.orEmpty() + " " + brand.orEmpty()).lowercase()
        return when {
            listOf("transsion", "infinix", "tecno", "itel").any { it in s } -> Family.TRANSSION
            "honor" in s -> Family.HONOR
            "huawei" in s -> Family.HUAWEI
            "realme" in s -> Family.REALME
            "oneplus" in s -> Family.ONEPLUS
            "oppo" in s -> Family.OPPO
            "vivo" in s || "iqoo" in s -> Family.VIVO
            listOf("xiaomi", "redmi", "poco").any { it in s } -> Family.XIAOMI
            "samsung" in s -> Family.SAMSUNG
            else -> Family.OTHER
        }
    }

    fun steps(family: Family): List<Step> = when (family) {
        Family.XIAOMI, Family.OPPO, Family.ONEPLUS, Family.VIVO -> listOf(Step.BATTERY, Step.AUTOSTART)
        Family.HUAWEI, Family.HONOR -> listOf(Step.BATTERY, Step.AUTOSTART)
        Family.REALME, Family.SAMSUNG -> listOf(Step.BATTERY, Step.AUTOSTART, Step.CLEANUP)
        Family.TRANSSION -> listOf(Step.BATTERY, Step.AUTOSTART, Step.CLEANUP)
        Family.OTHER -> listOf(Step.BATTERY)
    }

    /** Android itself answers this one: no screen to read. */
    fun batteryIsDirect(family: Family): Boolean = family in setOf(Family.REALME, Family.SAMSUNG, Family.HUAWEI, Family.HONOR, Family.OTHER)

    fun key(family: Family, step: Step): String = family.name.lowercase() + "_" + step.name.lowercase()

    /** The packages that may show this step's setting; every other window is never read. */
    fun packages(family: Family): Set<String> = when (family) {
        Family.REALME -> setOf("com.oplus.battery", "com.oplus.safecenter", "com.oplus.safe", "com.coloros.oppoguardelf", "com.coloros.safecenter", SETTINGS)
        Family.SAMSUNG -> setOf("com.samsung.android.lool", "com.samsung.android.sm")
        Family.TRANSSION -> setOf(SETTINGS, "com.transsion.settings", "com.transsion.phonemaster", "com.cyin.himgr", "com.transsion.security",
            "com.transsion.phonemanager", "com.transsion.batterylab", "com.transsion.powercenter", "com.transsion.ossettingsext")
        Family.HONOR -> setOf("com.hihonor.systemmanager")
        Family.HUAWEI -> setOf("com.huawei.systemmanager")
        Family.OTHER -> emptySet()
        Family.XIAOMI -> setOf("com.miui.securitycenter", "com.miui.powerkeeper", SETTINGS)
        Family.OPPO -> setOf("com.oplus.battery", "com.oplus.safecenter", "com.oplus.safe", "com.coloros.oppoguardelf", "com.coloros.safecenter", "com.oppo.safe", SETTINGS)
        Family.ONEPLUS -> setOf("com.oplus.battery", "com.oplus.safecenter", "com.oplus.safe", "com.oneplus.security", SETTINGS)
        Family.VIVO -> setOf("com.vivo.permissionmanager", "com.vivo.abe", "com.iqoo.secure", "com.vivo.imanager", SETTINGS)
    }

    /** Whether the screen in [root] shows the step set correctly for this app. */
    fun isCorrect(family: Family, step: Step, root: UiNode, appNames: List<String> = APP_NAMES): Boolean {
        val s = Screen.of(root, appNames)
        return when (family) {
            Family.XIAOMI -> when (step) {
                Step.BATTERY -> s.isOn(NO_RESTRICTIONS) == true || s.selected(NO_RESTRICTIONS)
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> false
            }
            Family.OPPO -> when (step) {
                Step.BATTERY -> s.backgroundAllowed()
                Step.AUTOSTART -> s.isOn(AUTO_LAUNCH) == true
                Step.CLEANUP -> false
            }
            Family.ONEPLUS -> when (step) {
                Step.BATTERY -> s.backgroundAllowed()
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> false
            }
            Family.REALME -> when (step) {
                Step.BATTERY -> false
                Step.AUTOSTART -> s.backgroundAllowed()
                Step.CLEANUP -> s.hasAny(QUICK_FREEZE) && s.appSwitch() == false
            }
            Family.VIVO -> when (step) {
                Step.BATTERY -> s.isOn(VIVO_POWER) == true || (s.hasAny(VIVO_POWER) && s.appSwitch() == true)
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> false
            }
            Family.HUAWEI, Family.HONOR -> step == Step.AUTOSTART && !s.hasAny(MANUAL_SHEET) && s.appSwitch() == false && s.hasAny(APP_LAUNCH)
            Family.TRANSSION -> when (step) {
                Step.BATTERY -> s.hasApp && (s.isOn(NO_RESTRICTIONS) == true || s.selected(NO_RESTRICTIONS))
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> s.hasAny(CLEANUP_LABELS) && s.appSwitch() == false
            }
            Family.SAMSUNG -> when (step) {
                Step.BATTERY -> false
                Step.AUTOSTART -> s.hasApp && !s.picker && s.hasAny(NEVER_SLEEPING)
                Step.CLEANUP -> s.hasApp && !s.picker && s.hasAny(MEMORY_EXCLUDED)
            }
            Family.OTHER -> false
        }
    }

    fun showsApp(root: UiNode, appNames: List<String> = APP_NAMES): Boolean = Screen.of(root, appNames).hasApp

    /** The next menu entry on the way to the setting, or null when there is nowhere to go from here. */
    fun nextEntry(family: Family, step: Step, root: UiNode, tried: Set<String>, appNames: List<String> = APP_NAMES): Pair<String, UiNode>? {
        val s = Screen.of(root, appNames)
        for (group in entries(family, step)) s.entry(group, tried)?.let { return it }
        // A plain list of apps: open this app's row, never a row that holds a switch.
        if (family != Family.SAMSUNG && s.hasApp && s.appSwitch() == null) s.appRow(tried)?.let { return it }
        return null
    }

    private fun entries(family: Family, step: Step): List<List<String>> = when (family) {
        Family.OPPO, Family.ONEPLUS, Family.REALME -> when (step) {
            Step.BATTERY, Step.AUTOSTART -> if (step == Step.AUTOSTART && family == Family.ONEPLUS) listOf(AUTO_LAUNCH, APPS_MENU) else listOf(BATTERY_ENTRY, BATTERY_MENU)
            Step.CLEANUP -> listOf(QUICK_FREEZE)
        }
        Family.VIVO -> if (step == Step.BATTERY) listOf(VIVO_POWER, listOf("battery management", "power manager", "battery", "إدارة البطارية", "مدير الطاقة", "البطارية"))
            else listOf(AUTOSTART_WORDS, listOf("special app access", "special access", "special app permissions", "الوصول الخاص للتطبيقات"), APPS_MENU)
        Family.TRANSSION -> if (step == Step.AUTOSTART) listOf(AUTOSTART_WORDS, listOf("toolbox", "tools", "صندوق الأدوات", "الأدوات", "أدوات"), listOf("menu", "main menu", "القائمة", "القائمة الرئيسية")) else emptyList()
        Family.SAMSUNG -> if (step == Step.CLEANUP) listOf(MEMORY_EXCLUDED, listOf("memory", "الذاكرة")) else listOf(NEVER_SLEEPING)
        else -> emptyList()
    }

    private const val SETTINGS = "com.android.settings"
    private val NO_RESTRICTIONS = listOf("no restrictions", "unrestricted", "بدون قيود", "بلا قيود", "لا توجد قيود", "غير مقيد")
    private val BACKGROUND = listOf("allow background activity", "background activity", "allow app to run in background", "allow running in background",
        "run in background", "background running", "السماح بالنشاط في الخلفية", "النشاط في الخلفية", "السماح بنشاط الخلفية", "نشاط الخلفية", "التشغيل في الخلفية")
    private val BACKGROUND_TEXT = listOf("do not restrict background activity for this app", "don't restrict background activity for this app",
        "background activity is allowed for this app", "background activity is not restricted for this app")
    private val AUTO_LAUNCH = listOf("allow auto-launch", "allow auto launch", "allow automatic startup", "auto-launch", "auto launch", "automatic startup",
        "السماح بالتشغيل التلقائي", "التشغيل التلقائي", "السماح ببدء التشغيل التلقائي", "بدء التشغيل التلقائي")
    private val AUTOSTART_WORDS = listOf("background autostart", "auto-start", "auto start", "autostart", "startup apps", "startup manager", "startup management",
        "auto-start management", "autostart management", "التشغيل التلقائي", "بدء التشغيل التلقائي", "إدارة بدء التشغيل", "إدارة التشغيل التلقائي")
    private val VIVO_POWER = listOf("high background power consumption", "background power consumption", "high power consumption in background",
        "background power usage", "background power management", "استهلاك عالٍ للطاقة في الخلفية", "استهلاك عالي للطاقة في الخلفية", "إدارة استهلاك الطاقة في الخلفية", "إدارة استهلاك طاقة الخلفية")
    private val QUICK_FREEZE = listOf("app quick freeze", "quick freeze", "التجميد السريع", "تجميد التطبيقات")
    private val CLEANUP_LABELS = listOf("تنظيف شاشة القفل", "تنظيف عند قفل الشاشة", "lock screen cleanup", "lock-screen cleanup", "lockscreen cleanup")
    private val NEVER_SLEEPING = listOf("never sleeping apps", "never sleeping applications", "apps that won't be put to sleep", "apps that won’t be put to sleep", "تطبيقات لا تخلد للنوم", "تطبيقات عدم النوم")
    private val MEMORY_EXCLUDED = listOf("excluded apps", "excluded applications", "apps excluded from memory cleanup", "apps excluded from cleanup", "التطبيقات المستثناة")
    private val APP_LAUNCH = listOf("app launch", "launch management", "manage automatically", "تشغيل التطبيقات", "إدارة تشغيل التطبيق", "إدارة تلقائية")
    private val MANUAL_SHEET = listOf("secondary launch", "run in background", "manage manually", "التشغيل الثانوي", "إدارة يدوية")
    private val BATTERY_ENTRY = listOf("battery usage", "app battery usage", "battery usage details", "battery use", "app battery use", "battery usage for app",
        "power usage", "power usage details", "app battery management", "battery management", "استخدام البطارية", "استهلاك البطارية", "استخدام التطبيق للبطارية", "إدارة البطارية")
    private val BATTERY_MENU = listOf("battery", "power", "البطارية", "الطاقة", "استهلاك الطاقة")
    private val APPS_MENU = listOf("apps", "app management", "manage apps", "app manager", "applications", "application manager", "apps & permissions", "apps and permissions",
        "additional settings", "more settings", "التطبيقات", "إدارة التطبيقات", "مدير التطبيقات", "إعدادات إضافية")
    private val PICKER = listOf("choose apps", "select apps", "select applications", "اختر التطبيقات", "اختيار التطبيقات")

    private class Item(val node: UiNode, val label: String, val toggle: Boolean?, val cy: Int)

    private class Screen(private val items: List<Item>, private val appNames: List<String>) {
        private val app = items.filter { i -> appNames.any { it in i.label } }
        val hasApp get() = app.isNotEmpty()
        val picker get() = hasAny(PICKER)
        fun hasAny(words: List<String>) = items.any { i -> words.any { it in i.label } }

        private fun toggleNear(cy: Int): Boolean? = items.filter { it.toggle != null && kotlin.math.abs(it.cy - cy) <= ROW_PX }
            .minByOrNull { kotlin.math.abs(it.cy - cy) }?.toggle

        fun isOn(labels: List<String>): Boolean? = items.filter { i -> labels.any { it in i.label } }.firstNotNullOfOrNull { toggleNear(it.cy) }
        fun appSwitch(): Boolean? = app.firstNotNullOfOrNull { toggleNear(it.cy) }
        fun selected(labels: List<String>) = items.any { i -> labels.any { it in i.label } && (i.node.isSelected || i.toggle == true) }
        fun autostartListOn() = appSwitch() == true && hasAny(AUTOSTART_WORDS + AUTO_LAUNCH)
        fun backgroundAllowed(): Boolean = isOn(BACKGROUND) ?: hasAny(BACKGROUND_TEXT)

        fun entry(words: List<String>, tried: Set<String>): Pair<String, UiNode>? {
            for (i in items) {
                val text = i.label.trim()
                if (text !in words || text in tried || toggleNear(i.cy) != null) continue
                target(i.node)?.let { return text to it }
            }
            return null
        }

        fun appRow(tried: Set<String>): Pair<String, UiNode>? {
            if ("app_row" in tried) return null
            return app.firstNotNullOfOrNull { target(it.node) }?.let { "app_row" to it }
        }

        private fun target(node: UiNode): UiNode? {
            var current: UiNode? = node
            var hops = 0
            while (current != null && hops++ < 5) {
                if (current.isCheckable) return null
                if (current.isClickable && current.isEnabled) return current
                current = runCatching { current!!.parent() }.getOrNull()
            }
            return null
        }

        companion object {
            fun of(root: UiNode, appNames: List<String>): Screen {
                val out = ArrayList<Item>()
                val queue = ArrayDeque<UiNode>().apply { addLast(root) }
                var visited = 0
                while (queue.isNotEmpty() && visited++ < NODE_BUDGET) {
                    val n = queue.removeFirst()
                    val label = (n.text ?: n.description).orEmpty().lowercase().trim()
                    val toggle = readToggle(n)
                    if (label.isNotEmpty() || toggle != null) {
                        val b = runCatching { n.bounds() }.getOrNull()
                        if (b != null && !b.isEmpty) out += Item(n, label, toggle, b.centerY)
                    }
                    for (i in 0 until n.childCount) runCatching { n.child(i) }.getOrNull()?.let { queue.addLast(it) }
                }
                return Screen(out, appNames.map { it.lowercase() })
            }

            private fun readToggle(n: UiNode): Boolean? {
                val cls = n.className.orEmpty().lowercase()
                val isToggle = n.isCheckable || listOf("switch", "checkbox", "compoundbutton", "toggle").any { it in cls }
                if (n.isCheckable) return n.isChecked
                val state = n.stateText?.lowercase()?.trim()
                if (state != null) when (state) {
                    "on", "checked", "enabled", "مفعل", "مفعّل", "تشغيل", "محدد" -> return true
                    "off", "unchecked", "disabled", "غير مفعل", "إيقاف", "غير محدد" -> return false
                }
                return if (isToggle) n.isChecked else null
            }
        }
    }
}
