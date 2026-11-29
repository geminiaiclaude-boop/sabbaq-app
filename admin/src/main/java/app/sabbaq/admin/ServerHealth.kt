package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Duration
import java.time.Instant

/** One scheduled job on the server (pg_cron). */
data class ServerJob(val name: String, val active: Boolean, val lastRun: Instant?, val lastStatus: String?, val failed24h: Long, val lastError: String?,
    /** The cron schedule (0067 sends it): how late is late depends on it, as in private.cron_watch (0111, 0116). */
    val schedule: String? = null)

/** The server that runs the app (0067 admin_server_health). */
data class AdminServerHealth(
    val dbBytes: Long, val dbLimitBytes: Long,
    val storage: List<Triple<String, Long, Long>>, val storageLimitBytes: Long,
    val connections: Long, val maxConnections: Long, val cacheHitPct: Double?,
    val tables: List<Triple<String, Long, Long>>,
    val jobs: List<ServerJob>,
    val pushWaiting: Long, val pushStuck: Long, val pushSent24h: Long,
    /** The database's calls to the Edge functions in 24 hours (0136); null where the server does not say (before 0136). */
    val functionCalls24h: Long? = null, val functionErrors24h: Long = 0, val functionLastError: String? = null, val pushExpired24h: Long = 0,
    val telemetryRows: Long, val telemetryRows24h: Long, val telemetryOldest: Instant?,
    val accounts: Long, val sessions: Long,
    /** The self-repair (admin_autoheal_health, 0146): on, who writes, requests waiting and the oldest one's age; null before it. */
    val autoheal: Autoheal? = null,
) {
    data class Autoheal(val enabled: Boolean, val writer: String, val waiting: Long, val oldestHours: Long)
}

/**
 * «Database and server statistics» (owner, 2026-11-09): each measure with whether it is good, what it means and what to do,
 * as the app statistics do (AppStats.Measure), so the administration watches the server without opening Supabase.
 */
object ServerHealth {
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L

    fun parse(o: JsonObject): AdminServerHealth {
        fun triples(key: String, a: String, b: String, c: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { e ->
            val x = e as? JsonObject ?: return@mapNotNull null
            Triple(x.str(a) ?: return@mapNotNull null, x.long(b), x.long(c))
        }
        val push = o["push"] as? JsonObject ?: JsonObject(emptyMap())
        val tel = o["telemetry"] as? JsonObject ?: JsonObject(emptyMap())
        return AdminServerHealth(
            dbBytes = o.long("db_bytes"), dbLimitBytes = o.long("db_limit_bytes").takeIf { it > 0 } ?: (500L shl 20),
            storage = triples("storage", "bucket", "files", "bytes"), storageLimitBytes = o.long("storage_limit_bytes").takeIf { it > 0 } ?: (1L shl 30),
            connections = o.long("connections"), maxConnections = o.long("max_connections"),
            cacheHitPct = (o["cache_hit_pct"] as? JsonPrimitive)?.doubleOrNull ?: (o["cache_hit_pct"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull(),
            tables = triples("tables", "name", "bytes", "rows"),
            jobs = (o["cron"] as? JsonArray).orEmpty().mapNotNull { e ->
                val j = e as? JsonObject ?: return@mapNotNull null
                ServerJob(j.str("name") ?: return@mapNotNull null, (j["active"] as? JsonPrimitive)?.booleanOrNull != false,
                    j.instant("last_run"), j.str("last_status"), j.long("failed_24h"), j.str("last_error"), j.str("schedule"))
            },
            pushWaiting = push.long("waiting"), pushStuck = push.long("stuck"), pushSent24h = push.long("sent_24h"),
            pushExpired24h = push.long("expired_24h"),
            functionCalls24h = (o["functions"] as? JsonObject)?.takeIf { (it["available"] as? JsonPrimitive)?.booleanOrNull == true }?.long("calls_24h"),
            functionErrors24h = (o["functions"] as? JsonObject)?.long("errors_24h") ?: 0L,
            functionLastError = (o["functions"] as? JsonObject)?.str("last_error"),
            telemetryRows = tel.long("rows"), telemetryRows24h = tel.long("rows_24h"), telemetryOldest = tel.instant("oldest"),
            accounts = o.long("accounts"), sessions = o.long("sessions"),
        )
    }

    // Digits that do not follow the phone's language (audit 21 HIGH-06.5: «%.1f» wrote ٫ and Arabic-Indic digits).
    fun mb(bytes: Long): String = if (bytes >= 1L shl 30) String.format(java.util.Locale.ROOT, "%.1f GB", bytes / (1L shl 30).toDouble())
        else String.format(java.util.Locale.ROOT, "%.0f MB", bytes / (1L shl 20).toDouble())

    private fun pct(part: Long, whole: Long) = AdminMath.pct(part, whole) ?: 0

    /** The plan's limits named as they are: the free plan's only when the database limit is its 500 MB (HIGH-06.6). */
    fun freePlan(h: AdminServerHealth): Boolean = h.dbLimitBytes == (500L shl 20)

    fun autoheal(o: JsonObject): AdminServerHealth.Autoheal = AdminServerHealth.Autoheal(
        (o["enabled"] as? JsonPrimitive)?.booleanOrNull == true, o.str("writer") ?: "claude_code", o.long("waiting"), o.long("oldest_hours"))

    /** Days until the database limit at the telemetry's growth of the last 24 hours; null without the numbers. */
    fun runwayDays(h: AdminServerHealth): Long? {
        val table = h.tables.firstOrNull { it.first == "offer_telemetry_events" } ?: return null
        if (table.third <= 0 || h.telemetryRows24h <= 0) return null
        val perDay = table.second.toDouble() / table.third * h.telemetryRows24h
        val left = (h.dbLimitBytes - h.dbBytes).coerceAtLeast(0)
        return if (perDay <= 0) null else (left / perDay).toLong()
    }

    /** The jobs whose stop leaves the fleet unguarded or the database filling (0058, 0097, 0111). */
    val CRITICAL_JOBS = setOf("engine_policy_guard", "engine_policy_fastfail", "purge_offer_telemetry", "push_retry", "engine_autoheal", "cron_watch", "codes_expire", "scheduled_notifications")

    /** The measures, worst first among those that need attention. */
    /** How long a job may go without a run before it is late: cron_watch's own rule (0111 §4, 0116). */
    internal fun lateAfter(schedule: String?): Duration = when {
        schedule == null -> Duration.ofHours(26)
        schedule.startsWith("*/") || schedule.startsWith("* ") -> Duration.ofHours(1)
        Regex("^[0-9,]+ \\* ").containsMatchIn(schedule) -> Duration.ofHours(3)
        else -> Duration.ofDays(2)
    }

    /**
     * A job the server's own watch would report (review admin #31): no run for longer than its schedule allows, a run
     * «running» for over an hour, or a frequent job that never ran. The card agreed with nothing the alert said before.
     */
    internal fun late(j: ServerJob, now: Instant): Boolean {
        if (!j.active) return false
        val frequent = j.schedule?.let { it.startsWith("*/") || it.startsWith("* ") } == true
        val last = j.lastRun ?: return frequent
        if (j.lastStatus == "running") return Duration.between(last, now) > Duration.ofHours(1)
        return Duration.between(last, now) > lateAfter(j.schedule)
    }

    fun measures(h: AdminServerHealth, now: Instant = Instant.now()): List<AppStats.Measure> {
        val ar = LocaleManager.isArabic()
        fun t(a: String, e: String) = if (ar) a else e
        val out = ArrayList<AppStats.Measure>()
        fun m(name: String, value: String, health: AppStats.Health, meaning: String, action: String? = null) =
            AppStats.Measure(AppStats.Area.QUALITY, name, value, null, health, meaning, action, AppStats.Manage.NONE)

        val dbPct = pct(h.dbBytes, h.dbLimitBytes)
        out += m(t("حجم قاعدة البيانات", "Database size"), "${mb(h.dbBytes)} / ${mb(h.dbLimitBytes)} ($dbPct%)",
            when { dbPct >= 85 -> AppStats.Health.BAD; dbPct >= 65 -> AppStats.Health.WATCH; else -> AppStats.Health.GOOD },
            t("إذا امتلأت توقفت الكتابة: لا تسجيل ولا تليمتري ولا دعم.", "When full, writes stop: no sign-ups, telemetry or support."),
            t("قصّر مدة حفظ التليمتري، أو رقّ خطة Supabase.", "Shorten the telemetry retention, or upgrade the Supabase plan."))
        val files = h.storage.sumOf { it.third }
        val filesPct = pct(files, h.storageLimitBytes)
        out += m(t("مساحة الملفات", "File storage"), "${mb(files)} / ${mb(h.storageLimitBytes)} ($filesPct%)",
            when { filesPct >= 85 -> AppStats.Health.BAD; filesPct >= 65 -> AppStats.Health.WATCH; else -> AppStats.Health.GOOD },
            t("الإصدارات وخرائط المدن والإيصالات والدعم.", "Releases, city maps, receipts and support files."),
            t("احذف ملفات الإصدارات القديمة من حاوية releases.", "Delete old release files from the releases bucket."))
        val connPct = pct(h.connections, h.maxConnections)
        out += m(t("الاتصالات بالقاعدة", "Database connections"), "${h.connections} / ${h.maxConnections}",
            // No limit read is no data, not «good» at 0 % (HIGH-06.4).
            when { h.maxConnections <= 0 -> AppStats.Health.NO_DATA; connPct >= 85 -> AppStats.Health.BAD; connPct >= 65 -> AppStats.Health.WATCH; else -> AppStats.Health.GOOD },
            t("إن بلغت الحد رُفضت طلبات الجوالات.", "At the limit, the phones' requests are refused."),
            t("ارفع حجم الخادم في Supabase إن بقيت مرتفعة.", "Raise the Supabase compute size if it stays high."))
        h.cacheHitPct?.let { c ->
            out += m(t("القراءة من الذاكرة", "Reads from memory"), String.format(java.util.Locale.ROOT, "%.1f%%", c),
                if (c >= 99) AppStats.Health.GOOD else if (c >= 95) AppStats.Health.WATCH else AppStats.Health.BAD,
                t("كلما قلّت صار الخادم أبطأ.", "The lower, the slower the server."),
                t("ذاكرة الخادم صغيرة على البيانات: رقّ حجم الخادم.", "The server's memory is small for the data: upgrade the compute."))
        }
        val failing = h.jobs.filter { it.failed24h > 0 || it.lastStatus == "failed" }
        val late = h.jobs.filter { late(it, now) }
        // A job switched off never runs: it was counted «running» (HIGH-06.1). The guard, the purge and the push retry off
        // stop the fleet's safety, so they are bad; another one off is watched.
        val off = h.jobs.filter { !it.active }
        val offCritical = off.filter { it.name in CRITICAL_JOBS }
        val running = h.jobs.size - off.size
        out += m(t("المهام المجدولة", "Scheduled jobs"),
            if (failing.isEmpty() && late.isEmpty() && off.isEmpty()) t("$running تعمل", "$running running")
            else (failing + late).distinct().joinToString(" · ") { it.name } +
                (if (off.isNotEmpty()) (if (failing.isEmpty() && late.isEmpty()) "" else " · ") + t("موقوفة: ", "off: ") + off.joinToString("، ") { it.name } else ""),
            when { failing.isNotEmpty() || offCritical.isNotEmpty() -> AppStats.Health.BAD; late.isNotEmpty() || off.isNotEmpty() -> AppStats.Health.WATCH
                   h.jobs.isEmpty() -> AppStats.Health.NO_DATA; else -> AppStats.Health.GOOD },
            t("التعلم والحارس والإصلاح الذاتي والتنظيف وإعادة الإشعارات.", "Learning, the guard, self-repair, clean-up and push retries."),
            failing.firstOrNull()?.lastError?.let { t("آخر خطأ: $it", "Last error: $it") } ?: t("أرسل الخطأ إلى Claude Code.", "Send the error to Claude Code."))
        // What waits in the queue now is shown before it turns stuck (HIGH-06.2).
        out += m(t("الإشعارات الفورية", "Instant pushes"),
            t("${h.pushSent24h} أُرسلت في 24 ساعة · ${h.pushWaiting} تنتظر · ${h.pushStuck} عالقة", "${h.pushSent24h} sent in 24 h · ${h.pushWaiting} waiting · ${h.pushStuck} stuck"),
            if (h.pushStuck > 10) AppStats.Health.BAD else if (h.pushStuck > 0) AppStats.Health.WATCH else AppStats.Health.GOOD,
            t("العالقة لم تصل للجوالات منذ أكثر من 5 دقائق.", "Stuck ones have not reached the phones for over 5 minutes."),
            t("تحقق من دالة push-send ومفتاح Firebase.", "Check the push-send function and the Firebase key."))
        h.functionCalls24h?.let { calls ->
            out += m(t("دوال الخادم", "Server functions"),
                t("$calls نداء في 24 ساعة · ${h.functionErrors24h} فشل · ${h.pushExpired24h} إشعار انتهى بلا وصول",
                  "$calls calls in 24 h · ${h.functionErrors24h} failed · ${h.pushExpired24h} pushes expired unsent"),
                if (h.functionErrors24h >= 3 || h.pushExpired24h > 0) AppStats.Health.BAD else if (h.functionErrors24h > 0) AppStats.Health.WATCH else AppStats.Health.GOOD,
                t("نداءات قاعدة البيانات إلى push-send وengine-autoheal.", "The database's calls to push-send and engine-autoheal."),
                h.functionLastError?.let { t("آخر خطأ: $it — تحقق من نشر الدالة وأسرارها.", "Last error: $it — check the function's deployment and secrets.") }
                    ?: t("لا شيء يُفعل.", "Nothing to do."))
        }
        // The self-repair: off, or requests that wait days for a profile, are said here too (HIGH-06.3).
        h.autoheal?.let { a ->
            out += m(t("الإصلاح الذاتي", "Self-repair"),
                (if (a.enabled) t("يعمل", "on") else t("موقوف", "off")) + " · " + (if (a.writer == "edge") t("الكاتب: الدالة", "writer: the function") else t("الكاتب: Claude Code", "writer: Claude Code")) +
                    " · " + t("${a.waiting} طلب ينتظر", "${a.waiting} waiting") + (if (a.waiting > 0) t("، أقدمها ${a.oldestHours} ساعة", ", oldest ${a.oldestHours} h") else ""),
                when { !a.enabled -> AppStats.Health.WATCH; a.waiting > 0 && a.oldestHours >= 24 -> AppStats.Health.BAD; a.waiting > 0 -> AppStats.Health.WATCH; else -> AppStats.Health.GOOD },
                t("نسخة تطبيق رحلات لا تُقرأ تنتظر ملف شاشة.", "A ride-app version that is not read waits for a screen profile."),
                t("انسخ طلب الإصلاح من «إصلاح المحرك الذاتي» وأرسله إلى Claude Code.", "Copy the repair request from «Engine self-repair» and send it to Claude Code."))
        }
        // How long the database lasts at today's growth (§8.7): the telemetry rows of a day times its row size; the purge
        // keeps it flat once it reaches its retention, so this is the fastest it can fill.
        runwayDays(h)?.let { days ->
            out += m(t("المدة قبل امتلاء القاعدة", "Before the database fills"), t("نحو $days يومًا بنمو اليوم", "about $days days at today's growth"),
                when { days < 14 -> AppStats.Health.BAD; days < 45 -> AppStats.Health.WATCH; else -> AppStats.Health.GOOD },
                t("محسوبة من صفوف التليمتري في آخر 24 ساعة وحجم الصف.", "Worked out from the last 24 hours' telemetry rows and the row size."),
                t("قصّر مدة حفظ التليمتري أو رقّ الخطة قبل ذلك.", "Shorten the telemetry retention or upgrade the plan before then."))
        }
        val oldestDays = h.telemetryOldest?.let { Duration.between(it, now).toDays() }
        out += m(t("التليمتري", "Telemetry"),
            t("${h.telemetryRows} صف · ${h.telemetryRows24h} في 24 ساعة", "${h.telemetryRows} rows · ${h.telemetryRows24h} in 24 h"),
            if (oldestDays != null && oldestDays > 45) AppStats.Health.WATCH else AppStats.Health.GOOD,
            t("أقدم صف عمره ${oldestDays ?: 0} يومًا؛ التنظيف اليومي يحذف القديم.", "The oldest row is ${oldestDays ?: 0} days old; the daily clean-up removes old rows."),
            t("مهمة purge_offer_telemetry لا تحذف: راجع المهام.", "purge_offer_telemetry is not deleting: check the jobs."))
        return out
    }
}
