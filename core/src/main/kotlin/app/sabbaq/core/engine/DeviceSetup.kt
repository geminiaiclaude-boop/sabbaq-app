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
    fun isCorrect(family: Family, step: Step, root: UiNode, appNames: List<String> = APP_NAMES, policy: EnginePolicy = EnginePolicy.DEFAULT): Boolean {
        val w = Words(policy)
        val s = Screen.of(root, appNames, w)
        return when (family) {
            Family.XIAOMI -> when (step) {
                Step.BATTERY -> s.isOn(w.NO_RESTRICTIONS) == true || s.selected(w.NO_RESTRICTIONS)
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> false
            }
            Family.OPPO -> when (step) {
                Step.BATTERY -> s.backgroundAllowed()
                Step.AUTOSTART -> s.isOn(w.AUTO_LAUNCH) == true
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
                Step.CLEANUP -> s.hasAny(w.QUICK_FREEZE) && s.appSwitch() == false
            }
            Family.VIVO -> when (step) {
                Step.BATTERY -> s.isOn(w.VIVO_POWER) == true || (s.hasAny(w.VIVO_POWER) && s.appSwitch() == true)
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> false
            }
            Family.HUAWEI, Family.HONOR -> step == Step.AUTOSTART && !s.hasAny(w.MANUAL_SHEET) && s.appSwitch() == false && s.hasAny(w.APP_LAUNCH)
            Family.TRANSSION -> when (step) {
                Step.BATTERY -> s.hasApp && (s.isOn(w.NO_RESTRICTIONS) == true || s.selected(w.NO_RESTRICTIONS))
                Step.AUTOSTART -> s.autostartListOn()
                Step.CLEANUP -> s.hasAny(w.CLEANUP_LABELS) && s.appSwitch() == false
            }
            Family.SAMSUNG -> when (step) {
                Step.BATTERY -> false
                Step.AUTOSTART -> s.hasApp && !s.picker && s.hasAny(w.NEVER_SLEEPING)
                Step.CLEANUP -> s.hasApp && !s.picker && s.hasAny(w.MEMORY_EXCLUDED)
            }
            Family.OTHER -> false
        }
    }

    /** What a failed check saw, without any text of the screen (it lists the driver's apps): «app=1,tog=0». */
    fun shape(root: UiNode, appNames: List<String> = APP_NAMES): String {
        val s = Screen.of(root, appNames, Words(EnginePolicy.DEFAULT))
        return "app=" + (if (s.hasApp) 1 else 0) + ",tog=" + (if (s.hasToggle) 1 else 0)
    }

    fun showsApp(root: UiNode, appNames: List<String> = APP_NAMES): Boolean = Screen.of(root, appNames, Words(EnginePolicy.DEFAULT)).hasApp

    /** The next menu entry on the way to the setting, or null when there is nowhere to go from here. */
    fun nextEntry(family: Family, step: Step, root: UiNode, tried: Set<String>, appNames: List<String> = APP_NAMES, policy: EnginePolicy = EnginePolicy.DEFAULT): Pair<String, UiNode>? {
        val w = Words(policy)
        val s = Screen.of(root, appNames, w)
        for (group in entries(family, step, w)) s.entry(group, tried)?.let { return it }
        // A plain list of apps: open this app's row, never a row that holds a switch.
        if (family != Family.SAMSUNG && s.hasApp && s.appSwitch() == null) s.appRow(tried)?.let { return it }
        return null
    }

    private fun entries(family: Family, step: Step, w: Words): List<List<String>> = when (family) {
        Family.OPPO, Family.ONEPLUS, Family.REALME -> when (step) {
            Step.BATTERY, Step.AUTOSTART -> if (step == Step.AUTOSTART && family == Family.ONEPLUS) listOf(w.AUTO_LAUNCH, w.APPS_MENU) else listOf(w.BATTERY_ENTRY, w.BATTERY_MENU)
            Step.CLEANUP -> listOf(w.QUICK_FREEZE)
        }
        Family.VIVO -> if (step == Step.BATTERY) listOf(w.VIVO_POWER, w.VIVO_BATTERY_MENU)
            else listOf(w.AUTOSTART_WORDS, w.SPECIAL_ACCESS, w.APPS_MENU)
        Family.TRANSSION -> if (step == Step.AUTOSTART) listOf(w.AUTOSTART_WORDS, w.TOOLBOX, w.MAIN_MENU) else emptyList()
        Family.SAMSUNG -> if (step == Step.CLEANUP) listOf(w.MEMORY_EXCLUDED, w.MEMORY_MENU) else listOf(w.NEVER_SLEEPING)
        else -> emptyList()
    }

    private const val SETTINGS = "com.android.settings"
    val NO_RESTRICTIONS = listOf("no restrictions", "unrestricted", "بدون قيود", "بلا قيود", "لا توجد قيود", "غير مقيد")
    val BACKGROUND = listOf("allow background activity", "background activity", "allow app to run in background", "allow running in background",
        "run in background", "background running", "السماح بالنشاط في الخلفية", "النشاط في الخلفية", "السماح بنشاط الخلفية", "نشاط الخلفية", "التشغيل في الخلفية")
    val BACKGROUND_TEXT = listOf("do not restrict background activity for this app", "don't restrict background activity for this app",
        "background activity is allowed for this app", "background activity is not restricted for this app")
    val AUTO_LAUNCH = listOf("allow auto-launch", "allow auto launch", "allow automatic startup", "auto-launch", "auto launch", "automatic startup",
        "السماح بالتشغيل التلقائي", "التشغيل التلقائي", "السماح ببدء التشغيل التلقائي", "بدء التشغيل التلقائي")
    val AUTOSTART_WORDS = listOf("background autostart", "auto-start", "auto start", "autostart", "startup apps", "startup manager", "startup management",
        "auto-start management", "autostart management", "التشغيل التلقائي", "بدء التشغيل التلقائي", "إدارة بدء التشغيل", "إدارة التشغيل التلقائي")
    val VIVO_POWER = listOf("high background power consumption", "background power consumption", "high power consumption in background",
        "background power usage", "background power management", "استهلاك عالٍ للطاقة في الخلفية", "استهلاك عالي للطاقة في الخلفية", "إدارة استهلاك الطاقة في الخلفية", "إدارة استهلاك طاقة الخلفية")
    val QUICK_FREEZE = listOf("app quick freeze", "quick freeze", "التجميد السريع", "تجميد التطبيقات")
    val CLEANUP_LABELS = listOf("تنظيف شاشة القفل", "تنظيف عند قفل الشاشة", "lock screen cleanup", "lock-screen cleanup", "lockscreen cleanup")
    val NEVER_SLEEPING = listOf("never sleeping apps", "never sleeping applications", "apps that won't be put to sleep", "apps that won’t be put to sleep", "تطبيقات لا تخلد للنوم", "تطبيقات عدم النوم")
    val MEMORY_EXCLUDED = listOf("excluded apps", "excluded applications", "apps excluded from memory cleanup", "apps excluded from cleanup", "التطبيقات المستثناة")
    val APP_LAUNCH = listOf("app launch", "launch management", "manage automatically", "تشغيل التطبيقات", "إدارة تشغيل التطبيق", "إدارة تلقائية")
    val MANUAL_SHEET = listOf("secondary launch", "run in background", "manage manually", "التشغيل الثانوي", "إدارة يدوية")
    val BATTERY_ENTRY = listOf("battery usage", "app battery usage", "battery usage details", "battery use", "app battery use", "battery usage for app",
        "power usage", "power usage details", "app battery management", "battery management", "استخدام البطارية", "استهلاك البطارية", "استخدام التطبيق للبطارية", "إدارة البطارية")
    val BATTERY_MENU = listOf("battery", "power", "البطارية", "الطاقة", "استهلاك الطاقة")
    val APPS_MENU = listOf("apps", "app management", "manage apps", "app manager", "applications", "application manager", "apps & permissions", "apps and permissions",
        "additional settings", "more settings", "التطبيقات", "إدارة التطبيقات", "مدير التطبيقات", "إعدادات إضافية")
    val PICKER = listOf("choose apps", "select apps", "select applications", "اختر التطبيقات", "اختيار التطبيقات")

    val VIVO_BATTERY_MENU = listOf("battery management", "power manager", "battery", "إدارة البطارية", "مدير الطاقة", "البطارية")
    val SPECIAL_ACCESS = listOf("special app access", "special access", "special app permissions", "الوصول الخاص للتطبيقات")
    val TOOLBOX = listOf("toolbox", "tools", "صندوق الأدوات", "الأدوات", "أدوات")
    val MAIN_MENU = listOf("menu", "main menu", "القائمة", "القائمة الرئيسية")
    val MEMORY_MENU = listOf("memory", "الذاكرة")

    /** This policy's words for the phone's settings screens (built in: the lists above). */
    class Words(p: EnginePolicy) {
        val NO_RESTRICTIONS = p.words("setup.no_restrictions")
        val BACKGROUND = p.words("setup.background")
        val BACKGROUND_TEXT = p.words("setup.background_text")
        val AUTO_LAUNCH = p.words("setup.auto_launch")
        val AUTOSTART_WORDS = p.words("setup.autostart")
        val VIVO_POWER = p.words("setup.vivo_power")
        val QUICK_FREEZE = p.words("setup.quick_freeze")
        val CLEANUP_LABELS = p.words("setup.cleanup")
        val NEVER_SLEEPING = p.words("setup.never_sleeping")
        val MEMORY_EXCLUDED = p.words("setup.memory_excluded")
        val APP_LAUNCH = p.words("setup.app_launch")
        val MANUAL_SHEET = p.words("setup.manual_sheet")
        val BATTERY_ENTRY = p.words("setup.battery_entry")
        val BATTERY_MENU = p.words("setup.battery_menu")
        val APPS_MENU = p.words("setup.apps_menu")
        val PICKER = p.words("setup.picker")
        val VIVO_BATTERY_MENU = p.words("setup.vivo_battery_menu")
        val SPECIAL_ACCESS = p.words("setup.special_access")
        val TOOLBOX = p.words("setup.toolbox")
        val MAIN_MENU = p.words("setup.main_menu")
        val MEMORY_MENU = p.words("setup.memory_menu")
    }

    private class Item(val node: UiNode, val label: String, val toggle: Boolean?, val cy: Int, val cx: Int = 0)

    private class Screen(private val items: List<Item>, private val appNames: List<String>, val w: Words, private val screenHeight: Int = 2400) {
        private val app = items.filter { i -> appNames.any { isAppLabel(i.label, it) } }
        val hasApp get() = app.isNotEmpty()
        val hasToggle get() = items.any { it.toggle != null }
        val picker get() = hasAny(w.PICKER)
        fun hasAny(words: List<String>) = items.any { i -> words.any { it in i.label } }

        /**
         * The switch of [label]'s row: the one inside the label's row container (its nearest ancestor of at most a fifth of
         * the screen that holds a switch), whatever the density; else the nearest within [ROW_PX] (scaled with the screen
         * from 2400 px), as before. A two-line row on a dense screen put the label's centre farther than 48 px from its switch.
         */
        private fun toggleOf(label: Item): Boolean? {
            label.toggle?.let { return it }
            var a = runCatching { label.node.parent() }.getOrNull()
            var hops = 0
            while (a != null && hops++ < 4) {
                val b = runCatching { a.bounds() }.getOrNull()
                if (b == null || b.bottom - b.top > screenHeight / 5) break
                items.filter { it.toggle != null && it !== label && it.cy in b.top..b.bottom && it.cx in b.left..b.right }
                    .minByOrNull { kotlin.math.abs(it.cy - label.cy) }?.let { return it.toggle }
                a = runCatching { a!!.parent() }.getOrNull()
            }
            return toggleNear(label.cy)
        }

        private fun toggleNear(cy: Int): Boolean? {
            val row = (ROW_PX * (screenHeight / 2400.0).coerceAtLeast(1.0)).toInt()
            return items.filter { it.toggle != null && kotlin.math.abs(it.cy - cy) <= row }.minByOrNull { kotlin.math.abs(it.cy - cy) }?.toggle
        }

        fun isOn(labels: List<String>): Boolean? = items.filter { i -> labels.any { it in i.label } }.firstNotNullOfOrNull { toggleOf(it) }
        fun appSwitch(): Boolean? = app.firstNotNullOfOrNull { toggleOf(it) }
        fun selected(labels: List<String>) = items.any { i -> labels.any { it in i.label } && (i.node.isSelected || i.toggle == true) }
        fun autostartListOn() = appSwitch() == true && hasAny(w.AUTOSTART_WORDS + w.AUTO_LAUNCH)
        fun backgroundAllowed(): Boolean = isOn(w.BACKGROUND) ?: hasAny(w.BACKGROUND_TEXT)

        fun entry(words: List<String>, tried: Set<String>): Pair<String, UiNode>? {
            for (i in items) {
                val text = i.label.trim()
                if (text !in words || text in tried || toggleOf(i) != null) continue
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
            /**
             * The app's own row: its name as the whole label, diacritics aside, or followed only by a non-letter («سبّاق
             * (2.0.7)»). «سباق» inside another app's name («سباق السيارات») is a game's row, not Sabbaq's (audit A1-18).
             */
            fun isAppLabel(label: String, name: String): Boolean {
                val l = plain(label); val n = plain(name)
                if (n.isEmpty() || !l.startsWith(n)) return false
                val rest = l.substring(n.length).trimStart()
                return rest.isEmpty() || !rest.first().isLetter()
            }

            private fun plain(text: String): String = text.lowercase().trim().filterNot { it in '\u064b'..'\u0652' || it == '\u0670' }

            fun of(root: UiNode, appNames: List<String>, w: Words): Screen {
                val out = ArrayList<Item>()
                val queue = ArrayDeque<UiNode>().apply { addLast(root) }
                var visited = 0
                while (queue.isNotEmpty() && visited++ < NODE_BUDGET) {
                    val n = queue.removeFirst()
                    val label = (n.text ?: n.description).orEmpty().lowercase().trim()
                    val toggle = readToggle(n)
                    if (label.isNotEmpty() || toggle != null) {
                        val b = runCatching { n.bounds() }.getOrNull()
                        if (b != null && !b.isEmpty) out += Item(n, label, toggle, b.centerY, b.centerX)
                    }
                    for (i in 0 until n.childCount) {
                        if (queue.size >= NODE_BUDGET) break
                        if (visited + queue.size >= NODE_BUDGET) break
                        runCatching { n.child(i) }.getOrNull()?.let { queue.addLast(it) }
                    }
                }
                val height = runCatching { root.bounds().bottom }.getOrDefault(0).takeIf { it > 0 } ?: 2400
                return Screen(out, appNames.map { it.lowercase() }, w, height)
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
