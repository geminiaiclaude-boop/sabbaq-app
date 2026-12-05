package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** What support does about a verdict: guide the driver, ship a fix, or nothing. */
/**
 * What fixes the cause: guiding the driver, a remote engine repair (a screen profile or the engine package, published
 * in shadow; AGENTS.md rule 11, handbook 10د: a ride-app screen the engine cannot read is never an app update), an app
 * update (a crash, a build fault), or nothing.
 */
enum class AdminAction { USER, REMOTE, UPDATE, NONE }

data class AdminFunnelRow(val stage: String, val reason: String?, val count: Long, val devices: Int?, val detail: String?)

data class AdminEvent(
    val stage: String,
    val reason: String?,
    val detail: String?,
    val at: Instant?,
    val atRaw: String,
    val count: Int,
    val appVersion: String?,
    val targetVersion: String?,
    val latencyMs: Long?,
    /** jeeny, bolt or petra: the ride app the event is about (offer_telemetry_events.provider). */
    val provider: String? = null,
)

/**
 * The «تشخيص الشكوى» verdict for one driver, the same rules and wording as the server's diagnosis: the
 * earliest place where offers stop, and whether support can fix it by guiding the driver or it
 * needs a release. Events arrive newest first, as admin_offer_telemetry returns them.
 */
object AdminDiagnostics {
    private val HEALTH_AR = mapOf(
        "a11y_disabled" to ("خدمة إمكانية الوصول لسبّاق غير مفعّلة في إعدادات الهاتف" to "وجّهه: الإعدادات ← إمكانية الوصول ← التطبيقات المثبتة ← سبّاق ← تفعيل. في أندرويد 13+ قد يلزم أولًا «السماح بالإعدادات المقيدة» من معلومات التطبيق."),
        "a11y_not_connected" to ("الخدمة مفعّلة لكن النظام أوقفها" to "وجّهه: أطفئ خدمة سبّاق في إمكانية الوصول وأعد تشغيلها، ثم استثنِ سبّاق من تحسين البطارية وفعّل التشغيل التلقائي إن وُجد في الهاتف."),
        "target_not_installed" to ("تطبيق {app} للسائقين غير مثبت على الجهاز" to "اطلب منه تثبيت تطبيق {app} للسائقين وتسجيل الدخول فيه."),
        "target_other_profile" to ("تطبيق {app} مثبت في ملف آخر (نسخة مزدوجة أو ملف عمل أو مجلد آمن) لا يستطيع سبّاق قراءته" to "وجّهه: ثبّت {app} في المساحة الأساسية للجوال وسجّل الدخول منه، واترك النسخة المزدوجة."),
        "target_unknown_package" to ("{app} مثبت بحزمة لا يعرفها ملف التطبيقات" to "أضف الحزمة الظاهرة في حدث PACKAGE_SEEN إلى ملف {app} في قسم «ملفات التطبيقات»؛ يصل للسائقين دون إصدار جديد."),
        "signed_out" to ("المستخدم غير مسجل الدخول في سبّاق" to "اطلب منه فتح سبّاق وتسجيل الدخول."),
        "license_invalid" to ("الاشتراك غير صالح على هذا الجهاز" to "تحقق من اشتراكه في قسم السائقين، ثم اطلب منه فتح سبّاق لتحديث الحالة."),
        "disclosure_required" to ("لم يوافق على إفصاح إمكانية الوصول" to "اطلب منه فتح سبّاق والموافقة على الإفصاح ثم تشغيل المتابعة."),
        "monitoring_off" to ("المتابعة متوقفة في سبّاق" to "اطلب منه الضغط على «تشغيل المتابعة» في لوحة التحكم."),
        "background_restricted" to ("النظام يقيّد عمل سبّاق في الخلفية" to "وجّهه: معلومات التطبيق ← البطارية ← «غير مقيد»."),
        "battery_optimized" to ("تحسين البطارية مفعّل لسبّاق وقد يوقفه النظام" to "وجّهه: معلومات التطبيق ← البطارية ← «غير مقيد/بدون تحسين»."),
        "power_save" to ("وضع توفير الطاقة مفعّل وقد يبطئ الرصد" to "اطلب منه إيقاف توفير الطاقة أثناء العمل."),
        "notifications_off" to ("إشعارات سبّاق متوقفة" to "وجّهه لتفعيل إشعارات سبّاق حتى يبقى يعمل في الخلفية."),
        "offline" to ("الجهاز بلا إنترنت" to "اطلب منه التأكد من الاتصال بالإنترنت."),
    )

    private val KEEPER_AR = mapOf(
        "keeper_restore_timeout" to ("توقفت المتابعة بعد إعادة تشغيل الهاتف لعدم توفر الإنترنت لمدة طويلة" to "اطلب منه فتح سبّاق مرة واحدة مع اتصال بالإنترنت؛ تُستأنف المتابعة تلقائيًا."),
        "keeper_waiting_network" to ("المتابعة متوقفة مؤقتًا بانتظار الإنترنت لتجديد الاشتراك" to "تُستأنف تلقائيًا عند عودة الاتصال؛ اطلب منه التأكد من بيانات الجوال."),
        "keeper_restore_refused" to ("انتهت جلسة الدخول المحفوظة (خروج من جهاز آخر أو حذف الحساب)" to "اطلب منه تسجيل الدخول من جديد ثم تشغيل المتابعة."),
        "keeper_license_lost" to ("توقفت المتابعة لأن الاشتراك لم يعد صالحًا" to "تحقق من اشتراكه في قسم السائقين وجدده إن لزم."),
        "keeper_notifications_denied" to ("توقفت المتابعة لأن إذن الإشعارات مسحوب" to "وجّهه لتفعيل إشعارات سبّاق ثم تشغيل المتابعة."),
        "keeper_disclosure_withdrawn" to ("سحب موافقة إفصاح إمكانية الوصول" to "اطلب منه الموافقة على الإفصاح ثم تشغيل المتابعة."),
        "a11y_off" to ("أُطفئت خدمة إمكانية الوصول والسائق يريد سبّاق شغّالًا؛ لا يُقرأ أي طلب حتى تعود" to "إن تكرر: ارفع قيود البطارية وأكمل «جاهزية الجهاز»؛ التفاصيل sys=1 أطفأها النظام، sys=0 قتل التطبيق."),
        "a11y_back" to ("عادت خدمة إمكانية الوصول (m = الدقائق التي بقيت فيها مطفأة)" to "لا شيء إن كانت المدة قصيرة."),
        "a11y_lost_alert" to ("ظهر للسائق تنبيه «توقّف القنص» بصوته" to "إن لم يعِد التفعيل فراسله."),
        "a11y_deaf" to ("خدمة الوصول متصلة لكنها لا تستقبل أحداث تطبيق الرحلات وشاشته تتغير (heal: أُعيد تسجيلها، alert: لم تعد فأُبلغ السائق)" to "إن تكرر alert: اطلب منه إطفاء سبّاق في إمكانية الوصول ثم تشغيله، ورفع قيود البطارية."),
        "a11y_deaf_back" to ("عادت أحداث تطبيق الرحلات بعد تنبيه السائق" to "لا شيء."),
        "a11y_lost_alert_blocked" to ("تنبيه «توقّف القنص» لم يظهر: إشعارات سبّاق مطفأة" to "اطلب منه تشغيل إشعارات سبّاق."),
        "a11y_root_restored" to ("أعاد سبّاق تشغيل إمكانية الوصول وحده بصلاحية root" to "لا شيء."),
        "a11y_root_restore_failed" to ("لم يستطع سبّاق إعادة إمكانية الوصول بصلاحية root" to "تأكد أن صلاحية root ما زالت ممنوحة لسبّاق."),
        "keeper_gap" to ("كانت المتابعة مطلوبة وسبّاق متوقف كليًا (m = الدقائق، via = ما أعاده)" to "إن تكرر: أكمل معه السماح بالتشغيل التلقائي ورفع قيود البطارية، أو قفل سبّاق في التطبيقات الأخيرة."),
        "kill_nudge" to ("أوقف أندرويد سبّاق في الخلفية فأُرسل له تنبيه لإكمال إعدادات جواله" to "تابع معه إكمال «جاهزية الجهاز» أو قفل سبّاق في التطبيقات الأخيرة."),
        "watchdog_start_refused" to ("المتابعة مطلوبة ومتوقفة، ورفض أندرويد إعادتها من الخلفية" to "اطلب منه فتح سبّاق مرة ورفع قيود البطارية عنه من «جاهزية الجهاز»؛ يصله تنبيه بذلك مرة في اليوم."),
        "boot_start_refused" to ("لم يبدأ سبّاق بعد إعادة تشغيل الجوال ووصله تنبيه «اضغط لتشغيل»" to "اطلب منه الضغط على التنبيه أو فتح سبّاق؛ ورفع قيود البطارية يمنع تكراره."),
        "keeper_restart_refused_kept" to ("رفض أندرويد طلب تشغيل ثانيًا والمتابعة تعمل فبقيت تعمل" to "لا شيء."),
        "destroyed_replaced" to ("أُغلقت نسخة قديمة من خدمة الوصول بعد اتصال الجديدة" to "لا شيء."),
        "a11y_switched_off" to ("أُطفئت خدمة الوصول في إعدادات الجوال والمتابعة مطلوبة" to "يعيد تفعيلها من إمكانية الوصول؛ إن تكرر فراجع معه «جاهزية الجهاز»."),
        "a11y_unbound" to ("خدمة الوصول مفعّلة لكن أندرويد فصلها ولم يعد ربطها" to "يطفئها ويشغّلها من إمكانية الوصول؛ إن تكرر فقيود البطارية في «جاهزية الجهاز»."),
        "kill_nudge_blocked" to ("أوقف أندرويد سبّاق في الخلفية ولم يصله التنبيه لأن إشعارات سبّاق مطفأة" to "اطلب منه تفعيل إشعارات سبّاق ثم إكمال «جاهزية الجهاز»."),
    )

    private val REJECTION_AR = mapOf(
        "failed_price" to ("الأجرة خارج حدود السعر التي وضعها" to "القراءة سليمة والرفض من شرطه؛ راجع معه حد السعر إن أراد طلبات أكثر."),
        "failed_time" to ("وقت الوصول أطول من الحد الذي وضعه" to "القراءة سليمة والرفض من شرطه؛ راجع معه حد الوقت إن أراد طلبات أكثر."),
        "avoid_band_price" to ("الأجرة في نطاق اختار تجنّبه من سجل القرارات" to "يحذفه من «نطاقات التجنّب» في الشروط إن لم يعد يريده."),
        "avoid_band_time" to ("وقت الوصول في نطاق اختار تجنّبه من سجل القرارات" to "يحذفه من «نطاقات التجنّب» في الشروط إن لم يعد يريده."),
        "failed_pickup_km" to ("الراكب أبعد من أقصى مسافة وضعها" to "القراءة سليمة والرفض من شرطه؛ راجع معه أقصى مسافة إن أراد طلبات أكثر."),
        "failed_price_time" to ("الأجرة ووقت الوصول خارج شروطه معًا" to "القراءة سليمة والرفض من شرطيه؛ راجع معه حدي السعر والوقت إن أراد طلبات أكثر."),
        "dest_exclude_zone_unknown_reject" to ("الوجهة غير معروفة وهو يرفض ما لا تُعرف وجهته" to "اطلب منه إيقاف رفض الوجهة غير المعروفة في المناطق المستثناة إن أراد هذه الطلبات."),
        "no_filters" to ("لم يحدد المستخدم أي شرط، والقبول دون شروط غير مفعّل" to "اطلب منه اختيار شروط من «الشروط» أو تفعيل «قبول الطلبات دون شروط»."),
        "destination_missing" to ("لم يقرأ سبّاق وجهة الطلب والمستخدم يشترطها" to "الوجهة مكتوبة في بطاقة العرض؛ سبّاق لم يقرأها قبل القرار، وهذا يُعالَج في القراءة (انتظار الوجهة أو ملف شاشة عن بعد)."),
        "fare_too_low" to ("أجرة الطلبات أقل من الحد الأدنى الذي حدده" to "راجع معه الحد الأدنى للأجرة."),
        "fare_missing" to ("الأجرة لا تُقرأ من الطلب وشرط الأجرة مفعّل" to "سبب تقني في قراءة الأجرة؛ يُصلح عن بعد بملف شاشة، ومؤقتًا يمكنه تعطيل شرط الأجرة."),
        // Fare reasons travel as price_*: "fare" is refused in telemetry reason codes.
        "price_too_low" to ("أجرة الطلبات أقل من الحد الأدنى الذي حدده" to "راجع معه الحد الأدنى للأجرة."),
        "price_too_high" to ("أجرة الطلبات أعلى من الحد الأعلى الذي حدده" to "راجع معه الحد الأعلى للأجرة."),
        "price_missing" to ("الأجرة لا تُقرأ من الطلب وشرط الأجرة مفعّل" to "سبب تقني في قراءة الأجرة؛ يُصلح عن بعد بملف شاشة، ومؤقتًا يمكنه تعطيل شرط الأجرة."),
        "trip_km_missing" to ("نسخة سبّاق قديمة ترفض الطلب لأنها لم تقرأ مسافة الرحلة" to "التحديث يُصلحه: النسخة الحالية بلا شرط مسافة رحلة."),
        "pickup_too_far" to ("مسافة الوصول للراكب أبعد من حده" to "راجع معه أقصى مسافة للوصول."),
        "pickup_too_long" to ("وقت الوصول للراكب أطول من حده" to "راجع معه أقصى وقت للوصول."),
        "per_km_too_low" to ("العائد لكل كم أقل من حده" to "راجع معه حد العائد لكل كم."),
        "outside_schedule" to ("الطلبات تصل خارج أوقات العمل التي حددها" to "راجع معه جدول أوقات العمل."),
        "trip_unknown" to ("نسخة سبّاق قديمة ترفض الطلب لأنها لم تقرأ مسافة الرحلة" to "التحديث يُصلحه: النسخة الحالية بلا شرط مسافة رحلة."),
    )

    private val STAGES_AR = mapOf(
        "EVENT_RECEIVED" to "حدث وارد", "PACKAGE_SEEN" to "تطبيق مدعوم", "GATE_BLOCKED" to "موقوف", "ROOT_UNAVAILABLE" to "نافذة غير مقروءة",
        "TREE_REJECTED" to "شاشة مرفوضة", "STALE" to "إطار مكرر", "SIGNAL_MISS" to "لا طلب", "SIGNAL_FOUND" to "إشارة طلب",
        "FRAME_INCOMPLETE" to "إطار ناقص", "OFFER_NOT_PARSED" to "تعذر الاستخراج", "OFFER_DETECTED" to "طلب مكتشف",
        "REJECTED" to "مرفوض بالشروط", "DECISION_ACCEPTED" to "مطابق للشروط", "ACCEPT_NODE" to "زر القبول", "CLICK_RESULT" to "الضغط",
        "CONFIRMATION_CONFIRMED" to "قبول مؤكد", "CONFIRMATION_TIMEOUT" to "قبول غير مؤكد", "SERVICE_CONNECTED" to "الخدمة متصلة",
        "SERVICE_INTERRUPTED" to "الخدمة مقاطَعة", "SERVICE_DESTROYED" to "الخدمة أُوقفت", "HEARTBEAT" to "نبضة",
        "UPLOAD_REJECTED" to "رفض الإرسال", "QUEUE_DROPPED" to "أحداث محذوفة", "PAUSED" to "إيقاف مؤقت", "APP_CRASH" to "انهيار التطبيق",
        "PROCESS_EXIT" to "إنهاء من أندرويد", "DEVICE_INFO" to "معلومات الجهاز", "ACCEPT_LEARNED" to "بصمة قبول", "UPDATE_STATE" to "التحديث",
    )

    private val HEALTH_EN = mapOf(
        "a11y_disabled" to ("Sabbaq's accessibility service is not enabled in the phone settings" to "Guide them: Settings -> Accessibility -> Installed apps -> Sabbaq -> enable. On Android 13+ you may first need \"Allow restricted settings\" from the app info."),
        "a11y_not_connected" to ("The service is enabled but the system stopped it" to "Guide them: turn Sabbaq's accessibility service off and on, then exclude Sabbaq from battery optimization and enable auto-start if the phone has it."),
        "target_not_installed" to ("The {app} driver app is not installed on the device" to "Ask them to install the {app} driver app and sign in to it."),
        "target_other_profile" to ("{app} is installed in another profile (clone, work profile or secure folder) that Sabbaq cannot read" to "Guide them: install {app} in the phone's main space and sign in there, and leave the clone."),
        "target_unknown_package" to ("{app} is installed with a package the app profiles do not know" to "Add the package shown in the PACKAGE_SEEN event to the {app} profile under \"App profiles\"; it reaches drivers without a new release."),
        "signed_out" to ("The user is not signed in to Sabbaq" to "Ask them to open Sabbaq and sign in."),
        "license_invalid" to ("The subscription is not valid on this device" to "Check their subscription in the drivers section, then ask them to open Sabbaq to refresh the status."),
        "disclosure_required" to ("They did not accept the accessibility disclosure" to "Ask them to open Sabbaq, accept the disclosure, then start monitoring."),
        "monitoring_off" to ("Monitoring is stopped in Sabbaq" to "Ask them to press \"Start monitoring\" on the dashboard."),
        "background_restricted" to ("The system restricts Sabbaq from running in the background" to "Guide them: App info -> Battery -> \"Unrestricted\"."),
        "battery_optimized" to ("Battery optimization is on for Sabbaq and the system may stop it" to "Guide them: App info -> Battery -> \"Unrestricted / no optimization\"."),
        "power_save" to ("Power-saving mode is on and may slow detection" to "Ask them to turn off power saving while working."),
        "notifications_off" to ("Sabbaq's notifications are off" to "Guide them to enable Sabbaq's notifications so it keeps running in the background."),
        "offline" to ("The device has no internet" to "Ask them to make sure they are connected to the internet."),
    )

    private val KEEPER_EN = mapOf(
        "keeper_restore_timeout" to ("Monitoring stopped after a phone restart because the internet was unavailable for a long time" to "Ask them to open Sabbaq once with an internet connection; monitoring resumes automatically."),
        "keeper_waiting_network" to ("Monitoring is paused waiting for the internet to renew the subscription" to "It resumes automatically when the connection returns; ask them to check their mobile data."),
        "keeper_restore_refused" to ("The saved sign-in session ended (signed out from another device or the account was deleted)" to "Ask them to sign in again, then start monitoring."),
        "keeper_license_lost" to ("Monitoring stopped because the subscription is no longer valid" to "Check their subscription in the drivers section and renew it if needed."),
        "keeper_notifications_denied" to ("Monitoring stopped because the notifications permission was revoked" to "Guide them to enable Sabbaq's notifications, then start monitoring."),
        "keeper_disclosure_withdrawn" to ("They withdrew the accessibility disclosure consent" to "Ask them to accept the disclosure, then start monitoring."),
        "a11y_off" to ("The accessibility service went off while the driver wants Sabbaq on; no offer is read until it is back" to "If it repeats: lift the battery limits and finish «Device readiness»; sys=1 the system switched it off, sys=0 the app was killed."),
        "a11y_back" to ("The accessibility service came back (m = minutes it was off)" to "Nothing if short."),
        "a11y_lost_alert" to ("The driver was shown the «Sniping stopped» alert with its tone" to "Message them if they do not switch it back on."),
        "a11y_deaf" to ("The accessibility service is connected but gets no ride-app events while that app's screen changes (heal: re-registered, alert: still deaf, the driver was told)" to "If alert repeats: ask them to turn Sabbaq off and on in Accessibility and lift the battery limits."),
        "a11y_deaf_back" to ("Ride-app events came back after the driver was told" to "Nothing."),
        "a11y_lost_alert_blocked" to ("The «Sniping stopped» alert could not show: Sabbaq's notifications are off" to "Ask them to turn Sabbaq's notifications on."),
        "a11y_root_restored" to ("Sabbaq switched accessibility back on by itself with root" to "Nothing."),
        "a11y_root_restore_failed" to ("Sabbaq could not switch accessibility back on with root" to "Check that root is still granted to Sabbaq."),
        "keeper_gap" to ("Monitoring was wanted but Sabbaq was not running at all (m = minutes, via = what brought it back)" to "If it repeats: allow autostart and lift the battery limits with them, or lock Sabbaq in recent apps."),
        "kill_nudge" to ("Android stopped Sabbaq in the background and they were told to finish the phone settings" to "Help them finish «Device readiness» or lock Sabbaq in recent apps."),
        "watchdog_start_refused" to ("Monitoring is wanted and stopped, and Android refused to restart it from the background" to "Ask them to open Sabbaq once and lift its battery limits in «Device readiness»; they get a notice about it once a day."),
        "boot_start_refused" to ("Sabbaq did not start after the phone restarted and they got a «Tap to start» notice" to "Ask them to tap the notice or open Sabbaq; lifting the battery limits stops it repeating."),
        "keeper_restart_refused_kept" to ("Android refused a second start while monitoring ran, so it kept running" to "Nothing."),
        "destroyed_replaced" to ("An old copy of the accessibility service ended after the new one connected" to "Nothing."),
        "a11y_switched_off" to ("The accessibility service was switched off in the phone's settings while monitoring was wanted" to "Switch it on again in Accessibility; if it repeats, go through «Device readiness» with them."),
        "a11y_unbound" to ("The accessibility service is on but Android unbound it and did not bind it again" to "Switch it off and on in Accessibility; if it repeats, the battery limits in «Device readiness»."),
        "kill_nudge_blocked" to ("Android stopped Sabbaq in the background and the notice never reached them: Sabbaq's notifications are off" to "Ask them to turn Sabbaq's notifications on, then finish «Device readiness»."),
    )

    private val REJECTION_EN = mapOf(
        "failed_price" to ("The fare is outside the price limits they set" to "The reading is sound and their condition refused it; review the price limit with them if they want more orders."),
        "failed_time" to ("The pickup time is above the limit they set" to "The reading is sound and their condition refused it; review the time limit with them if they want more orders."),
        "avoid_band_price" to ("The fare is in a range they chose to avoid from the decision log" to "They remove it under «Avoid ranges» in the conditions if they no longer want it."),
        "avoid_band_time" to ("The pickup time is in a range they chose to avoid from the decision log" to "They remove it under «Avoid ranges» in the conditions if they no longer want it."),
        "failed_pickup_km" to ("The rider is farther than the distance limit they set" to "The reading is sound and their condition refused it; review the distance limit with them if they want more orders."),
        "failed_price_time" to ("Both the fare and the pickup time are outside their conditions" to "The reading is sound and their conditions refused it; review both limits with them if they want more orders."),
        "dest_exclude_zone_unknown_reject" to ("The destination is unknown and they refuse unknown destinations" to "Ask them to turn off refusing unknown destinations for excluded zones if they want these orders."),
        "no_filters" to ("The user set no condition, and accept-without-conditions is off" to "Ask them to choose conditions in \"Conditions\" or enable \"Accept orders without conditions\"."),
        "destination_missing" to ("Sabbaq did not read the order's destination and the user requires it" to "The destination is written on the offer card; Sabbaq did not read it before deciding, which is fixed in reading (the destination wait or a remote screen profile)."),
        "fare_too_low" to ("Order fares are below the minimum they set" to "Review the minimum fare with them."),
        "fare_missing" to ("The fare is not read from the order and the fare condition is on" to "A technical cause in reading the fare; fixed remotely by a screen profile, and meanwhile they can disable the fare condition."),
        "price_too_low" to ("Order fares are below the minimum they set" to "Review the minimum fare with them."),
        "price_too_high" to ("Order fares are above the maximum they set" to "Review the maximum fare with them."),
        "price_missing" to ("The fare is not read from the order and the fare condition is on" to "A technical cause in reading the fare; fixed remotely by a screen profile, and meanwhile they can disable the fare condition."),
        "trip_km_missing" to ("An old Sabbaq build refuses the order because it did not read the trip distance" to "Updating fixes it: the current build has no trip-distance condition."),
        "pickup_too_far" to ("The pickup distance to the rider is farther than their limit" to "Review the maximum pickup distance with them."),
        "pickup_too_long" to ("The pickup time to the rider is longer than their limit" to "Review the maximum pickup time with them."),
        "per_km_too_low" to ("The return per km is below their limit" to "Review the return-per-km limit with them."),
        "outside_schedule" to ("Orders arrive outside the working hours they set" to "Review the working-hours schedule with them."),
        "trip_unknown" to ("An old Sabbaq build refuses the order because it did not read the trip distance" to "Updating fixes it: the current build has no trip-distance condition."),
    )

    private val STAGES_EN = mapOf(
        "EVENT_RECEIVED" to "Incoming event", "PACKAGE_SEEN" to "Supported app", "GATE_BLOCKED" to "Blocked", "ROOT_UNAVAILABLE" to "Unreadable window", "TREE_REJECTED" to "Rejected screen", "STALE" to "Repeated frame", "SIGNAL_MISS" to "No order", "SIGNAL_FOUND" to "Order signal", "FRAME_INCOMPLETE" to "Incomplete frame", "OFFER_NOT_PARSED" to "Extraction failed", "OFFER_DETECTED" to "Order detected", "REJECTED" to "Rejected by conditions", "DECISION_ACCEPTED" to "Matches conditions", "ACCEPT_NODE" to "Accept button", "CLICK_RESULT" to "Tap", "CONFIRMATION_CONFIRMED" to "Accept confirmed", "CONFIRMATION_TIMEOUT" to "Accept unconfirmed", "SERVICE_CONNECTED" to "Service connected", "SERVICE_INTERRUPTED" to "Service interrupted", "SERVICE_DESTROYED" to "Service stopped", "HEARTBEAT" to "Heartbeat", "UPLOAD_REJECTED" to "Upload rejected", "QUEUE_DROPPED" to "Dropped events", "PAUSED" to "Paused", "APP_CRASH" to "App crash",
        "PROCESS_EXIT" to "Ended by Android", "DEVICE_INFO" to "Device info", "ACCEPT_LEARNED" to "Accept signature", "UPDATE_STATE" to "Update"
    )

    private val ar: Boolean get() = LocaleManager.isArabic()
    private fun health() = if (ar) HEALTH_AR else HEALTH_EN
    private fun keeper() = if (ar) KEEPER_AR else KEEPER_EN
    private fun rejection() = if (ar) REJECTION_AR else REJECTION_EN

    /** Rejection reasons that are a reading failure of Sabbaq's, fixed remotely, not a condition of the driver's. */
    // A destination on the card that Sabbaq did not read is a reading failure too (audit 21 CRIT-01.3): fixed remotely.
    internal val READING_FAILURES = setOf("fare_missing", "price_missing", "destination_missing")
    private fun stages() = if (ar) STAGES_AR else STAGES_EN

    fun stageLabel(stage: String): String = stages()[stage] ?: stage

    /**
     * A stage's reason in words (owner, 2026-11-08: the diagnosis showed raw codes such as monitoring_off:driver_stop):
     * the phone-health, keeper, rejection and gate meanings this file already holds, then the stop causes; an
     * unknown code stays as it is so nothing is hidden.
     */
    /** A reason of the offer notification path, in words; a rejection keeps its condition's own label. */
    private fun notificationLabel(stage: String, r: String): String {
        val tag = if (ar) "إشعار جيني: " else "Jeeny notification: "
        if (stage == "REJECTED") return tag + reasonLabel(stage, r.removePrefix("notif_"))
        val text = when (r) {
            "notif_offer" -> if (ar) "عرض قُرئ من الإشعار" else "offer read from the notification"
            "notif_window" -> if (ar) "تُرك العرض لنافذة جيني الظاهرة" else "left to Jeeny's window on screen"
            "notif_accept" -> if (ar) "أُرسل القبول من زر الإشعار" else "accept sent from the notification's button"
            "notif_accept_failed" -> if (ar) "تعذّر إرسال زر القبول" else "the accept button could not be sent"
            "notif_confirmed" -> if (ar) "تأكد القبول: ظهرت الرحلة" else "accept confirmed: the trip showed"
            "notif_unconfirmed" -> if (ar) "لم يتأكد القبول خلال 90 ث" else "accept not confirmed within 90 s"
            "notif_hook_hold" -> if (ar) "أوقفته حزمة المحرك عن بعد" else "held by the remote engine package"
            "notif_unverified" -> if (ar) "لم يُقبل: تعذّرت قراءة الإشعارات الظاهرة للتأكد أن العرض باقٍ" else "not accepted: the notifications showing could not be read to check the offer was still there"
            "notif_miss:no_data" -> if (ar) "إشعار عرض لم تُقرأ أجرته ولا وقته" else "an offer notification with no fare or time read"
            "notif_front" -> if (ar) "فُتحت شاشة عرض جيني من الإشعار («افتح جيني عند وصول عرض»)" else "Jeeny's offer screen opened from the notification («Open Jeeny when an offer arrives»)"
            "notif_front_failed" -> if (ar) "تعذّر فتح شاشة العرض من الإشعار" else "the offer screen could not be opened from the notification"
            else -> if (r.startsWith("notif_front_skip:")) (if (ar) "لم تُفتح جيني: " else "Jeeny not opened: ") + r.substringAfter(':') else r
        }
        return tag + text
    }

    fun reasonLabel(stage: String, reason: String?): String {
        val r = reason ?: return if (ar) "بلا سبب" else "no reason"
        // The offer notification path (handbook item 32) reports under its own reasons, apart from the window engine's.
        if (r.startsWith("notif_")) return notificationLabel(stage, r)
        val base = r.substringBefore('.')
        if (stage == "REJECTED") return AdminConsole.reasonLabel(base).takeIf { it != base } ?: rejection()[base]?.first ?: r
        health()[r]?.let { return it.first }
        keeper()[r]?.let { return it.first }
        GATE[r]?.let { return if (ar) it.first else it.second }
        if (r == "bubble_start_needs_a11y") return if (ar) "ضغط «تشغيل» وخدمة الوصول مطفأة: فُتح إعدادها، وسيبدأ سبّاق وحده بعد تفعيلها"
            else "Start pressed with the accessibility service off: its setting opened; Sabbaq starts by itself once it is on"
        if (r.startsWith("monitoring_on:")) {
            val how = when (r.substringAfter(':')) {
                "auto.a11y" -> if (ar) "بدأت وحدها بعد تفعيل خدمة الوصول" else "started by itself once Accessibility was on"
                "auto.app" -> if (ar) "بدأت وحدها عند فتح سبّاق بعد اكتمال الإعداد" else "started by itself when Sabbaq opened with the setup complete"
                "reminder" -> if (ar) "شغّلها السائق من تذكير «وصلك عرض»" else "the driver started it from the «offer arrived» reminder"
                else -> r.substringAfter(':')
            }
            return (if (ar) "بدأت المتابعة: " else "Monitoring started: ") + how
        }
        if (r.startsWith("monitoring_off:auto_fail.") || r.startsWith("reminder_start_fail.")) {
            return (if (ar) "تعذر بدء المتابعة تلقائيًا، وستُعاد المحاولة: " else "Monitoring could not start by itself and will try again: ") +
                r.substringAfterLast('.')
        }
        if (r.startsWith("monitoring_off:bubble_fail.") || r.startsWith("monitoring_off:tile_fail.")) {
            val tile = r.startsWith("monitoring_off:tile_fail.")
            val code = r.substringAfter(if (tile) "tile_fail." else "bubble_fail.")
            val why = when (code) {
                "no_session" -> if (ar) "ليس مسجلًا الدخول" else "not signed in"
                "no_disclosure" -> if (ar) "لم يوافق على الإفصاح" else "the disclosure is not accepted"
                "no_licence" -> if (ar) "لا اشتراك مؤكد على الجوال" else "no confirmed subscription on the phone"
                "no_a11y" -> if (ar) "خدمة الوصول مطفأة" else "Accessibility is off"
                "update_required" -> if (ar) "نسخته أقدم من الحد الأدنى: يحتاج تحديثًا" else "the build is below the minimum: an update is needed"
                "app_tampered" -> if (ar) "نسخة معدّلة من سبّاق" else "a modified copy of Sabbaq"
                "refused" -> if (ar) "رفض النظام التشغيل في الخلفية" else "the system refused a background start"
                "security" -> if (ar) "منع أمني من النظام" else "a security refusal from the system"
                else -> code
            }
            return (if (ar) "توقفت المتابعة: تعذر بدؤها من " else "Monitoring stopped: could not start from ") +
                (if (tile) (if (ar) "مربّع الإعدادات السريعة — " else "the quick-settings tile — ")
                else (if (ar) "الزر العائم — " else "the floating button — ")) + why
        }
        if (r.startsWith("monitoring_off:")) {
            val who = when (r.substringAfter(':')) {
                "driver_stop" -> if (ar) "أوقفها السائق" else "the driver stopped it"
                "bubble_stop" -> if (ar) "أوقفها من الزر العائم" else "stopped from the floating button"
                "tile_stop" -> if (ar) "أوقفها من مربّع الإعدادات السريعة" else "stopped from the quick-settings tile"
                "goal_reached" -> if (ar) "توقفت عند بلوغ هدف اليوم كما اختار" else "stopped at the day's goal, as the driver chose"
                "notification_stop" -> if (ar) "أوقفها من الإشعار" else "stopped from the notification"
                "session_refused" -> if (ar) "رفض الخادم جلسته" else "the server refused the session"
                "no_disclosure" -> if (ar) "كان يعمل دون موافقة على إفصاح إمكانية الوصول؛ أُوقف وأُشعر ليوافق" else "it ran without the accessibility disclosure accepted; stopped and told to accept it"
                "keeper_refused.no_access" -> if (ar) "لا اشتراك ولا تجربة سارية عند إعادة التشغيل؛ يعود وحده إن جُدّد خلال 48 ساعة" else "no running subscription or trial at restart; it resumes by itself if renewed within 48 h"
                "signed_out" -> if (ar) "خرج من حسابه" else "signed out"
                "disclosure_declined" -> if (ar) "رفض إفصاح إمكانية الوصول" else "declined the accessibility disclosure"
                "start_failed", "bubble_start_failed" -> if (ar) "تعذر بدؤها" else "could not start"
                else -> r.substringAfter(':')
            }
            return (if (ar) "توقفت المتابعة: " else "Monitoring stopped: ") + who
        }
        return when (r) {
            "offer_disappeared_after_click", "confirmation_timeout" -> if (ar) "نُقر القبول ولم يتأكد" else "Accept tapped, not confirmed"
            "new_offer_appeared" -> if (ar) "ظهر طلب جديد قبل تأكيد القبول" else "A new offer appeared before the accept was confirmed"
            "new_offer" -> if (ar) "طلب جديد" else "New offer"
            "late_trip_confirmed" -> if (ar) "تأكد القبول متأخرًا: ظهرت شاشة الرحلة بعد حكم «اختفى العرض»" else "Accept confirmed late: the trip screen showed after the «offer disappeared» verdict"
            "post_click_confirmed" -> if (ar) "قبول مؤكد بعد النقر" else "Accept confirmed after the tap"
            "not_offer_screen", "online_screen" -> if (ar) "شاشة ليست طلبًا" else "Not an offer screen"
            "trip_screen" -> if (ar) "شاشة رحلة" else "Trip screen"
            "no_minutes" -> if (ar) "لم يُقرأ وقت الوصول" else "Pickup time not read"
            "no_accept" -> if (ar) "لم يُوجد زر القبول" else "Accept button not found"
            "manual_accept:no_accept" -> if (ar) "قبله السائق بيده ولم يجد سبّاق زر القبول" else "Accepted by hand; Sabbaq found no accept button"
            "manual_accept:no_minutes" -> if (ar) "قبله السائق بيده ولم يُقرأ وقت الوصول" else "Accepted by hand; pickup time not read"
            "root_unavailable" -> if (ar) "تعذرت قراءة النافذة" else "The window could not be read"
            "no_price" -> if (ar) "لم تُقرأ الأجرة" else "Fare not read"
            else -> r
        }
    }

    private val GATE = mapOf(
        "service_paused" to ("المتابعة متوقفة" to "Monitoring stopped"),
        "subscription_expired" to ("الاشتراك منتهٍ" to "Subscription ended"),
        "subscription_unknown" to ("الجوال لا يعرف نهاية الاشتراك" to "The phone does not know when the subscription ends"),
        "clock_tampered" to ("ساعة الجوال أُرجعت" to "The phone clock was set back"),
        "update_required" to ("يلزم تحديث سبّاق" to "Sabbaq needs an update"),
        "app_tampered" to ("نسخة غير رسمية" to "Unofficial copy"),
        "duplicate" to ("الطلب نفسه نُقر قبل قليل" to "The same offer was just tapped"),
    )

    fun funnelRows(array: JsonArray?): List<AdminFunnelRow> = array.orEmpty().mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        AdminFunnelRow(row.str("stage") ?: return@mapNotNull null, row.str("reason_code"), (row.int("count") ?: 0).toLong(), row.int("devices"), row.str("detail"))
    }

    fun from(root: JsonObject): AdminDiagnosis {
        val has = root.bool("driver_has_telemetry") ?: true
        val events = (root["events"] as? JsonArray).orEmpty().mapNotNull { element ->
            val e = element as? JsonObject ?: return@mapNotNull null
            AdminEvent(
                stage = e.str("stage") ?: return@mapNotNull null,
                reason = e.str("reason_code"),
                detail = e.str("detail"),
                at = e.instant("occurred_at"),
                atRaw = e.str("occurred_at").orEmpty(),
                count = e.int("event_count") ?: 1,
                appVersion = e.str("app_version"),
                targetVersion = e.str("target_app_version"),
                latencyMs = e.long("latency_ms"),
                provider = e.str("provider")?.takeIf { it.matches(Regex("^[a-z]{2,16}$")) },
            )
        }
        val rows = funnelRows(root["funnel"] as? JsonArray)
        val driver = (root["driver"] as? JsonObject)?.let { d ->
            DiagnosedDriver(d.str("id") ?: return@let null, d.str("name").orEmpty(), d.str("phone"), d.str("status").orEmpty(), d.str("plan").orEmpty(),
                d.instant("trial_until"), d.instant("pro_until"), StuckDrivers.journey(d["journey"] as? JsonObject))
        }
        val deviceSeen = root.instant("device_seen")
        val verdict = verdict(has, events, rows).let { v ->
            // No telemetry to judge from: the driver's own step says what is missing, not a general line (owner, 2026-11-17).
            if (has && rows.isNotEmpty()) v else noTelemetry(driver, deviceSeen, root.containsKey("device_seen")) ?: v
        }
        return AdminDiagnosis(
            hasTelemetry = has,
            cause = verdict.cause,
            action = verdict.action,
            advice = verdict.advice,
            correlationId = root.str("correlation_id")?.takeIf { SUPPORT_ID.matches(it) },
            funnel = rows,
            events = events.take(100),
            eventCount = events.size,
            driver = driver,
            deviceSeen = deviceSeen,
            deviceBuild = root.str("device_build"),
        )
    }

    /**
     * The verdict when the period holds no telemetry: where the driver stopped (0092), or that the support id belongs to
     * no device Sabbaq has heard from; null from a server before 0093, which keeps the general line.
     */
    private fun noTelemetry(driver: DiagnosedDriver?, deviceSeen: java.time.Instant?, newServer: Boolean): Verdict? {
        val step = driver?.journey?.step
        return when {
            step != null && step != "ok" -> Verdict(
                (if (ar) "${driver.name.ifBlank { "السائق" }} متوقف عند: " else "${driver.name.ifBlank { "The driver" }} stopped at: ") + StuckDrivers.stepLabel(step),
                AdminAction.USER, StuckDrivers.advice(step))
            driver != null -> Verdict(if (ar) "لا تشخيص من جهازه خلال 7 أيام" else "No diagnosis from the device in 7 days", AdminAction.USER,
                if (ar) "اطلب منه فتح سبّاق مع اتصال بالإنترنت دقيقتين، ثم أعد البحث." else "Ask them to open Sabbaq online for two minutes, then search again.")
            newServer && deviceSeen == null -> Verdict(if (ar) "معرّف الدعم هذا لا يخص أي جهاز أبلغ سبّاق" else "This support id belongs to no device that reported to Sabbaq",
                AdminAction.USER, if (ar) "تحقق من نسخه كاملًا: «حسابي» ← «معرّفك لدى الإدارة» ← نسخ." else "Check it was copied whole: «My account» → «Your id with the administration» → copy.")
            else -> null
        }
    }

    val SUPPORT_ID = Regex("^[a-f0-9]{16,64}$")

    private data class Verdict(val cause: String, val action: AdminAction, val advice: String)

    private fun user(pair: Pair<String, String>) = Verdict(pair.first, AdminAction.USER, pair.second)

    /** The stages that show a ride app failing: its app is the one a repair is asked for (audit 21 NAIVE-01). */
    private val FAILURE_STAGES = setOf("OFFER_NOT_PARSED", "CONFIRMATION_TIMEOUT", "CLICK_RESULT", "SIGNAL_MISS", "TREE_REJECTED", "ROOT_UNAVAILABLE")

    /** The ride app and its version of the newest failure, else of the newest event naming one; Jeeny when none says. */
    internal fun rideApp(events: List<AdminEvent>): Pair<String, String?> {
        // Another app in front (published builds' «other_app») is the phone's state, no failure of the ride app.
        val e = events.firstOrNull { it.stage in FAILURE_STAGES && it.reason != "other_app" && it.provider != null && it.provider != "sabbaq" }
            ?: events.firstOrNull { it.provider != null && it.provider != "sabbaq" }
        return (e?.provider ?: "jeeny") to (e?.targetVersion ?: events.firstOrNull { it.targetVersion != null }?.targetVersion)
    }

    /** The words that start a remote engine repair for [provider] [version] (the engine-repair skill's request). */
    fun repairRequest(provider: String, version: String?): String = "إصلاح محرك سبّاق: $provider ${version ?: "?"}"

    /** The events of the last [hours] hours before the newest one, of [provider] when given (Sabbaq's own always). */
    internal fun recent(events: List<AdminEvent>, hours: Long = 24, provider: String? = null): List<AdminEvent> {
        val newest = events.mapNotNull { it.at }.maxOrNull() ?: return emptyList()
        val since = newest.minusSeconds(hours * 3600)
        return events.filter { e -> e.at != null && !e.at.isBefore(since) && (provider == null || e.provider == null || e.provider == provider || e.provider == "sabbaq") }
    }

    /**
     * What the last day says when the week hides it (NAIVE-01): a driver who accepted on Monday and stopped on Wednesday
     * read «accepting» all week. Taps that ended unconfirmed with none confirmed, or reads that failed with no offer read,
     * in the newest 24 hours, are a remote repair of the app that failed; null when the day agrees with the week.
     */
    private fun recentVerdict(events: List<AdminEvent>, provider: String? = null): Verdict? {
        val day = recent(events, 24, provider)
        fun n(stage: String, reason: ((String?) -> Boolean)? = null) = day.filter { it.stage == stage && (reason == null || reason(it.reason)) }.sumOf { it.count }
        val (p, v) = rideApp(if (provider != null) day.filter { it.provider == provider } else day)
        val app = AdminFleet.appName(p, ar)
        fun remote(cause: String, what: String) = Verdict(cause, AdminAction.REMOTE,
            if (ar) "يُصلح عن بعد بلا تحديث: $what أرسل إلى Claude Code «${repairRequest(p, v)}» (مهارة إصلاح المحرك؛ ملف شاشة في الظل)."
            else "Fixed remotely, no update: $what Send Claude Code «${repairRequest(p, v)}» (the engine-repair skill; a screen profile in shadow).")
        val taps = n("CLICK_RESULT") { it?.startsWith("not_dispatched") != true }
        if (taps >= 3 && n("CONFIRMATION_CONFIRMED") == 0 && n("CONFIRMATION_TIMEOUT") >= 3)
            return remote(if (ar) "توقف القبول المؤكد في $app خلال آخر 24 ساعة" else "Confirmed accepts stopped in $app in the last 24 hours",
                if (ar) "$taps نقرة بلا تأكيد واحد اليوم، وإن كانت الأيام قبله تقبل." else "$taps taps and not one confirmed today, though the days before accepted.")
        val misses = day.filter { isReadMiss(it.stage, it.reason) }.sumOf { it.count }
        if (misses >= 5 && n("OFFER_DETECTED") == 0)
            return remote(if (ar) "توقفت قراءة عروض $app خلال آخر 24 ساعة" else "Reading $app offers stopped in the last 24 hours",
                if (ar) "$misses قراءة فاشلة بلا عرض مقروء اليوم؛ غالبًا تغيّرت نسخة $app${v?.let { " ($it)" } ?: ""}." else "$misses failed reads and no offer read today; likely a new $app version${v?.let { " ($it)" } ?: ""}.")
        return null
    }

    /** The server's own rule (private.telemetry_is_read_miss, 0114). */
    private fun isReadMiss(stage: String, reason: String?) = stage == "OFFER_NOT_PARSED" &&
        (reason ?: "") !in setOf("online_screen", "not_offer_screen", "trip_screen", "cancel_screen", "other_app")

    /**
     * The diagnosis as Markdown to send to Claude Code or keep (§8.8): the verdict, the week's stages, the newest 20 events
     * with their builds; the support id only, never a name, phone or address.
     */
    fun snapshot(d: AdminDiagnosis): String = buildString {
        append("# ").append(if (ar) "لقطة تشخيص" else "Diagnosis snapshot").append('\n')
        d.correlationId?.let { append(if (ar) "معرّف الدعم: " else "Support id: ").append(it).append('\n') }
        append('\n').append(if (ar) "**السبب:** " else "**Cause:** ").append(d.cause).append('\n')
        append(if (ar) "**الإجراء:** " else "**Action:** ").append(d.advice).append("\n\n")
        if (d.funnel.isNotEmpty()) {
            append("## ").append(if (ar) "المراحل (7 أيام)" else "Stages (7 days)").append('\n')
            d.funnel.forEach { r -> append("- ").append(r.stage).append(" · ").append(r.reason ?: "-").append(" · ").append(r.count).append('\n') }
            append('\n')
        }
        if (d.events.isNotEmpty()) {
            append("## ").append(if (ar) "آخر الأحداث" else "Latest events").append('\n')
            d.events.take(20).forEach { e ->
                append("- ").append(e.atRaw).append(" · ").append(e.stage).append(" · ").append(e.reason ?: "-").append(" ×").append(e.count)
                    .append(" · sabbaq ").append(e.appVersion ?: "?")
                e.provider?.takeIf { it != "sabbaq" }?.let { append(" · ").append(it).append(' ').append(e.targetVersion ?: "?") }
                e.detail?.let { append(" · ").append(it.take(96)) }
                append('\n')
            }
        }
    }

    /** The ride apps the events name, for the diagnosis's per-app view (NAIVE-01). */
    fun appsIn(events: List<AdminEvent>): List<String> = events.mapNotNull { it.provider }.filter { it != "sabbaq" }.distinct()

    /** For a driver on more than one ride app: each app's last day in one line, so a repair is asked for the right one. */
    fun appLines(events: List<AdminEvent>): List<Pair<String, String>> = appsIn(events).takeIf { it.size > 1 }.orEmpty().map { p ->
        val name = AdminFleet.appName(p, ar)
        name to (recentVerdict(events, p)?.let { "${it.cause} — ${it.advice}" } ?: if (ar) "لا عطل ظاهر في آخر 24 ساعة." else "No fault shows in the last 24 hours.")
    }

    private fun verdict(has: Boolean, events: List<AdminEvent>, rows: List<AdminFunnelRow>): Verdict {
        val (provider, version) = rideApp(events)
        val app = AdminFleet.appName(provider, ar)
        // A reading failure is fixed remotely, never by an app update (review admin #33).
        fun remote(cause: String, what: String) = Verdict(cause, AdminAction.REMOTE,
            if (ar) "يُصلح عن بعد بلا تحديث: $what أرسل إلى Claude Code «${repairRequest(provider, version)}» (مهارة إصلاح المحرك؛ ملف شاشة في الظل)."
            else "Fixed remotely, no update: $what Send Claude Code «${repairRequest(provider, version)}» (the engine-repair skill; a screen profile in shadow).")
        if (!has || rows.isEmpty()) return Verdict((if (ar) "لا توجد بيانات تشخيص من جهاز هذا المستخدم" else "No diagnostic data from this user's device"), AdminAction.USER,
            (if (ar) "اطلب منه تحديث سبّاق لآخر إصدار، وفتحه مع تسجيل الدخول ودقيقتين من الاتصال بالإنترنت، ثم أعد البحث." else "Ask them to update Sabbaq to the latest version, open it signed in with two minutes of internet, then search again."))
        fun total(stage: String, reason: String? = null) = rows.filter { it.stage == stage && (reason == null || it.reason == reason) }.sumOf { it.count }
        // By time, not by text: «…Z» and «…+00:00», or a missing fraction, ordered wrongly as strings (audit A6-11).
        fun after(a: AdminEvent, b: AdminEvent): Boolean = if (a.at != null && b.at != null) a.at.isAfter(b.at) else a.atRaw > b.atRaw
        fun newer(than: AdminEvent, stages: Set<String>) = events.any { it.stage in stages && after(it, than) }

        val crash = events.firstOrNull { it.stage == "APP_CRASH" }
        val heartbeat = events.firstOrNull { it.stage == "HEARTBEAT" }
        // The ride app the events name, not Jeeny always (audit 21 CRIT-01.4).
        if (heartbeat != null && !newer(heartbeat, setOf("OFFER_DETECTED", "CLICK_RESULT"))) health()[heartbeat.reason]?.let { (c, a) ->
            return user(c.replace("{app}", app) to a.replace("{app}", app))
        }
        val keeper = events.firstOrNull { it.stage == "PAUSED" && it.reason?.startsWith("keeper_") == true }
        if (keeper != null && !newer(keeper, setOf("EVENT_RECEIVED", "PACKAGE_SEEN", "OFFER_DETECTED", "CLICK_RESULT", "SERVICE_CONNECTED"))) keeper()[keeper.reason]?.let { return user(it) }
        if (crash != null && (heartbeat == null || !after(heartbeat, crash))) {
            return Verdict((if (ar) "انهيار في سبّاق (${crash.reason ?: "غير محدد"})" else "A crash in Sabbaq (${crash.reason ?: "unspecified"})"), AdminAction.UPDATE,
                (if (ar) "عطل برمجي يلزمه إصلاح وتحديث؛ موضع العطل: ${crash.detail ?: "غير معروف"}. وجّه المستخدم مؤقتًا لإعادة فتح سبّاق." else "A software fault that needs a fix and update; fault site: ${crash.detail ?: "unknown"}. Meanwhile, guide the user to reopen Sabbaq."))
        }
        val gate = events.firstOrNull { it.stage == "GATE_BLOCKED" }
        val progress = events.firstOrNull { it.stage in setOf("PACKAGE_SEEN", "SIGNAL_FOUND", "SIGNAL_MISS", "OFFER_DETECTED", "CLICK_RESULT") }
        // By time like the rest (audit 05 N-03): the text order broke on «Z» against «+00:00».
        if (gate != null && (progress == null || !after(progress, gate))) when (gate.reason) {
            "disclosure_required" -> return Verdict((if (ar) "لم يوافق على إفصاح إمكانية الوصول" else "They did not accept the accessibility disclosure"), AdminAction.USER, (if (ar) "اطلب منه فتح سبّاق والموافقة على الإفصاح ثم تشغيل المتابعة." else "Ask them to open Sabbaq, accept the disclosure, then start monitoring."))
            "service_paused" -> return Verdict((if (ar) "المتابعة متوقفة في سبّاق" else "Monitoring is stopped in Sabbaq"), AdminAction.USER, (if (ar) "اطلب منه الضغط على «تشغيل المتابعة» في لوحة التحكم." else "Ask them to press \u00ab Start monitoring \u00bb on the dashboard."))
            "subscription_expired" -> return Verdict((if (ar) "انتهى اشتراكه فتوقف القبول" else "The subscription ended, so accepting stopped"), AdminAction.USER, (if (ar) "جدّد الاشتراك أو مدّده من صفحة السائق." else "Renew or extend the subscription from the driver's page."))
            "subscription_unknown" -> return Verdict((if (ar) "لا يعرف الجوال نهاية الاشتراك" else "The phone does not know when the subscription ends"), AdminAction.USER, (if (ar) "اطلب منه فتح سبّاق مع اتصال بالإنترنت ليتحقق من اشتراكه." else "Ask them to open Sabbaq online so it can check the subscription."))
            "clock_tampered" -> return Verdict((if (ar) "أُرجعت ساعة الجوال فتوقف القبول" else "The phone's clock was set back, so accepting stopped"), AdminAction.USER, (if (ar) "اطلب منه جعل الوقت تلقائيًا في إعدادات الجوال." else "Ask them to set the phone's time to automatic."))
            "update_required" -> return Verdict((if (ar) "يلزمه تحديث سبّاق ليعود القبول" else "Sabbaq needs an update before it accepts again"), AdminAction.USER, (if (ar) "نسخته أقدم من الحد الأدنى؛ اطلب منه التحديث." else "The installed version is below the minimum; ask them to update."))
            "app_tampered" -> return Verdict((if (ar) "نسخة غير رسمية من سبّاق" else "An unofficial copy of Sabbaq"), AdminAction.USER, (if (ar) "توقيع النسخة غير معتمد؛ اطلب منه تثبيت سبّاق من مصدره الرسمي." else "The copy's signature is not approved; ask them to install Sabbaq from its official source."))
            "license_invalid" -> return Verdict((if (ar) "الاشتراك غير صالح على هذا الجهاز" else "The subscription is not valid on this device"), AdminAction.USER, (if (ar) "تحقق من الاشتراك في قسم السائقين، ثم اطلب منه إعادة تسجيل الدخول." else "Check the subscription in the drivers section, then ask them to sign in again."))
            "no_profiles", "no_parser", "no_adapter" -> return Verdict((if (ar) "ملفات التطبيقات المدعومة لم تُحمّل" else "The supported app profiles did not load"), AdminAction.UPDATE, (if (ar) "عطل في الإصدار؛ يلزم إصلاح وتحديث التطبيق." else "A fault in the build; the app needs a fix and update."))
        }
        // The newest day before the week's totals (NAIVE-01).
        recentVerdict(events)?.let { return it }
        if (total("OFFER_DETECTED") == 0L) {
            // Another app in front is no unreadable order window (the phone's state; published builds still send it).
            val root = total("ROOT_UNAVAILABLE") - total("ROOT_UNAVAILABLE", "other_app"); val tree = total("TREE_REJECTED"); val miss = total("SIGNAL_MISS")
            return when {
                total("PACKAGE_SEEN") == 0L && total("EVENT_RECEIVED") == 0L -> Verdict((if (ar) "لم يصل أي حدث من تطبيق $app إلى سبّاق" else "No event reached Sabbaq from the $app app"), AdminAction.USER, (if (ar) "تأكد أن $app مفتوح ومتصل وأن خدمة إمكانية الوصول لسبّاق مفعّلة، ثم انتظر طلبًا." else "Make sure $app is open and connected and Sabbaq's accessibility service is on, then wait for an order."))
                root > 0 && root >= tree && root >= miss -> remote((if (ar) "نافذة الطلب في $app غير قابلة للقراءة" else "The $app order window is not readable"),
                    if (ar) "السبب الدقيق في reason_code لمرحلة ROOT_UNAVAILABLE." else "The exact cause is in the reason_code of the ROOT_UNAVAILABLE stage.")
                tree > 0 && tree >= miss -> remote((if (ar) "شاشة $app رُفضت أثناء القراءة" else "The $app screen was rejected while reading"),
                    if (ar) "راجع reason_code لمرحلة TREE_REJECTED." else "Check the reason_code of the TREE_REJECTED stage.")
                total("OFFER_NOT_PARSED") > 0 -> remote((if (ar) "الطلب ظهر وتعذر استخراج تفاصيله" else "The order appeared but its details could not be extracted"),
                    if (ar) "تغيّرت واجهة $app؛ detail يبيّن المعالم المفقودة." else "$app's interface changed; detail shows the missing markers.")
                miss > 0 -> remote((if (ar) "الشاشة تُقرأ لكن الطلب لا يُتعرّف عليه" else "The screen is read but the order is not recognised"),
                    if (ar) "غالبًا تغيّرت تسميات $app؛ detail يبيّن ما وُجد (a=زر قبول، f=أجرة، d=مسافة، t=وقت، p=عنوان، o=كلمة طلب، c=رحلة نشطة)." else "$app's labels likely changed; detail shows what was found (a=accept button, f=fare, d=distance, t=time, p=address, o=order word, c=active trip).")
                else -> Verdict((if (ar) "يعمل؛ لم يظهر طلب خلال الفترة" else "Running; no order appeared during the period"), AdminAction.NONE, (if (ar) "لا يلزم إجراء." else "No action needed."))
            }
        }
        if (total("DECISION_ACCEPTED") == 0L) {
            val top = rows.filter { it.stage == "REJECTED" }.maxByOrNull { it.count }
            // A reason carries its detail after a dot (failed_price.p-lo-50-cur).
            // A fare that was not read, or read without a currency, is no proof the reading was sound.
            val key = top?.reason?.takeUnless { "-none" in it || "-bare" in it }?.substringBefore('.')
            rejection()[key]?.let { (cause, advice) ->
                // A fare the reader cannot read is a reading failure: remote, with the driver's interim step kept. Known
                // by its reason, not by the advice's first words (audit 05 N-04: rewording the text changed the action).
                val reading = key in READING_FAILURES
                return Verdict(cause, if (reading) AdminAction.REMOTE else AdminAction.USER,
                    if (reading) advice + (if (ar) " أرسل إلى Claude Code «${repairRequest(provider, version)}»." else " Send Claude Code «${repairRequest(provider, version)}».") else advice)
            }
            return Verdict((if (ar) "الطلبات تُرى وكلها ترفضها شروط المستخدم" else "Orders are seen and all are rejected by the user's conditions"), AdminAction.USER, (if (ar) "راجع معه الشروط؛ أكثر سبب رفض: ${top?.reason ?: "غير محدد"}." else "Review the conditions with them; top rejection reason: ${top?.reason ?: "unspecified"}."))
        }
        // A click result with no reason is a click too (audit A6-11: «null == false» counted it as none).
        if (rows.none { it.stage == "CLICK_RESULT" && it.reason?.startsWith("not_dispatched") != true && it.count > 0 }) {
            // The tap is the screen profile's and the policy's (tap.methods, accept): fixed remotely (rule 11; audit 11 UPG-09).
            return remote((if (ar) "تعذر الضغط على زر القبول" else "Could not tap the accept button"),
                if (ar) "reason_code لمرحلة CLICK_RESULT يبيّن ما رُفض." else "the reason_code of the CLICK_RESULT stage shows what was refused.")
        }
        if (total("CONFIRMATION_CONFIRMED") == 0L && total("CONFIRMATION_TIMEOUT") > 0) {
            return remote((if (ar) "أُرسل القبول ولم يتأكد في $app" else "The accept was sent but not confirmed in $app"),
                if (ar) "غالبًا نقر في مكان غير صحيح (البطاقة لا الزر) أو طلب أخذه سائق آخر؛ التسلسل الزمني يفرّق بينهما." else "Likely a tap in the wrong place (the card, not the button) or an order another driver took; the timeline tells them apart.")
        }
        return Verdict((if (ar) "التطبيق يقبل الطلبات" else "The app is accepting orders"), AdminAction.NONE, (if (ar) "لا يلزم إجراء." else "No action needed."))
    }
}
