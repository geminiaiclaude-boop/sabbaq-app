package app.sabbaq.ui.admin

import app.sabbaq.LocaleManager

/**
 * An administrator's role (0124): «full» sees the whole panel; «support» the drivers, support and diagnosis;
 * «payments» the drivers and the money. The server decides every call (public.is_admin with the role's functions);
 * the panel only shows what the role can use, so a limited administrator is not offered pages the server refuses.
 */
object AdminRoles {
    const val FULL = "full"
    const val SUPPORT = "support"
    const val PAYMENTS = "payments"
    val ALL = listOf(FULL, SUPPORT, PAYMENTS)

    /** A role this panel does not know (a newer server's), or none in the answer: nothing opens but the home page (audit
     * 18 H1: it was full). Production answers a role since 0124 (2026-11-22), so a missing one fails closed (Gemini 279
     * #179). */
    const val UNKNOWN = "unknown"

    fun of(wire: String?): String = when {
        wire == null -> UNKNOWN
        wire in ALL -> wire
        else -> UNKNOWN
    }

    /**
     * What a limited role may call: the server's private.admin_role_functions (0124, 0128), the same names
     * (AuditReport05Test compares them with the migrations). A button is shown only if its role may call it
     * (audit 05 H-06: buttons the server refused with 403, in the drivers' page above all).
     */
    val FUNCTIONS: Map<String, Set<String>> = mapOf(
        SUPPORT to setOf(
            "is_admin", "admin_session_status", "admin_home", "admin_driver_list", "admin_driver_detail", "admin_driver_journey",
            "admin_driver_journeys", "admin_journey_contact", "admin_journey_guide", "admin_driver_notes",
            "admin_add_driver_note", "admin_delete_driver_note", "admin_support_inbox", "admin_support_older", "admin_support_react",
            "admin_support_reply", "admin_support_set_status", "admin_support_thread", "admin_support_threads",
            "admin_offer_telemetry_for_driver", "admin_login_health", "admin_announce_to_driver",
            "admin_driver_zone_limit", "admin_offer_telemetry", "admin_offer_telemetry_overview", "admin_clear_file",
            "admin_sign_out_driver", "admin_linked_accounts",
            "admin_support_presence", "admin_support_claim", "admin_canned_replies", "admin_driver_timeline", "admin_set_note_pin",
            "admin_overview_by_app", "admin_driver_integrity",
        ),
        PAYMENTS to setOf(
            "is_admin", "admin_session_status", "admin_home", "admin_driver_list", "admin_driver_detail", "admin_driver_notes",
            "admin_add_driver_note", "admin_delete_driver_note", "admin_payment_requests", "admin_review_payment",
            "admin_revenue_report", "admin_code_stats", "admin_generate_codes", "admin_export_codes", "admin_revoke_code",
            "admin_grant_days", "admin_clear_file", "admin_list_codes", "admin_linked_accounts",
            "admin_refund_payment", "admin_revoke_batch", "admin_payment_requests_page", "admin_fraud_signals",
            "admin_driver_timeline", "admin_set_note_pin",
            "admin_payments_reconcile", "admin_code_batches", "admin_export_batch",
            // The marketing agents (0210); their settings and a payment recorded by hand stay a full administrator's.
            "admin_agents", "admin_agent_grant", "admin_agent_set_status", "admin_agent_set_pct", "admin_agent_detail",
            "admin_agent_driver_paid", "admin_agent_attach", "admin_agent_payout", "admin_agent_payout_void",
            "admin_agent_applications", "admin_agent_application_decide",
        ),
    )

    /** One thing a button does, by the server functions it needs. */
    enum class Ability(vararg val functions: String) {
        EXPORT_DRIVERS("admin_export_drivers_page"),
        RENEW_EXPIRED("admin_renew_expired"),
        PHONE("admin_verify_phone", "admin_password_reset_code"),
        REFERRAL_CODE("admin_set_referral_code"),
        ZONE_LIMIT("admin_driver_zone_limit", "admin_set_driver_zone_limit"),
        RESET_DEVICE("admin_reset_device"),
        GRANT_DAYS("admin_grant_days"),
        ACCOUNT("admin_set_status", "admin_end_access", "admin_block_account", "admin_unblock_account",
            "admin_account_deletion_check", "admin_delete_account"),
        JOURNEY("admin_driver_journey"),
        ANNOUNCE_DRIVER("admin_announce_to_driver"),
        REVENUE("admin_revenue_report"),
        FILE_CLEANUP("admin_support_orphans", "admin_receipt_orphans"),
        SIGN_OUT("admin_sign_out_driver"),
        LINKED_ACCOUNTS("admin_linked_accounts"),
        DEVICE_INTEGRITY("admin_driver_integrity"),
        REVOKE_BATCH("admin_revoke_batch"),
    }

    fun can(role: String, ability: Ability): Boolean =
        role == FULL || FUNCTIONS[role].orEmpty().containsAll(ability.functions.toList())

    /** Whether a home-page line or tile leads somewhere this role can open (it bounced back to the home page before). */
    internal fun reaches(role: String, target: HomeTarget): Boolean {
        val sections = sections(role)
        return when (target) {
            is HomeTarget.Drivers -> AdminSection.DRIVERS in sections
            HomeTarget.PaymentRequests -> AdminSection.PAYMENTS in sections && PaymentsPart.REQUESTS in paymentsParts(role)
            HomeTarget.Revenue -> AdminSection.PAYMENTS in sections && PaymentsPart.REVENUE in paymentsParts(role)
            HomeTarget.Agents -> AdminSection.PAYMENTS in sections && PaymentsPart.AGENTS in paymentsParts(role)
            HomeTarget.Codes -> AdminSection.PAYMENTS in sections && PaymentsPart.CODES in paymentsParts(role)
            HomeTarget.Support -> AdminSection.COMMS in sections && CommsPart.SUPPORT in commsParts(role)
            HomeTarget.GroupMessage -> AdminSection.COMMS in sections && CommsPart.NOTIFICATIONS in commsParts(role)
            HomeTarget.Learning, HomeTarget.Engine, HomeTarget.Releases -> AdminSection.SETTINGS in sections
            HomeTarget.LoginProblems -> AdminSection.DIAGNOSIS in sections
            HomeTarget.Journey -> AdminSection.STATS in sections || AdminSection.DRIVERS in sections && can(role, Ability.JOURNEY)
            is HomeTarget.SupportId -> AdminSection.DIAGNOSIS in sections
            is HomeTarget.StatsCard -> AdminSection.STATS in sections
            HomeTarget.StuckDrivers -> AdminSection.DRIVERS in sections && can(role, Ability.JOURNEY)
        }
    }

    /** A driver's diagnosis, chat or notification opens only in a section this role has. */
    fun diagnoses(role: String) = AdminSection.DIAGNOSIS in sections(role)
    fun messages(role: String) = AdminSection.COMMS in sections(role) && CommsPart.SUPPORT in commsParts(role)
    fun notifies(role: String) = AdminSection.COMMS in sections(role) && CommsPart.NOTIFICATIONS in commsParts(role)

    fun sections(role: String): List<AdminSection> = when (role) {
        SUPPORT -> listOf(AdminSection.HOME, AdminSection.DRIVERS, AdminSection.COMMS, AdminSection.DIAGNOSIS)
        PAYMENTS -> listOf(AdminSection.HOME, AdminSection.DRIVERS, AdminSection.PAYMENTS)
        FULL -> AdminSection.entries
        else -> listOf(AdminSection.HOME)
    }

    // Road alerts (0149) are a full administrator's: their functions are in no limited role's list.
    fun commsParts(role: String): List<CommsPart> = if (role == SUPPORT) listOf(CommsPart.SUPPORT)
        else CommsPart.entries.filter { it != CommsPart.ROAD_ALERTS || role == FULL }

    /** The bank details stay with a full administrator. */
    fun paymentsParts(role: String): List<PaymentsPart> =
        if (role == PAYMENTS) listOf(PaymentsPart.REQUESTS, PaymentsPart.REVENUE, PaymentsPart.CODES, PaymentsPart.AGENTS) else PaymentsPart.entries

    fun label(role: String): String {
        val ar = LocaleManager.isArabic()
        return when (role) {
            SUPPORT -> if (ar) "الدعم" else "Support"
            PAYMENTS -> if (ar) "المدفوعات" else "Payments"
            FULL -> if (ar) "كاملة" else "Full"
            else -> if (ar) "دور غير معروف لهذه النسخة" else "A role this version does not know"
        }
    }

    fun describe(role: String): String {
        val ar = LocaleManager.isArabic()
        return when (role) {
            SUPPORT -> if (ar) "السائقون ورحلتهم وملاحظاتهم، والدعم، وتشخيص الشكاوى." else "Drivers, their journey and notes, support and complaint diagnosis."
            PAYMENTS -> if (ar) "السائقون، وطلبات التحويل، والإيرادات، وأكواد التفعيل، وتمديد الأيام." else "Drivers, transfer requests, revenue, activation codes and extra days."
            FULL -> if (ar) "كل اللوحة." else "The whole panel."
            else -> if (ar) "الصفحة الرئيسية فقط." else "The home page only."
        }
    }
}
