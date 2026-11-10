package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Duration
import java.time.Instant

/**
 * The driver page's «مساعد الشكاوى» (owner, 2026-11-08): the administration picks what the driver complains about
 * and gets the answer from what the phone and the server already know, with the words to tell the driver. Nothing
 * here asks the driver anything; every line names the data it rests on.
 */
object ComplaintAssistant {
    enum class Complaint { NOT_ACCEPTING, STOPS, NO_OFFERS, WRONG_ACCEPTS, SUBSCRIPTION, BUBBLE, NOTIFICATIONS, UPDATE }

    enum class Level { PROBLEM, NOTE, OK }

    /** One fact about the driver: what it means, and what to tell them when it is a problem. */
    data class Finding(val level: Level, val text: String, val tell: String? = null)

    data class Answer(val summary: String, val findings: List<Finding>)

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

    /** Everything wrong now, problems first; the page shows it before any complaint is picked. */
    fun scan(d: AdminDriverDetail, now: Instant = Instant.now()): List<Finding> =
        Complaint.entries.flatMap { answer(it, d, now).findings }.filter { it.level != Level.OK }.distinctBy { it.text }
            .sortedBy { it.level.ordinal }

    fun answer(c: Complaint, d: AdminDriverDetail, now: Instant = Instant.now()): Answer {
        val f = mutableListOf<Finding>()
        val r = d.row
        fun flagOff(key: String) = d.flags[key] == false
        val heartbeatAge = d.heartbeatAt?.let { Duration.between(it, now).toMinutes() }

        // Shared facts every complaint starts from: account, plan, the app's connection.
        fun account() {
            when (r.status) {
                "banned" -> f += Finding(Level.PROBLEM, t("الحساب محظور، فلا يعمل سبّاق عنده.", "The account is blocked, so Sabbaq does not work for them."),
                    t("حسابك موقوف؛ تواصل مع الإدارة.", "Your account is suspended; contact the administration."))
                "pending" -> f += Finding(Level.PROBLEM, t("الحساب معلّق ولم يُفعَّل.", "The account is pending and not activated."),
                    t("فعّل التجربة أو أرسل طلب الاشتراك من صفحة «حسابي».", "Start the trial or send the subscription request from «My account»."))
            }
            when (r.plan) {
                PlanState.EXPIRED -> f += Finding(Level.PROBLEM, t("انتهى اشتراكه في ${fmtDate(r.planUntil)}، فالمحرك متوقف.", "Their access ended on ${fmtDate(r.planUntil)}, so the engine is stopped."),
                    t("جدّد اشتراكك من «حسابي» ← «تجديد الاشتراك»، ويعود سبّاق فور التفعيل.", "Renew from «My account» → «Renew», and Sabbaq resumes as soon as it is activated."))
                PlanState.NONE -> f += Finding(Level.PROBLEM, t("لا تجربة ولا اشتراك على حسابه.", "No trial and no subscription on the account."),
                    t("ابدأ التجربة المجانية من «حسابي» أو اشترك.", "Start the free trial from «My account» or subscribe."))
                else -> r.planUntil?.let { Duration.between(now, it).toDays() }?.takeIf { it in 0..3 }?.let {
                    f += Finding(Level.NOTE, t("اشتراكه ينتهي خلال $it يوم.", "Their access ends in $it days."))
                }
            }
        }

        fun connection() {
            when (r.live) {
                LiveState.NEVER -> f += Finding(Level.PROBLEM, t("لم يتصل سبّاق بالخادم من جواله أبدًا بعد الدخول.", "Sabbaq never reported from their phone after sign-in."),
                    t("افتح سبّاق وسجّل الدخول مع اتصال بالإنترنت، واتركه دقيقتين.", "Open Sabbaq signed in, with internet, for two minutes."))
                LiveState.OFFLINE -> f += Finding(Level.PROBLEM, t("سبّاق لا يعمل على جواله الآن: آخر نبضة قبل ${ago(heartbeatAge)}.", "Sabbaq is not running on their phone now: last heartbeat ${ago(heartbeatAge)} ago."),
                    t("افتح سبّاق واضغط «ابدأ». إن كان يتوقف وحده فاتبع خطوات البطارية في «جاهزية الجهاز».", "Open Sabbaq and press «Start». If it stops by itself, follow the battery steps in «Device readiness»."))
                LiveState.ONLINE -> f += Finding(Level.PROBLEM, t("سبّاق مفتوح لكن المتابعة مطفأة.", "Sabbaq is open but monitoring is off."),
                    t("اضغط «ابدأ» في «حالة العمل».", "Press «Start» on the work page."))
                LiveState.MONITORING -> f += Finding(Level.OK, t("سبّاق يراقب الآن (آخر نبضة قبل ${ago(heartbeatAge)}).", "Sabbaq is monitoring now (last heartbeat ${ago(heartbeatAge)} ago)."))
            }
            AdminConsole.issueLabel(r.issue)?.let { f += Finding(Level.PROBLEM, t("الجوال يبلّغ: $it.", "The phone reports: $it."), issueTell(r.issue)) }
            if (flagOff("a11y")) f += Finding(Level.PROBLEM, t("إذن إمكانية الوصول لسبّاق مطفأ: لا يرى سبّاق الطلبات.", "Sabbaq's accessibility permission is off: Sabbaq cannot see offers."),
                t("الإعدادات ← إمكانية الوصول ← التطبيقات المثبتة ← سبّاق ← تشغيل.", "Settings → Accessibility → Installed apps → Sabbaq → On."))
            else if (flagOff("svc")) f += Finding(Level.PROBLEM, t("الإذن مفعّل لكن أندرويد أوقف خدمة سبّاق.", "The permission is on but Android stopped Sabbaq's service."),
                t("أطفئ إذن إمكانية الوصول لسبّاق وشغّله مرة أخرى، أو أعد تشغيل الجوال.", "Turn Sabbaq's accessibility permission off and on, or restart the phone."))
            if (flagOff("lic")) f += Finding(Level.PROBLEM, t("الجوال يرى الاشتراك غير صالح.", "The phone sees the subscription as not valid."),
                t("افتح سبّاق مع الإنترنت ليتحقق من اشتراكك، أو سجّل الدخول من جديد.", "Open Sabbaq online so it checks your subscription, or sign in again."))
            if (flagOff("net")) f += Finding(Level.PROBLEM, t("الجوال بلا إنترنت عند آخر نبضة.", "The phone had no internet at the last heartbeat."))
            if (flagOff("tgt")) f += Finding(Level.PROBLEM, t("تطبيق الرحلات المختار غير موجود على الجوال.", "The chosen ride app is not on the phone."),
                t("اختر تطبيق الرحلات الصحيح في الإعدادات، وتأكد أنه مثبت في نفس ملف المستخدم.", "Choose the right ride app in settings and make sure it is installed in the same user profile."))
        }

        fun battery() {
            if (flagOff("bat") || d.device["bat"] == "0") f += Finding(Level.PROBLEM, t("قيود البطارية مفعّلة: أندرويد يوقف سبّاق في الخلفية.", "Battery restrictions are on: Android stops Sabbaq in the background."),
                t("الإعدادات ← التطبيقات ← سبّاق ← البطارية ← «غير مقيّد».", "Settings → Apps → Sabbaq → Battery → «Unrestricted»."))
            if (d.device["hib"] == "1") f += Finding(Level.PROBLEM, t("«إيقاف نشاط التطبيق إذا لم يُستخدم» مفعّل لسبّاق.", "«Pause app activity if unused» is on for Sabbaq."),
                t("الإعدادات ← التطبيقات ← سبّاق ← أطفئ «إيقاف نشاط التطبيق».", "Settings → Apps → Sabbaq → turn off «Pause app activity»."))
            AdminConsole.deviceLine(d.device)?.let { f += Finding(Level.OK, t("الجوال: $it", "Phone: $it")) }
        }

        fun conditions(acceptingMore: Boolean) {
            if (d.conditions.isEmpty()) {
                f += Finding(Level.NOTE, t("نسخته لا ترسل شروطه، فلا أعرفها.", "Their version does not send their conditions."))
                return
            }
            val on = { k: String -> d.conditions[k] == "1" }
            val unknown = listOf("iu", "eu", "zu", "zxu").filter(on)
            if (acceptingMore && unknown.isNotEmpty()) f += Finding(Level.PROBLEM,
                t("فعّل «ارفض إذا لم تُعرف الوجهة» (${unknown.size} مفتاح)، وجيني يخفي الوجهة كثيرًا فتُرفض طلبات كثيرة.",
                    "They turned on «reject when the destination is unknown» (${unknown.size} switches), and Jeeny often hides it, so many offers are rejected."),
                t("في شروطك أطفئ «ارفض إذا لم تُعرف الوجهة».", "In your conditions, turn off «reject when the destination is unknown»."))
            if (acceptingMore && d.conditions["nd"] == "0") f += Finding(Level.PROBLEM, t("أطفأ «قنص الطلبات بدون وجهة»، فكل طلب بلا وجهة يُرفض.", "They turned off «accept offers without a destination», so every offer without one is rejected."),
                t("شغّل «قنص الطلبات بدون وجهة» في شروط القيادة.", "Turn on «accept offers without a destination» in the driving conditions."))
            val active = listOf("pr", "tm", "inc", "exc", "zi", "ze", "sd", "pay").count(on)
            if (!acceptingMore && active == 0) f += Finding(Level.PROBLEM, t("لا شرط مفعّل عنده، فيقبل سبّاق كل طلب.", "No condition is on, so Sabbaq accepts every offer."),
                t("ضع حدًا للأجرة أو وقت الوصول أو مناطق تتجنبها في «طلبات تناسبك».", "Set a fare or pickup-time limit, or zones to avoid, in «Offers that suit you»."))
            if (!acceptingMore && d.conditions["or"] == "1") f += Finding(Level.NOTE, t("شروطه مربوطة بـ«أو»: يكفي شرط واحد ليقبل.", "Their conditions combine with OR: one is enough to accept."),
                t("اجعل الربط «و» إن أردت أن تتحقق كل الشروط.", "Set the combination to AND if all conditions must hold."))
        }

        fun activity() {
            if (d.dayOffers == 0L && r.live == LiveState.MONITORING) f += Finding(Level.PROBLEM, t("لم يرَ سبّاق أي طلب خلال 24 ساعة رغم أنه يراقب.", "Sabbaq saw no offer in 24 hours although it is monitoring."),
                t("تأكد أنك متصل في تطبيق الرحلات وتصلك طلبات فيه، وأن تطبيق الرحلات المختار في سبّاق هو نفسه.", "Make sure you are online in the ride app and get offers there, and that Sabbaq's chosen ride app is the same."))
            if (d.dayOffers > 0) f += Finding(Level.OK, t("آخر 24 ساعة: رأى ${d.dayOffers} طلبًا، طابق ${d.dayMatched}، رُفض ${d.dayRejected}، نقر ${d.dayTaps}، تأكد ${d.dayConfirmed}.",
                "Last 24 hours: ${d.dayOffers} seen, ${d.dayMatched} matched, ${d.dayRejected} rejected, ${d.dayTaps} taps, ${d.dayConfirmed} confirmed."))
            if (d.weekMatched > 0 && d.weekTaps == 0L) f += Finding(Level.PROBLEM, t("طابقت طلبات شروطه هذا الأسبوع ولم يُنقر أي منها: شيء يمنع النقر.", "Offers matched this week but none was tapped: something blocks tapping."),
                t("أرسل «تشخيص الشكوى» للمطوّر.", "Send the complaint diagnosis to the developer."))
            if (d.weekTaps >= 5 && d.weekConfirmed * 2 < d.weekTaps) {
                f += Finding(Level.PROBLEM,
                    t("نقر سبّاق ${d.weekTaps} مرة هذا الأسبوع وتأكد ${d.weekConfirmed} فقط: أغلب النقرات لم تقبل الطلب أو سبقه سائق آخر.",
                        "Sabbaq tapped ${d.weekTaps} times this week and only ${d.weekConfirmed} were confirmed: most taps did not take the offer, or another driver was faster."),
                    t("فعّل «التيربو» إن لم يكن مفعّلًا، وأغلق التطبيقات التي تظهر فوق الشاشة.", "Turn on «Turbo» if it is off, and close apps that draw over the screen."))
                // A new ride-app version that moved its button breaks every driver on it (Jeeny 24.1.0, 2026-11-08): it is fixed
                // remotely, not by the driver.
                d.rideAppVersion?.let { v ->
                    f += Finding(Level.NOTE, t("تطبيق الرحلات عنده بالنسخة $v. إن كانت النسخة نفسها تهبط عند سائقين آخرين فالخلل في قراءتها: «الإحصائيات» ← «إصلاح المحرك الذاتي» يُظهر طلب الإصلاح، وClaude Code يصلحه عن بعد بلا تحديث.",
                        "Their ride app is version $v. If the same version drops for other drivers, reading it is broken: «Statistics» → «The engine's self-repair» shows the repair request, and Claude Code fixes it remotely with no update."))
                }
            }
            val top = d.rejectReasonsDay.firstOrNull() ?: d.rejectReasons.firstOrNull()
            if (top != null && d.dayRejected > 0 && d.dayMatched == 0L) f += Finding(Level.PROBLEM,
                t("كل الطلبات اليوم رُفضت، وأكثر سبب: ${AdminConsole.reasonLabel(top.code)} (${top.count}).", "Every offer today was rejected; top reason: ${AdminConsole.reasonLabel(top.code)} (${top.count})."),
                t("راجع شروطك في «طلبات تناسبك»؛ سبّاق يرفض ما يخالفها.", "Review your conditions in «Offers that suit you»; Sabbaq rejects what breaks them."))
            if (d.rejectInsight.isNotEmpty()) RejectionExplain.of(d.rejectInsight).let { f += Finding(Level.NOTE, it.title + ". " + it.advice) }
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
                    t("افتح سبّاق مع الإنترنت؛ يتحقق من اشتراكك خلال دقيقة.", "Open Sabbaq online; it checks your subscription within a minute."))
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
                    t("الإعدادات ← التطبيقات ← سبّاق ← الإشعارات ← تشغيل.", "Settings → Apps → Sabbaq → Notifications → On."))
                f += Finding(Level.OK, t("أُرسل له ${d.notifications30d} إشعار خلال 30 يومًا.", "${d.notifications30d} notifications were sent to them in 30 days."))
                battery()
            }
            Complaint.UPDATE -> {
                f += Finding(Level.OK, t("نسخته: ${r.versionName ?: "غير معروفة"}.", "Their version: ${r.versionName ?: "unknown"}."))
                if (r.issue == "update_required") f += Finding(Level.PROBLEM, t("نسخته أقدم من الحد الأدنى، فتوقف النقر.", "Their version is below the minimum, so tapping stopped."),
                    t("افتح إشعار «تحديث سبّاق متاح» أو حمّل النسخة من رابط التحميل.", "Open the «Sabbaq update available» notification or download it from the download link."))
                f += Finding(Level.NOTE, t("إن فشل التثبيت: يسمح لسبّاق بـ«تثبيت تطبيقات غير معروفة» من إعدادات الجوال.", "If installing fails: allow Sabbaq to «install unknown apps» in phone settings."))
            }
        }
        val problems = f.filter { it.level == Level.PROBLEM }
        val summary = when {
            problems.isEmpty() -> t("لم أجد في بيانات جواله سببًا لهذه الشكوى. اطلب منه صورة الشاشة وقت المشكلة ومعرّف الدعم، ثم افتح «تشخيص الشكوى».",
                "Nothing in their phone's data explains this complaint. Ask for a screenshot at the time and their support ID, then open «Diagnose complaint».")
            problems.size == 1 -> t("السبب الأرجح: ${problems.first().text}", "Most likely cause: ${problems.first().text}")
            else -> t("وجدت ${problems.size} أسباب؛ ابدأ بالأول.", "Found ${problems.size} causes; start with the first.")
        }
        return Answer(summary, f.sortedBy { it.level.ordinal })
    }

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

    private fun ago(minutes: Long?): String = when {
        minutes == null -> t("غير معروف", "unknown")
        minutes < 60 -> t("$minutes دقيقة", "$minutes min")
        minutes < 48 * 60 -> t("${minutes / 60} ساعة", "${minutes / 60} h")
        else -> t("${minutes / 1440} يوم", "${minutes / 1440} days")
    }

    private fun fmtDate(at: Instant?): String = at?.toString()?.take(10) ?: t("غير محدد", "not set")
}
