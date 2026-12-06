package app.sabbaq.admin

import app.sabbaq.LocaleManager
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The home page (admin_home, 0030): the fleet at a glance and what waits for the administration. */
data class AdminHome(
    val drivers: Int,
    val new7d: Int,
    val monitoring: Int,
    val online: Int,
    val trial: Int,
    val subscribed: Int,
    val expired: Int,
    val banned: Int,
    val expiring3d: Int,
    val pendingPayments: Int,
    val supportUnread: Int,
    val supportOpen: Int,
    val learningWaiting: Int,
    val monthApproved: Int,
    /** Approved transfers this month, in minor units per currency (SAR, JOD). */
    val monthRevenue: Map<String, Long>,
    val monthCodes: Int,
    /** Accounts created since midnight Saudi time, and in the last 24 hours (0055; 0 from an older server). */
    val newToday: Int = 0,
    val new24h: Int = 0,
)

/** One currency's approved transfers in one month, by plan length. */
data class AdminRevenueLine(val currency: String, val count: Int, val amountMinor: Long, val month1: Int, val month3: Int, val month12: Int, val other: Int)

/** One month of the revenue report (admin_revenue_report, 0030), newest first. */
data class AdminRevenueMonth(val month: String, val transfers: List<AdminRevenueLine>, val codes: Int)

/** One line of the audit log: who did what to whom, and when. */
/** [detail] is one line; [detailFull] every field, nested ones indented, for the row opened (audit 20 §8.14). */
data class AdminAuditEntry(val id: Long, val at: Instant?, val action: String, val target: String?, val targetName: String?, val actor: String?, val detail: String?,
                           val detailFull: String? = null)

/** [actors]: who acted in the last 90 days (0113), id to name; the id «server» with no name is the server itself. */
data class AdminAuditPage(val items: List<AdminAuditEntry>, val actions: List<String>, val actors: List<Pair<String, String?>> = emptyList())

/** One administrator (admin_list_admins); [me] is the signed-in account. */
data class AdminAccount(val userId: String, val email: String?, val phone: String?, val lastSignIn: Instant?, val me: Boolean,
                        /** 0124: full, support or payments; a server before it has full administrators only. */
                        val role: String = "full") {
    val label: String get() = email ?: phone?.let { "+$it" } ?: userId.take(8)
}

/** What deleting an account would take with it (admin_account_deletion_check, 0039); [refusal] stops it. */
data class AdminDeletionCheck(
    val refusal: String?,
    val activeSubscription: Boolean,
    val approvedTransfers: Int,
    val pendingTransfers: Int,
    val supportMessages: Int,
    val referrals: Int,
)

/** The groups a message can go to (admin_notify_segment); the server excludes suspended accounts. */
enum class DriverSegment(val wire: String) {
    TRIAL("trial"), SUBSCRIBED("subscribed"), EXPIRING("expiring"), EXPIRED("expired"), NONE("none"), MONITORING("monitoring"), OFFLINE("offline"),
}

/** Pure parsing and labels for the administration's control pages; no Android, unit-tested. */
object AdminControl {
    private val ar: Boolean get() = LocaleManager.isArabic()

    fun home(o: JsonObject): AdminHome = AdminHome(
        drivers = o.int("drivers") ?: 0, new7d = o.int("new_7d") ?: 0, monitoring = o.int("monitoring") ?: 0, online = o.int("online") ?: 0,
        trial = o.int("trial") ?: 0, subscribed = o.int("subscribed") ?: 0, expired = o.int("expired") ?: 0, banned = o.int("banned") ?: 0,
        expiring3d = o.int("expiring_3d") ?: 0, pendingPayments = o.int("pending_payments") ?: 0,
        supportUnread = o.int("support_unread") ?: 0, supportOpen = o.int("support_open") ?: 0,
        learningWaiting = o.int("learning_waiting") ?: 0, monthApproved = o.int("month_approved") ?: 0,
        monthRevenue = (o["month_revenue"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.longOrNull?.takeIf { k in CURRENCIES }?.let { k to it }
        }.toMap(),
        monthCodes = o.int("month_codes") ?: 0,
        newToday = o.int("new_today") ?: 0,
        new24h = o.int("new_24h") ?: 0,
    )

    /** Anything but an explicit `ok: true` is a refusal: an unreadable answer never opens the deletion. */
    fun deletionCheck(o: JsonObject): AdminDeletionCheck {
        val allowed = (o["ok"] as? JsonPrimitive)?.content == "true"
        return AdminDeletionCheck(
            refusal = if (allowed) null else o.str("error") ?: "unknown",
            activeSubscription = (o["active_subscription"] as? JsonPrimitive)?.content == "true",
            approvedTransfers = o.int("approved_transfers") ?: 0, pendingTransfers = o.int("pending_transfers") ?: 0,
            supportMessages = o.int("support_messages") ?: 0, referrals = o.int("referrals") ?: 0,
        )
    }

    /** The word typed to confirm a permanent deletion, in either language. */
    fun deletionWordOk(text: String): Boolean = text.trim().let { it == "حذف" || it.equals("DELETE", ignoreCase = true) }

    fun deletionRefusal(code: String): String = when (code) {
        "self" -> if (ar) "لا يمكنك حذف حسابك أنت." else "You cannot delete your own account."
        "admin_account" -> if (ar) "هذا حساب مدير. أزله من «المدراء» أولًا، ثم احذفه." else "This is an administrator's account. Remove it from Administrators first, then delete it."
        "not_found" -> if (ar) "لم يعد هذا الحساب موجودًا." else "This account no longer exists."
        else -> if (ar) "تعذر حذف الحساب." else "Could not delete the account."
    }

    fun revenue(a: JsonArray?): List<AdminRevenueMonth> = a.orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val month = o.str("month")?.takeIf { MONTH.matches(it) } ?: return@mapNotNull null
        AdminRevenueMonth(month, (o["transfers"] as? JsonArray).orEmpty().mapNotNull { t ->
            val r = t as? JsonObject ?: return@mapNotNull null
            AdminRevenueLine(r.str("currency")?.takeIf { it in CURRENCIES } ?: return@mapNotNull null, r.int("count") ?: 0,
                (r["amount_minor"] as? JsonPrimitive)?.longOrNull ?: 0, r.int("month_1") ?: 0, r.int("month_3") ?: 0, r.int("month_12") ?: 0, r.int("other") ?: 0)
        }, o.int("codes") ?: 0)
    }

    fun audit(o: JsonObject): AdminAuditPage = AdminAuditPage(
        (o["items"] as? JsonArray).orEmpty().mapNotNull { e ->
            val r = e as? JsonObject ?: return@mapNotNull null
            AdminAuditEntry((r["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null, r.instant("at"), r.str("action") ?: return@mapNotNull null,
                r.str("target"), r.str("target_name"), r.str("actor"), (r["detail"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let(::detailText),
                (r["detail"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let { detailFull(it) })
        },
        (o["actions"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { a -> ACTION.matches(a) } },
        (o["actors"] as? JsonArray).orEmpty().mapNotNull { e ->
            val r = e as? JsonObject ?: return@mapNotNull null
            val id = r.str("id")?.takeIf { it == SERVER_ACTOR || UUID.matches(it) } ?: return@mapNotNull null
            id to r.str("label")
        },
    )

    /** The audit log's own id for what the server did by itself (0113). */
    const val SERVER_ACTOR = "server"
    private val UUID = AdminInputs.UUID

    fun admins(a: JsonArray?): List<AdminAccount> = a.orEmpty().mapNotNull { e ->
        val r = e as? JsonObject ?: return@mapNotNull null
        AdminAccount(r.str("user_id") ?: return@mapNotNull null, r.str("email"), r.str("phone"), r.instant("last_sign_in"), r.bool("me") == true,
            r.str("role") ?: "full")
    }

    /** Every field of an audit detail, one per line, objects and lists opened below their key. */
    fun detailFull(e: kotlinx.serialization.json.JsonElement, indent: String = ""): String = when (e) {
        is JsonObject -> e.entries.joinToString("\n") { (k, v) ->
            if (v is JsonObject || v is JsonArray) "$indent$k:\n" + detailFull(v, "$indent  ") else "$indent$k: " + ((v as? JsonPrimitive)?.content ?: v.toString())
        }
        is JsonArray -> e.withIndex().joinToString("\n") { (i, v) ->
            if (v is JsonObject || v is JsonArray) "$indent${i + 1}.\n" + detailFull(v, "$indent  ") else "$indent${i + 1}. " + ((v as? JsonPrimitive)?.content ?: v.toString())
        }
        else -> indent + ((e as? JsonPrimitive)?.content ?: e.toString())
    }

    /** The groups of the audit log's actions (audit 20 §8.14), so 70 kinds are read by what they touch. */
    enum class ActionGroup { SECURITY, FINANCE, ZONES, ENGINE, OTHER }

    fun actionGroup(action: String): ActionGroup {
        val a = action.lowercase()
        return when {
            listOf("zone", "geocode", "places").any { it in a } -> ActionGroup.ZONES
            listOf("payment", "refund", "code", "grant", "renew", "revenue", "offer", "commercial", "referral").any { it in a } -> ActionGroup.FINANCE
            listOf("engine", "policy", "lexicon", "accept", "proposal", "autoheal", "profile", "learning", "sample", "release", "update").any { it in a } -> ActionGroup.ENGINE
            listOf("block", "admin", "status", "access", "delete", "sign_out", "session", "phone", "password", "device", "role", "export").any { it in a } -> ActionGroup.SECURITY
            else -> ActionGroup.OTHER
        }
    }

    /** «key: value» pairs of an audit detail, short enough for one line. */
    private fun detailText(o: JsonObject): String =
        o.entries.joinToString(" · ") { (k, v) -> "$k: " + ((v as? JsonPrimitive)?.content ?: v.toString()) }.take(160)

    /** The drivers file: UTF-8 with a byte-order mark, every cell guarded against spreadsheet formulas. */
    fun driversCsv(rows: JsonArray): String = driversCsvHead() + driversCsvLines(rows)

    /** The drivers file's first line, the byte-order mark with it; [driversCsvLines] follows it page by page, so the export
     * writes each page to the file and keeps none (Gemini 279 #194). */
    fun driversCsvHead(): String = "\uFEFF" + AdminInputs.csvLine(
        if (ar) listOf("الاسم", "الجوال", "حالة الحساب", "الاشتراك", "نهاية التجربة", "نهاية الاشتراك", "التسجيل", "آخر ظهور", "التطبيق", "الإصدار")
        else listOf("Name", "Phone", "Account", "Plan", "Trial ends", "Subscription ends", "Registered", "Last seen", "App", "Version"))

    /** Each driver as a line break and its line. */
    fun driversCsvLines(rows: JsonArray): String {
        val keys = listOf("name", "phone", "status", "plan", "trial_until", "pro_until", "created_at", "last_seen", "live", "version")
        return rows.mapNotNull { it as? JsonObject }.joinToString("") { r -> "\r\n" + AdminInputs.csvLine(keys.map { k -> r.str(k) }) }
    }

    /** The audit log file (0123): each action in words, the server named when no administrator acted. */
    fun auditCsv(rows: JsonArray): String = auditCsvHead() + auditCsvLines(rows)

    fun auditCsvHead(): String = "\uFEFF" + AdminInputs.csvLine(
        if (ar) listOf("الوقت", "العمل", "المنفّذ", "الهدف", "اسم السائق", "التفاصيل")
        else listOf("Time", "Action", "By", "Target", "Driver name", "Details"))

    fun auditCsvLines(rows: JsonArray): String {
        val server = if (ar) "الخادم (تلقائي)" else "Server (automatic)"
        return rows.mapNotNull { it as? JsonObject }.joinToString("") { r ->
            "\r\n" + AdminInputs.csvLine(listOf(r.str("at"), r.str("action")?.let(::actionLabel), r.str("actor") ?: server, r.str("target"),
                r.str("target_name"), r["detail"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.toString()))
        }
    }

    fun segmentLabel(s: DriverSegment): String = when (s) {
        DriverSegment.TRIAL -> if (ar) "في التجربة" else "On trial"
        DriverSegment.SUBSCRIBED -> if (ar) "المشتركون" else "Subscribers"
        DriverSegment.EXPIRING -> if (ar) "ينتهي خلال 3 أيام" else "Ending within 3 days"
        DriverSegment.EXPIRED -> if (ar) "انتهى اشتراكهم" else "Expired"
        DriverSegment.NONE -> if (ar) "بلا اشتراك" else "No plan"
        DriverSegment.MONITORING -> if (ar) "يراقبون الآن" else "Monitoring now"
        DriverSegment.OFFLINE -> if (ar) "غير متصلين" else "Offline"
    }

    /**
     * The audit log's actions in words. Changes the server records by itself (0021) are named
     * «<table>_<insert|update|delete>»; an unknown action keeps its own name.
     */
    fun actionLabel(action: String): String {
        (if (ar) ACTIONS_AR else ACTIONS_EN)[action]?.let { return it }
        val m = TABLE_CHANGE.matchEntire(action) ?: return action
        val table = (if (ar) TABLES_AR else TABLES_EN)[m.groupValues[1]] ?: return action
        val op = when (m.groupValues[2]) {
            "insert" -> if (ar) "إضافة" else "added"
            "update" -> if (ar) "تعديل" else "changed"
            else -> if (ar) "حذف" else "deleted"
        }
        return if (ar) "$op: $table" else "$table $op"
    }

    private val TABLE_CHANGE = Regex("^([a-z_]+)_(insert|update|delete)$")
    private val TABLES_AR = mapOf("driver_notifications" to "إشعار", "support_messages" to "رسالة دعم", "support_threads" to "محادثة دعم",
        "screen_samples" to "عيّنة شاشة", "app_config" to "إعداد التطبيق", "geocode_settings" to "إعدادات المواقع", "geocode_cache" to "عنوان محفوظ",
        "lexicon_proposals" to "كلمة مقترحة", "admins" to "مدير", "blocklist" to "بصمة محظورة", "commercial_policy" to "سياسة العرض")
    private val TABLES_EN = mapOf("driver_notifications" to "Notification", "support_messages" to "Support message", "support_threads" to "Support chat",
        "screen_samples" to "Screen sample", "app_config" to "App setting", "geocode_settings" to "Geocoding settings", "geocode_cache" to "Stored address",
        "lexicon_proposals" to "Proposed word", "admins" to "Administrator", "blocklist" to "Blocked digest", "commercial_policy" to "Offer policy")

    /** «2026-11» as the month's name and year. */
    fun monthLabel(month: String): String {
        val (y, m) = month.split('-').let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: 1) }
        val names = if (ar) listOf("يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر")
            else listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        return "${names[(m - 1).coerceIn(0, 11)]} $y"
    }

    fun currencyLabel(code: String): String = when (code) {
        "SAR" -> if (ar) "ر.س" else "SAR"
        "JOD" -> if (ar) "د.أ" else "JOD"
        else -> code
    }

    /** An administrator is added by the e-mail or phone of an account that already signed in. */
    fun identityOk(text: String): Boolean {
        val t = text.trim()
        if (t.length !in 5..120) return false
        if (EMAIL.matches(t)) return true
        if (!PHONE.matches(t)) return false
        val digits = AdminInputs.digits(t).removePrefix("00")
        // The server takes a Saudi 05XXXXXXXX or a full Saudi or Jordanian number, nothing partial.
        return Regex("^05[0-9]{8}$").matches(digits) || Regex("^(966|962)[0-9]{8,9}$").matches(digits)
    }

    private val CURRENCIES = setOf("SAR", "JOD")
    private val MONTH = Regex("^\\d{4}-\\d{2}$")
    private val ACTION = Regex("^[a-z_]{1,48}$")
    private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    private val PHONE = Regex("^\\+?[0-9 ]+$")

    private val ACTIONS_AR = mapOf(
        "account_deleted" to "حذف حساب",
        "accept_id_publish" to "اعتماد زر قبول",
        "accept_id_withdraw" to "سحب زر قبول",
        "add_admin" to "إضافة مدير",
        "admin_set_referral_code" to "تعديل رمز دعوة",
        "device_bound" to "ربط جهاز",
        "device_transferred" to "نقل إلى جهاز جديد",
        "end_access" to "إنهاء اشتراك",
        "ensure_driver_profile" to "إنشاء ملف سائق",
        "export_drivers" to "تصدير السائقين",
        "export_codes" to "تصدير أكواد التفعيل",
        "export_codes_page" to "صفحة من تصدير الأكواد",
        "generate_codes" to "توليد أكواد",
        "payment_account_changed" to "تغيير حساب استلام التحويلات",
        "geocode_settings" to "إعدادات تحديد المواقع",
        "grant_days" to "تمديد اشتراك",
        "lexicon_add" to "اعتماد كلمة",
        "lexicon_remove" to "سحب كلمة",
        "notify_segment" to "إشعار مجموعة",
        "payment_approved" to "قبول تحويل",
        "payment_rejected" to "رفض تحويل",
        "payment_requested" to "طلب تفعيل بتحويل",
        "publish_app_update" to "نشر إصدار",
        "redeem" to "استخدام كود",
        "referral_claimed" to "دعوة مسجّلة",
        "referral_rejected" to "دعوة مرفوضة",
        "referral_rewarded" to "مكافأة دعوة",
        "register" to "تسجيل سائق",
        "remove_admin" to "إزالة مدير",
        "reset_device" to "فك ربط جهاز",
        "revoke_code" to "إلغاء كود",
        "set_admin_whatsapp" to "واتساب الإدارة",
        "set_commercial_policy" to "سياسة العرض",
        "set_config" to "تغيير إعداد",
        "set_driver_zone_limit" to "حدّ مناطق سائق",
        "set_payment_settings" to "إعدادات التحويل",
        "set_places_enabled" to "تشغيل أسماء الأماكن",
        "set_road_alerts" to "إعدادات تنبيهات الطريق",
        "set_oem_setup_guide" to "خطوة إعداد جوال",
        "set_maintenance" to "وضع الصيانة",
        "set_feature_switch" to "مفتاح ميزة",
        "agent_application" to "طلب انضمام وكيل", "agent_grant" to "منح وكالة", "agent_status" to "حالة وكيل", "agent_pct" to "نسبة وكيل", "agent_settings" to "إعدادات الوكلاء",
        "agent_driver_paid" to "دفع سائق وكيل", "agent_attach" to "ربط سائق بوكيل", "agent_payout" to "صرف لوكيل", "agent_payout_void" to "إلغاء صرف لوكيل",
        "golden_add" to "عيّنة ذهبية", "golden_remove" to "حذف عيّنة ذهبية", "lexicon_rejected_fp" to "رفض كلمات صنعت عروضًا كاذبة",
        "learning_publish" to "نشر كلمات متعلَّمة بسياسة يراقبها الحارس",
        "referral_renewal_rewarded" to "مكافأة تجديدات المدعوين",
        "referral_renewal_reversed" to "سحب مكافأة تجديدات المدعوين",
        "remove_road_alert" to "حذف تنبيه طريق",
        "create_road_alert" to "بثّ تنبيه طريق لمدينة",
        "set_geocode_share" to "مشاركة عناوين الجوالات",
        "set_shared_lexicon" to "الكلمات المشتركة",
        "set_status" to "تغيير حالة حساب",
        "start_trial" to "بدء تجربة",
        "trial_consumed" to "استهلاك التجربة",
        "upsert_profile" to "نشر ملف تطبيق رحلات",
        "engine_policy_draft" to "مسودة سياسة المحرك",
        "set_social_link" to "رابط تواصل",
        "announcement_publish" to "بث إعلان",
        "announcement_stop" to "إيقاف إعلان",
        "announcement_driver" to "إعلان لسائق",
        "renew_expired" to "تجديد كل الاشتراكات المنتهية",
        "journey_guide" to "إرشاد رحلة السائق",
        "driver_note_add" to "ملاحظة إدارة على سائق",
        "driver_note_pin" to "تثبيت ملاحظة أو تصنيفها",
        "support_claim" to "تولي محادثة دعم",
        "support_release" to "ترك محادثة دعم",
        "canned_reply_save" to "حفظ رد سريع",
        "canned_reply_delete" to "حذف رد سريع",
        "admin_set_role" to "تغيير صلاحيات مدير",
        "notification_schedule" to "جدولة إشعار",
        "notification_schedule_cancel" to "إلغاء إشعار مجدول",
        "announcement_schedule" to "جدولة إعلان",
        "export_audit" to "تصدير سجل التدقيق",
        "driver_note_delete" to "حذف ملاحظة إدارة",
        "admin_clear_file" to "حذف ملف",
        "admin_account_deleted" to "حذف حساب من الإدارة",
        "block_account" to "حظر شخص وجهاز",
        "unblock_account" to "رفع حظر",
        "blocked_identity_signed_in" to "دخول شخص محظور",
        "engine_policy_rollout" to "تجربة سياسة المحرك",
        "engine_policy_promote" to "اعتماد سياسة المحرك",
        "engine_autoheal" to "المحرك كتب ملف شاشة بنفسه",
        "phone_register" to "سجّل حسابًا برقم جواله",
        "phone_verified" to "تأكيد رقم الجوال",
        // «حسابي» serves itself (0096): the driver's own changes.
        "password_changed" to "غيّر السائق كلمة المرور",
        "name_changed" to "غيّر السائق اسمه",
        "phone_added" to "أضاف السائق رقم جواله",
        "phone_unverified" to "إلغاء تأكيد رقم الجوال",
        "phone_password_reset" to "رمز لكلمة مرور جديدة",
        "engine_policy_rollback" to "تراجع عن سياسة المحرك",
        "engine_policy_refused_told" to "جوالات ترفض سياسة المحرك المعتمدة",
        "pg_net_told" to "دوال الخادم لا تجيب",
        "rotate_internal_secrets" to "تجديد الأسرار الداخلية",
        "fingerprint_cap_hit" to "جوال أبلغ أكثر من 5 بصمات",
        "session_revoked" to "سائق أنهى جلسة دخول",
        "payment_refunded" to "استرداد تحويل",
        "health_told" to "تنبيه صحة الخادم",
        "referral_reversed" to "إلغاء مكافأة دعوة",
        "revoke_batch" to "إلغاء دفعة أكواد",
        "payment_cancelled" to "سائق ألغى طلب تحويل",
        "admin_sign_out" to "تسجيل خروج سائق",
        "change_driver_phone" to "تغيير رقم سائق",
        "unblock_digest" to "رفع حظر بصمة",
        "phone_password_reset_used" to "كلمة مرور جديدة برمز الإدارة",
        "seed_default_zones" to "المناطق الافتراضية الأولى",
        "set_global_zones" to "نشر مناطق الإدارة",
        "zone_policy_rollback" to "الرجوع إلى إصدار سابق من المناطق",
        "timing_autotune" to "تشغيل الضبط التلقائي للتوقيت أو إيقافه",
        "geocode_forget_driver" to "نسيان عناوين سائق من الذاكرة المشتركة",
        "geocode_purge_phones" to "تنظيف عناوين الهواتف الأحدث",
        "geocode_forget" to "نسيان عنوان محفوظ",
        "set_zone_limits" to "حدود المناطق",
        "set_zone_categories" to "تبويبات المناطق الجاهزة",
    )
    private val ACTIONS_EN = mapOf(
        "account_deleted" to "Account deleted",
        "accept_id_publish" to "Accept button published",
        "accept_id_withdraw" to "Accept button withdrawn",
        "add_admin" to "Administrator added",
        "admin_set_referral_code" to "Invite code changed",
        "device_bound" to "Device linked",
        "device_transferred" to "Moved to a new phone",
        "end_access" to "Access ended",
        "ensure_driver_profile" to "Driver profile created",
        "export_drivers" to "Drivers exported",
        "export_codes" to "Activation codes exported",
        "export_codes_page" to "Activation codes export page",
        "generate_codes" to "Codes generated",
        "payment_account_changed" to "Receiving account changed",
        "geocode_settings" to "Geocoding settings",
        "grant_days" to "Subscription extended",
        "lexicon_add" to "Word published",
        "lexicon_remove" to "Word withdrawn",
        "notify_segment" to "Group message",
        "payment_approved" to "Transfer approved",
        "payment_rejected" to "Transfer rejected",
        "payment_requested" to "Transfer submitted",
        "publish_app_update" to "Release published",
        "redeem" to "Code redeemed",
        "referral_claimed" to "Invite claimed",
        "referral_rejected" to "Invite rejected",
        "referral_rewarded" to "Invite rewarded",
        "register" to "Driver registered",
        "remove_admin" to "Administrator removed",
        "reset_device" to "Device unlinked",
        "revoke_code" to "Code revoked",
        "set_admin_whatsapp" to "Admin WhatsApp",
        "set_commercial_policy" to "Offer policy",
        "set_config" to "Setting changed",
        "set_driver_zone_limit" to "Driver zone limit",
        "set_payment_settings" to "Transfer settings",
        "set_places_enabled" to "Places switch",
        "set_road_alerts" to "Road alerts settings",
        "set_oem_setup_guide" to "Phone setup step",
        "set_maintenance" to "Maintenance notice",
        "set_feature_switch" to "Feature switch",
        "agent_application" to "Agent application", "agent_grant" to "Agency granted", "agent_status" to "Agent status", "agent_pct" to "Agent rate", "agent_settings" to "Agent settings",
        "agent_driver_paid" to "Agent driver paid", "agent_attach" to "Driver tied to agent", "agent_payout" to "Agent payout", "agent_payout_void" to "Agent payout voided",
        "golden_add" to "Golden sample", "golden_remove" to "Golden sample removed", "lexicon_rejected_fp" to "Words that made false offers refused",
        "learning_publish" to "Learned words published in a guarded policy",
        "referral_renewal_rewarded" to "Referral renewals reward",
        "referral_renewal_reversed" to "Referral renewals reward withdrawn",
        "remove_road_alert" to "Road alert removed",
        "create_road_alert" to "Road alert broadcast to a city",
        "set_geocode_share" to "Phones' address sharing",
        "set_shared_lexicon" to "Shared words",
        "set_status" to "Account status changed",
        "start_trial" to "Trial started",
        "trial_consumed" to "Trial used",
        "upsert_profile" to "Ride-app profile",
        "engine_policy_draft" to "Engine policy draft",
        "set_social_link" to "Social link",
        "announcement_publish" to "Announcement broadcast",
        "announcement_stop" to "Announcement stopped",
        "announcement_driver" to "Announcement to a driver",
        "renew_expired" to "Every expired subscription renewed",
        "journey_guide" to "Driver journey guidance",
        "driver_note_add" to "Administration note on a driver",
        "driver_note_pin" to "Note pinned or categorized",
        "support_claim" to "Support conversation taken",
        "support_release" to "Support conversation released",
        "canned_reply_save" to "Quick reply saved",
        "canned_reply_delete" to "Quick reply deleted",
        "admin_set_role" to "Administrator role changed",
        "notification_schedule" to "Notification scheduled",
        "notification_schedule_cancel" to "Scheduled notification cancelled",
        "announcement_schedule" to "Announcement scheduled",
        "export_audit" to "Audit log exported",
        "driver_note_delete" to "Administration note removed",
        "admin_clear_file" to "File deleted",
        "admin_account_deleted" to "Account deleted by the administration",
        "block_account" to "Person and device blocked",
        "unblock_account" to "Block lifted",
        "blocked_identity_signed_in" to "A blocked person signed in",
        "engine_policy_rollout" to "Engine policy trial",
        "engine_policy_promote" to "Engine policy made active",
        "engine_autoheal" to "The engine wrote a screen profile by itself",
        "phone_register" to "Registered with their phone number",
        "phone_verified" to "Phone number confirmed",
        "password_changed" to "The driver changed their password",
        "name_changed" to "The driver changed their name",
        "phone_added" to "The driver added their phone number",
        "phone_unverified" to "Phone number confirmation withdrawn",
        "phone_password_reset" to "Code for a new password",
        "engine_policy_rollback" to "Engine policy rolled back",
        "engine_policy_refused_told" to "Phones refuse the active engine policy",
        "pg_net_told" to "The server functions do not answer",
        "rotate_internal_secrets" to "Internal secrets renewed",
        "fingerprint_cap_hit" to "A phone reported more than 5 fingerprints",
        "session_revoked" to "A driver ended a sign-in",
        "payment_refunded" to "Transfer reversed",
        "health_told" to "Server health alert",
        "referral_reversed" to "Referral reward reversed",
        "revoke_batch" to "Code batch revoked",
        "payment_cancelled" to "A driver cancelled a transfer request",
        "admin_sign_out" to "Driver signed out",
        "change_driver_phone" to "Driver number changed",
        "unblock_digest" to "Digest block lifted",
        "phone_password_reset_used" to "New password by the administration code",
        "seed_default_zones" to "Default zones seeded",
        "set_global_zones" to "Administration zones published",
        "zone_policy_rollback" to "Zones restored to an earlier version",
        "timing_autotune" to "Timing tuning switched on or off",
        "geocode_forget_driver" to "A driver's addresses forgotten",
        "geocode_purge_phones" to "Newest phone addresses cleared",
        "geocode_forget" to "Stored address forgotten",
        "set_zone_limits" to "Zone limits",
        "set_zone_categories" to "Ready-zone tabs",
    )

    /** Every action the server writes to the audit log (AdminControlTest checks it against the migrations). */
    val KNOWN_ACTIONS: Set<String> get() = ACTIONS_AR.keys
}
