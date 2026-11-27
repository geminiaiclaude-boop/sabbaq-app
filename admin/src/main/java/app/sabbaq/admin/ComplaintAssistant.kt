package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Duration
import java.time.Instant

/**
 * The driver page's «مساعد الشكاوى» (owner, 2026-11-08): the administration picks what the driver complains about
 * and gets the answer from what the phone and the server already know, with the words to tell the driver. Nothing
 * here asks the driver anything; every line names the data it rests on.
 *
 * Only what the data shows is a problem (owner, 2026-11-22: «يفترض مشاكل وهذا ليس منطق هندسي صحيح»): a setting is a
 * problem only when the offers it rejected show in the driver's reasons, with their count; a setting that could cause
 * trouble with no trace yet is a risk; a state (off, offline) is a problem only for the complaint it explains; and the
 * general how-to lines stay inside the complaint picked, never in «what the driver faces now».
 */
object ComplaintAssistant {
    enum class Complaint { NOT_ACCEPTING, STOPS, NO_OFFERS, WRONG_ACCEPTS, SUBSCRIPTION, BUBBLE, NOTIFICATIONS, UPDATE }

    /** PROBLEM: the data shows it now. RISK: a setting or state that could cause it, with no trace in the data yet. */
    enum class Level { PROBLEM, RISK, NOTE, OK }

    /** One fact about the driver: what it means, and what to tell them; [key] names the cause, so one cause shows once. */
    data class Finding(val level: Level, val text: String, val tell: String? = null, val key: String? = null)

    data class Answer(val summary: String, val findings: List<Finding>)

    /** The rejection reasons the «reject when the destination is unknown» switches write (DecisionEngine). */
    private val UNKNOWN_DEST_REASONS = setOf("dest_zone_unknown_reject", "dest_exclude_zone_unknown_reject",
        "exclude_no_dest_safe_reject", "include_no_dest_safe_reject")
    private val NO_DEST_OFF_REASONS = setOf("no_dest_sniping_disabled")

    /** A phone-reported issue and the flag or device field that says the same thing, so they show as one cause. */
    private val ISSUE_KEY = mapOf("a11y_disabled" to "a11y", "a11y_not_connected" to "svc", "battery_optimized" to "bat",
        "background_restricted" to "bat", "standby_restricted" to "bat", "hibernation_on" to "hib", "offline" to "net",
        "license_invalid" to "lic", "notifications_off" to "ntf", "target_not_installed" to "tgt", "monitoring_off" to "live")

    private val BATTERY_ISSUES = setOf("battery_optimized", "background_restricted", "standby_restricted")

    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

    fun label(c: Complaint): String = when (c) {
        Complaint.NOT_ACCEPTING -> t("لا يقبل الطلبات", "Does not accept offers")
        Complaint.STOPS -> t("يتوقف أو يُغلق وحده", "Stops or closes by itself")
        Complaint.NO_OFFERS -> t("لا تصله طلبات", "Gets no offers")
        Complaint.WRONG_ACCEPTS -> t("يقبل طلبات لا يريدها", "Accepts offers they do not want")
        Complaint.SUBSCRIPTION -> t("الاشتراك أو التفعيل", "Subscription or activation")
        Complaint.BUBBLE -> t("الزر العائم لا يظهر", "The floating button is missing")
        Complaint.NOTIFICATIONS -> t("لا تصله الإشعارات", "Gets no notifications")
        Complaint.UPDATE -> t("التحديث", "Updating")
    }

    /**
     * What the driver faces now, before any complaint is picked: the problems the data shows, then the risks; never a
     * state that is only a cause for one complaint, nor a general how-to line. One line per cause.
     */
    fun scan(d: AdminDriverDetail, now: Instant = Instant.now()): List<Finding> =
        Complaint.entries.flatMap { answer(it, d, now, asCause = false).findings }
            .filter { it.level == Level.PROBLEM || it.level == Level.RISK }
            .sortedBy { it.level.ordinal }
            .distinctBy { it.key ?: it.text }

    /**
     * The answer to [c]. [asCause]: the complaint was picked, so a state that explains it (monitoring off, offline) is
     * its problem; without a complaint the same state is only noted.
     */
    fun answer(c: Complaint, d: AdminDriverDetail, now: Instant = Instant.now(), asCause: Boolean = true): Answer {
        val f = mutableListOf<Finding>()
        val r = d.row
        fun flagOff(key: String) = d.flags[key] == false
        val heartbeatAge = d.heartbeatAt?.let { Duration.between(it, now).toMinutes() }
        // The flags are the last heartbeat's: when the phone is offline they are said with their age.
        val stale = if (r.live == LiveState.OFFLINE && heartbeatAge != null)
            t(" (عند آخر اتصال قبل ${ago(heartbeatAge)})", " (at the last report, ${ago(heartbeatAge)} ago)") else ""
        val stateLevel = if (asCause) Level.PROBLEM else Level.NOTE
        // The server lists the week's and the day's top five reasons; a reason outside them reads as «no trace».
        fun rejected(codes: Set<String>) = d.rejectReasons.filter { it.code in codes }.sumOf { it.count }
        fun rejectedDay(codes: Set<String>) = d.rejectReasonsDay.filter { it.code in codes }.sumOf { it.count }

        // Shared facts every complaint starts from: account, plan, the app's connection.
        fun account() {
            when (r.status) {
                "banned" -> f += Finding(Level.PROBLEM, t("الحساب محظور، فلا يعمل سبّاق عنده.", "The account is blocked, so Sabbaq does not work for them."),
                    t("حسابك موقوف؛ تواصل مع الإدارة.", "Your account is suspended; contact the administration."), key = "status")
                "pending" -> f += Finding(Level.PROBLEM, t("الحساب معلّق ولم يُفعَّل.", "The account is pending and not activated."),
                    t("فعّل التجربة أو أرسل طلب الاشتراك من صفحة «حسابي».", "Start the trial or send the subscription request from «My account»."), key = "status")
                // Audit 19 M-01: a refused account was not said at all.
                "rejected" -> f += Finding(Level.PROBLEM, t("الحساب مرفوض، فلا يعمل سبّاق عنده.", "The account is refused, so Sabbaq does not work for them."),
                    t("حسابك مرفوض؛ تواصل مع الإدارة.", "Your account is refused; contact the administration."), key = "status")
            }
            when (r.plan) {
                PlanState.EXPIRED -> f += Finding(Level.PROBLEM, t("انتهى اشتراكه في ${fmtDate(r.planUntil)}، فالمحرك متوقف.", "Their access ended on ${fmtDate(r.planUntil)}, so the engine is stopped."),
                    t("جدّد اشتراكك من «حسابي» ← «تجديد الاشتراك»، ويعود سبّاق فور التفعيل.", "Renew from «My account» → «Renew», and Sabbaq resumes as soon as it is activated."), key = "plan")
                PlanState.NONE -> f += Finding(Level.PROBLEM, t("لا تجربة ولا اشتراك على حسابه.", "No trial and no subscription on the account."),
                    t("ابدأ التجربة المجانية من «حسابي» أو اشترك.", "Start the free trial from «My account» or subscribe."), key = "plan")
                else -> AdminConsole.daysLeft(r.planUntil, now)?.takeIf { it in 1..3 }?.let {
                    f += Finding(Level.NOTE, t("اشتراكه ينتهي خلال " + app.sabbaq.ui.ArabicCount.days(it.toInt()) + ".", "Their access ends in $it days."), key = "plan")
                }
            }
        }

        fun connection() {
            when (r.live) {
                LiveState.NEVER -> f += Finding(Level.PROBLEM, t("لم يتصل سبّاق بالخادم من جواله أبدًا بعد الدخول.", "Sabbaq never reported from their phone after sign-in."),
                    t("افتح سبّاق وسجّل الدخول مع اتصال بالإنترنت، واتركه دقيقتين.", "Open Sabbaq signed in, with internet, for two minutes."), key = "live")
                // Off or offline is a driver's normal state off shift: a problem only for the complaint it explains.
                LiveState.OFFLINE -> f += Finding(stateLevel, t("سبّاق لا يعمل على جواله الآن: آخر نبضة قبل ${ago(heartbeatAge)}.", "Sabbaq is not running on their phone now: last heartbeat ${ago(heartbeatAge)} ago."),
                    t("افتح سبّاق واضغط «ابدأ». إن كان يتوقف وحده فاتبع خطوات البطارية في «جاهزية الجهاز».", "Open Sabbaq and press «Start». If it stops by itself, follow the battery steps in «Device readiness»."), key = "live")
                LiveState.ONLINE -> f += Finding(stateLevel, t("سبّاق مفتوح لكن المتابعة مطفأة.", "Sabbaq is open but monitoring is off."),
                    t("اضغط «ابدأ» في «حالة العمل».", "Press «Start» on the work page."), key = "live")
                LiveState.MONITORING -> f += Finding(Level.OK, t("سبّاق يراقب الآن (آخر نبضة قبل ${ago(heartbeatAge)}).", "Sabbaq is monitoring now (last heartbeat ${ago(heartbeatAge)} ago)."), key = "live")
            }
            if (flagOff("a11y")) f += Finding(Level.PROBLEM, t("إذن إمكانية الوصول لسبّاق مطفأ: لا يرى سبّاق الطلبات", "Sabbaq's accessibility permission is off: Sabbaq cannot see offers") + stale + ".",
                t("الإعدادات ← إمكانية الوصول ← التطبيقات المثبتة ← سبّاق ← تشغيل.", "Settings → Accessibility → Installed apps → Sabbaq → On."), key = "a11y")
            else if (flagOff("svc")) f += Finding(Level.PROBLEM, t("الإذن مفعّل لكن أندرويد أوقف خدمة سبّاق", "The permission is on but Android stopped Sabbaq's service") + stale + ".",
                t("أطفئ إذن إمكانية الوصول لسبّاق وشغّله مرة أخرى، أو أعد تشغيل الجوال.", "Turn Sabbaq's accessibility permission off and on, or restart the phone."), key = "svc")
            if (flagOff("dis")) f += Finding(Level.PROBLEM, t("لم يوافق على شرح سبّاق، فلا ينقر سبّاق أي طلب", "They have not accepted Sabbaq's explanation, so Sabbaq taps no offer") + stale + ".",
                t("افتح سبّاق واقرأ الشرح واضغط «أوافق».", "Open Sabbaq, read the explanation and press «I agree»."), key = "dis")
            if (flagOff("ses")) f += Finding(Level.PROBLEM, t("الجوال بلا جلسة دخول", "The phone has no signed-in session") + stale + ".",
                t("سجّل الدخول في سبّاق من جديد.", "Sign in to Sabbaq again."), key = "ses")
            if (d.flags["oth"] == true) f += Finding(Level.PROBLEM, t("تطبيق الرحلات مثبت في ملف مستخدم آخر أو مساحة مزدوجة لا يراها سبّاق", "The ride app is installed in another user profile or a dual space Sabbaq cannot see") + stale + ".",
                t("ثبّت تطبيق الرحلات في الملف الرئيسي للجوال نفسه الذي فيه سبّاق.", "Install the ride app in the phone's main profile, the same one as Sabbaq."), key = "oth")
            if (d.flags["unk"] == true) f += Finding(Level.NOTE, t("تطبيق رحلات بحزمة لا يعرفها سبّاق مثبت على الجوال", "A ride app with a package Sabbaq does not know is installed") + stale + ".", key = "unk")
            if (flagOff("lic")) f += Finding(Level.PROBLEM, t("الجوال يرى الاشتراك غير صالح", "The phone sees the subscription as not valid") + stale + ".",
                t("افتح سبّاق مع الإنترنت ليتحقق من اشتراكك، أو سجّل الدخول من جديد.", "Open Sabbaq online so it checks your subscription, or sign in again."), key = "lic")
            if (flagOff("net")) f += Finding(stateLevel, t("الجوال بلا إنترنت عند آخر نبضة.", "The phone had no internet at the last heartbeat."), key = "net")
            if (flagOff("tgt")) f += Finding(Level.PROBLEM, t("تطبيق الرحلات المختار غير موجود على الجوال", "The chosen ride app is not on the phone") + stale + ".",
                t("اختر تطبيق الرحلات الصحيح في الإعدادات، وتأكد أنه مثبت في نفس ملف المستخدم.", "Choose the right ride app in settings and make sure it is installed in the same user profile."), key = "tgt")
            // The phone's own issue, unless a line above (or the battery lines) already says the same thing.
            val issueKey = ISSUE_KEY[r.issue] ?: r.issue
            AdminConsole.issueLabel(r.issue)?.takeIf { f.none { x -> x.key == issueKey } && issueKey != "bat" && issueKey != "hib" }?.let {
                val level = when (issueKey) {
                    "live", "net" -> stateLevel
                    "power_save" -> Level.RISK
                    else -> Level.PROBLEM
                }
                f += Finding(level, t("الجوال يبلّغ: $it", "The phone reports: $it") + stale + ".", issueTell(r.issue), key = issueKey)
            }
        }

        // A restriction is a risk: the data shows the setting, not that Android stopped Sabbaq because of it.
        fun battery() {
            val restricted = flagOff("bat") || d.device["bat"] == "0" || r.issue in BATTERY_ISSUES
            // One battery line: the background restriction is said only when the battery line below is not.
            if (d.flags["bg"] == true && !restricted) f += Finding(Level.RISK, t("أندرويد يقيّد سبّاق في الخلفية", "Android restricts Sabbaq in the background") + stale + ".",
                t("الإعدادات ← التطبيقات ← سبّاق ← البطارية ← «السماح بالنشاط في الخلفية».", "Settings → Apps → Sabbaq → Battery → «Allow background activity»."), key = "bg")
            if (d.flags["pwr"] == true && f.none { it.key == "power_save" }) f += Finding(Level.RISK, t("وضع توفير الطاقة مفعّل على الجوال", "Power saving is on on the phone") + stale + ".",
                t("أطفئ توفير الطاقة أثناء العمل.", "Turn power saving off while working."), key = "power_save")
            if (restricted)
                f += Finding(Level.RISK, t("قيود البطارية مفعّلة: قد يوقف أندرويد سبّاق في الخلفية", "Battery restrictions are on: Android may stop Sabbaq in the background") + stale + ".",
                    t("الإعدادات ← التطبيقات ← سبّاق ← البطارية ← «غير مقيّد».", "Settings → Apps → Sabbaq → Battery → «Unrestricted»."), key = "bat")
            if (d.device["hib"] == "1" || r.issue == "hibernation_on")
                f += Finding(Level.RISK, t("«إيقاف نشاط التطبيق إذا لم يُستخدم» مفعّل: يوقف أندرويد سبّاق إن لم يُفتح مدة طويلة",
                    "«Pause app activity if unused» is on: Android stops Sabbaq if it is not opened for a long time") + stale + ".",
                    t("الإعدادات ← التطبيقات ← سبّاق ← أطفئ «إيقاف نشاط التطبيق».", "Settings → Apps → Sabbaq → turn off «Pause app activity»."), key = "hib")
            AdminConsole.deviceLine(d.device)?.let { f += Finding(Level.OK, t("الجوال: $it", "Phone: $it"), key = "device") }
        }

        fun conditions(acceptingMore: Boolean) {
            val unknownWeek = rejected(UNKNOWN_DEST_REASONS)
            if (d.conditions.isEmpty()) {
                // An older app sends no conditions; the rejections it sends still show the switch at work.
                if (acceptingMore && unknownWeek > 0) f += destinationSwitch(unknownWeek, rejectedDay(UNKNOWN_DEST_REASONS),
                    t("«ارفض إذا لم تُعرف الوجهة» مفعّل", "«Reject when the destination is unknown» is on"),
                    t("في شروطك أطفئ «ارفض إذا لم تُعرف الوجهة».", "In your conditions, turn off «reject when the destination is unknown»."), "unknown_dest")
                f += Finding(Level.NOTE, t("نسخته لا ترسل شروطه، فلا أعرفها.", "Their version does not send their conditions."), key = "no_conditions_report")
                return
            }
            val on = { k: String -> d.conditions[k] == "1" }
            val unknown = listOf("iu", "eu", "zu", "zxu").filter(on)
            if (acceptingMore && unknown.isNotEmpty()) f += destinationSwitch(unknownWeek, rejectedDay(UNKNOWN_DEST_REASONS),
                t("«ارفض إذا لم تُعرف الوجهة» مفعّل (${unknown.size} مفتاح)", "«Reject when the destination is unknown» is on (${unknown.size} switches)"),
                t("في شروطك أطفئ «ارفض إذا لم تُعرف الوجهة».", "In your conditions, turn off «reject when the destination is unknown»."), "unknown_dest")
            if (acceptingMore && d.conditions["nd"] == "0") f += destinationSwitch(rejected(NO_DEST_OFF_REASONS), rejectedDay(NO_DEST_OFF_REASONS),
                t("«قنص الطلبات بدون وجهة» مطفأ", "«Accept offers without a destination» is off"),
                t("شغّل «قنص الطلبات بدون وجهة» في شروط القيادة.", "Turn on «accept offers without a destination» in the driving conditions."), "no_dest")
            val active = listOf("pr", "tm", "inc", "exc", "zi", "ze", "sd", "pay").count(on)
            // Accepting without a condition is the driver's choice: it answers «accepts offers I do not want», nothing else.
            if (!acceptingMore && active == 0) f += Finding(Level.NOTE, t("لا شرط مفعّل عنده، فيقبل سبّاق كل طلب.", "No condition is on, so Sabbaq accepts every offer."),
                t("ضع حدًا للأجرة أو وقت الوصول أو مناطق تتجنبها في «طلبات تناسبك».", "Set a fare or pickup-time limit, or zones to avoid, in «Offers that suit you»."), key = "no_condition")
            if (!acceptingMore && d.conditions["or"] == "1") f += Finding(Level.NOTE, t("شروطه مربوطة بـ«أو»: يكفي شرط واحد ليقبل.", "Their conditions combine with OR: one is enough to accept."),
                t("اجعل الربط «و» إن أردت أن تتحقق كل الشروط.", "Set the combination to AND if all conditions must hold."), key = "or")
        }

        fun activity() {
            val newToday = r.createdAt?.let { Duration.between(it, now).toHours() < 24 } == true
            if (d.dayOffers == 0L && r.live == LiveState.MONITORING) f += Finding(if (newToday) Level.NOTE else Level.PROBLEM,
                t("لم يرَ سبّاق أي طلب خلال 24 ساعة رغم أنه يراقب", "Sabbaq saw no offer in 24 hours although it is monitoring") +
                    (if (newToday) t(" (سجّل اليوم).", " (signed up today).") else "."),
                t("تأكد أنك متصل في تطبيق الرحلات وتصلك طلبات فيه، وأن تطبيق الرحلات المختار في سبّاق هو نفسه.", "Make sure you are online in the ride app and get offers there, and that Sabbaq's chosen ride app is the same."), key = "no_offers")
            if (d.dayOffers > 0) f += Finding(Level.OK, t("آخر 24 ساعة: رأى ${d.dayOffers} طلبًا، طابق ${d.dayMatched}، رُفض ${d.dayRejected}، نقر ${d.dayTaps}، تأكد ${d.dayConfirmed}.",
                "Last 24 hours: ${d.dayOffers} seen, ${d.dayMatched} matched, ${d.dayRejected} rejected, ${d.dayTaps} taps, ${d.dayConfirmed} confirmed."), key = "day")
            if (d.weekMatched > 0 && d.weekTaps == 0L) f += Finding(Level.PROBLEM, t("طابقت ${d.weekMatched} طلبات شروطه هذا الأسبوع ولم يُنقر أي منها: شيء يمنع النقر.", "${d.weekMatched} offers matched this week but none was tapped: something blocks tapping."),
                t("أرسل «تشخيص الشكوى» للمطوّر.", "Send the complaint diagnosis to the developer."), key = "no_taps")
            if (d.weekTaps >= 5 && d.weekConfirmed * 2 < d.weekTaps) {
                f += Finding(Level.PROBLEM,
                    t("نقر سبّاق ${d.weekTaps} مرة هذا الأسبوع وتأكد ${d.weekConfirmed} فقط: أغلب النقرات لم تقبل الطلب أو سبقه سائق آخر.",
                        "Sabbaq tapped ${d.weekTaps} times this week and only ${d.weekConfirmed} were confirmed: most taps did not take the offer, or another driver was faster."),
                    t("فعّل «التيربو» إن لم يكن مفعّلًا، وأغلق التطبيقات التي تظهر فوق الشاشة.", "Turn on «Turbo» if it is off, and close apps that draw over the screen."), key = "unconfirmed")
                // A new ride-app version that moved its button breaks every driver on it (Jeeny 24.1.0, 2026-11-08): it is fixed
                // remotely, not by the driver.
                // The phone's own text: used only when it is a plain version (security review: it goes into a repair request).
                d.rideAppVersion?.takeIf { Regex("^[0-9A-Za-z._-]{1,32}$").matches(it) }?.let { v ->
                    f += Finding(Level.NOTE, t("تطبيق الرحلات عنده بالنسخة $v. إن كانت النسخة نفسها تهبط عند سائقين آخرين فالخلل في قراءتها ويُصلح عن بعد بلا تحديث: أرسل للمدير طلب الإصلاح «إصلاح محرك سبّاق: $v».",
                        "Their ride app is version $v. If the same version drops for other drivers, reading it is broken and is fixed remotely with no update: send the administrator the repair request «Sabbaq engine repair: $v»."), key = "ride_version")
                }
            }
            val top = d.rejectReasonsDay.firstOrNull() ?: d.rejectReasons.firstOrNull()
            if (top != null && d.dayRejected > 0 && d.dayMatched == 0L) f += Finding(Level.PROBLEM,
                t("كل الطلبات اليوم رُفضت، وأكثر سبب: ${AdminConsole.reasonLabel(top.code)} (${top.count}).", "Every offer today was rejected; top reason: ${AdminConsole.reasonLabel(top.code)} (${top.count})."),
                t("راجع شروطك في «طلبات تناسبك»؛ سبّاق يرفض ما يخالفها.", "Review your conditions in «Offers that suit you»; Sabbaq rejects what breaks them."), key = "all_rejected")
            if (d.rejectInsight.isNotEmpty()) RejectionExplain.of(d.rejectInsight).let { f += Finding(Level.NOTE, it.title + ". " + it.advice, key = "insight") }
        }

        when (c) {
            Complaint.NOT_ACCEPTING -> { account(); connection(); activity(); conditions(acceptingMore = true) }
            Complaint.STOPS -> { connection(); battery(); account() }
            Complaint.NO_OFFERS -> { connection(); activity(); conditions(acceptingMore = true) }
            Complaint.WRONG_ACCEPTS -> { conditions(acceptingMore = false); activity() }
            Complaint.SUBSCRIPTION -> {
                account()
                when (r.plan) {
                    PlanState.SUBSCRIBED -> f += Finding(Level.OK, t("مشترك حتى ${fmtDate(r.proUntil)}.", "Subscribed until ${fmtDate(r.proUntil)}."))
                    PlanState.TRIAL -> f += Finding(Level.OK, t("في التجربة حتى ${fmtDate(r.trialUntil)}.", "On trial until ${fmtDate(r.trialUntil)}."))
                    else -> Unit
                }
                if (flagOff("lic")) f += Finding(Level.PROBLEM, t("الجوال لم يستلم التفعيل بعد.", "The phone has not received the activation yet."),
                    t("افتح سبّاق مع الإنترنت؛ يتحقق من اشتراكك خلال دقيقة.", "Open Sabbaq online; it checks your subscription within a minute."), key = "lic")
                if (d.codes.isNotEmpty()) f += Finding(Level.OK, t("استخدم ${d.codes.size} كود تفعيل، آخرها ${fmtDate(d.codes.first().redeemedAt)}.", "Redeemed ${d.codes.size} codes, the last on ${fmtDate(d.codes.first().redeemedAt)}."))
            }
            Complaint.BUBBLE -> {
                connection()
                f += Finding(Level.NOTE, t("الزر العائم يحتاج إذن «الظهور فوق التطبيقات» ومفتاحه في «حالة العمل».", "The floating button needs the «display over other apps» permission and its switch on the work page."),
                    t("الإعدادات ← التطبيقات ← سبّاق ← الظهور فوق التطبيقات ← سماح، ثم شغّل «الزر العائم» في «حالة العمل».",
                        "Settings → Apps → Sabbaq → Display over other apps → Allow, then turn on «Floating button» on the work page."))
            }
            Complaint.NOTIFICATIONS -> {
                if (flagOff("ntf") || r.issue == "notifications_off") f += Finding(Level.PROBLEM, t("إشعارات سبّاق مطفأة في الجوال.", "Sabbaq's notifications are off on the phone."),
                    t("الإعدادات ← التطبيقات ← سبّاق ← الإشعارات ← تشغيل.", "Settings → Apps → Sabbaq → Notifications → On."), key = "ntf")
                f += Finding(Level.OK, t("أُرسل له ${d.notifications30d} إشعار خلال 30 يومًا.", "${d.notifications30d} notifications were sent to them in 30 days."))
                battery()
            }
            Complaint.UPDATE -> {
                f += Finding(Level.OK, t("نسخته: ${r.versionName ?: "غير معروفة"}.", "Their version: ${r.versionName ?: "unknown"}."))
                if (r.issue == "update_required") f += Finding(Level.PROBLEM, t("نسخته أقدم من الحد الأدنى، فتوقف النقر.", "Their version is below the minimum, so tapping stopped."),
                    t("افتح إشعار «تحديث سبّاق متاح» أو حمّل النسخة من رابط التحميل.", "Open the «Sabbaq update available» notification or download it from the download link."), key = "update_required")
                f += Finding(Level.NOTE, t("إن فشل التثبيت: يسمح لسبّاق بـ«تثبيت تطبيقات غير معروفة» من إعدادات الجوال.", "If installing fails: allow Sabbaq to «install unknown apps» in phone settings."))
            }
        }
        val shown = f.sortedBy { it.level.ordinal }.distinctBy { it.key ?: it.text }
        val problems = shown.filter { it.level == Level.PROBLEM }
        val risks = shown.filter { it.level == Level.RISK }
        val summary = when {
            problems.size == 1 -> t("السبب الظاهر في بياناته: ${problems.first().text}", "The cause the data shows: ${problems.first().text}")
            problems.size > 1 -> t("بياناته تُظهر ${problems.size} أسباب؛ ابدأ بالأول.", "The data shows ${problems.size} causes; start with the first.")
            risks.isNotEmpty() -> t("لا سبب ظاهر في بياناته. أقرب احتمال، ولم يظهر أثره بعد: ${risks.first().text}",
                "No cause shows in the data. The closest possibility, with no trace yet: ${risks.first().text}")
            else -> t("لم أجد في بيانات جواله سببًا لهذه الشكوى. اطلب منه صورة الشاشة وقت المشكلة ومعرّف الدعم، ثم افتح «تشخيص الشكوى».",
                "Nothing in their phone's data explains this complaint. Ask for a screenshot at the time and their support ID, then open «Diagnose complaint».")
        }
        return Answer(summary, shown)
    }

    /**
     * A destination switch judged by its effect: a problem with the count when offers it rejected show in the week's
     * reasons, a risk when they do not.
     */
    private fun destinationSwitch(week: Long, day: Long, what: String, tell: String, key: String): Finding =
        if (week > 0) Finding(Level.PROBLEM,
            t("$what، ورفض بسببه $week طلبًا في 7 أيام (منها $day في آخر 24 ساعة).", "$what, and it rejected $week offers in 7 days ($day in the last 24 hours)."), tell, key)
        else Finding(Level.RISK,
            t("$what، ولا رفض بسببه بين أكثر أسباب رفضه في 7 أيام.", "$what, with no rejection from it among their top reasons in 7 days."), tell, key)

    private fun issueTell(issue: String?): String? = when (issue) {
        "battery_optimized", "background_restricted", "standby_restricted" ->
            t("الإعدادات ← التطبيقات ← سبّاق ← البطارية ← «غير مقيّد».", "Settings → Apps → Sabbaq → Battery → «Unrestricted».")
        "power_save" -> t("أطفئ وضع توفير الطاقة أثناء العمل.", "Turn off power saving while working.")
        "hibernation_on" -> t("الإعدادات ← التطبيقات ← سبّاق ← أطفئ «إيقاف نشاط التطبيق».", "Settings → Apps → Sabbaq → turn off «Pause app activity».")
        "signed_out" -> t("سجّل الدخول في سبّاق من جديد.", "Sign in to Sabbaq again.")
        "disclosure_required" -> t("افتح سبّاق ووافق على الإفصاح ثم اضغط «ابدأ».", "Open Sabbaq, accept the disclosure, then press «Start».")
        "monitoring_off" -> t("اضغط «ابدأ» في «حالة العمل».", "Press «Start» on the work page.")
        "update_required" -> t("حدّث سبّاق من إشعار التحديث أو رابط التحميل.", "Update Sabbaq from the update notification or the download link.")
        "target_other_profile" -> t("ثبّت تطبيق الرحلات وسبّاق في نفس ملف المستخدم (لا في المجلد الآمن أو التطبيقات المزدوجة).", "Install the ride app and Sabbaq in the same user profile (not Secure Folder or Dual apps).")
        else -> null
    }

    private fun ago(raw: Long?): String {
        // A server clock a little ahead of the phone's is «now», never «-1 minute ago» (audit A6-13).
        val minutes = raw?.coerceAtLeast(0)
        return agoText(minutes)
    }

    private fun agoText(minutes: Long?): String = when {
        minutes == null -> t("غير معروف", "unknown")
        minutes < 60 -> t("$minutes دقيقة", "$minutes min")
        minutes < 48 * 60 -> t("${minutes / 60} ساعة", "${minutes / 60} h")
        else -> t("${minutes / 1440} يوم", "${minutes / 1440} days")
    }

    /**
     * The date in the phone's own zone, the one the driver reads (review admin #35): `Instant.toString()` was the UTC
     * date, a day early for an end at 01:30 in Riyadh.
     */
    internal fun fmtDate(at: Instant?, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        at?.atZone(zone)?.toLocalDate()?.toString() ?: t("غير محدد", "not set")
}
