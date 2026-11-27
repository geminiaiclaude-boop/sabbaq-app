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
)

/**
 * «Database and server statistics» (owner, 2026-11-09): each measure with whether it is good, what it means and what to do,
 * as the app statistics do (AppStats.Measure), so the administration watches the server without opening Supabase.
 */
object ServerHealth {
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.instant(k: String) = str(k)?.let { s ->
        runCatching { java.time.OffsetDateTime.parse(s).toInstant() }.getOrNull() ?: runCatching { Instant.parse(s) }.getOrNull()
    }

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

    fun mb(bytes: Long): String = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "%.0f MB".format(bytes / (1L shl 20).toDouble())

    private fun pct(part: Long, whole: Long) = if (whole > 0) (part * 100 / whole).toInt() else 0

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
            when { connPct >= 85 -> AppStats.Health.BAD; connPct >= 65 -> AppStats.Health.WATCH; else -> AppStats.Health.GOOD },
            t("إن بلغت الحد رُفضت طلبات الجوالات.", "At the limit, the phones' requests are refused."),
            t("ارفع حجم الخادم في Supabase إن بقيت مرتفعة.", "Raise the Supabase compute size if it stays high."))
        h.cacheHitPct?.let { c ->
            out += m(t("القراءة من الذاكرة", "Reads from memory"), "%.1f%%".format(c),
                if (c >= 99) AppStats.Health.GOOD else if (c >= 95) AppStats.Health.WATCH else AppStats.Health.BAD,
                t("كلما قلّت صار الخادم أبطأ.", "The lower, the slower the server."),
                t("ذاكرة الخادم صغيرة على البيانات: رقّ حجم الخادم.", "The server's memory is small for the data: upgrade the compute."))
        }
        val failing = h.jobs.filter { it.failed24h > 0 || it.lastStatus == "failed" }
        val late = h.jobs.filter { late(it, now) }
        out += m(t("المهام المجدولة", "Scheduled jobs"),
            if (failing.isEmpty() && late.isEmpty()) t("${h.jobs.size} تعمل", "${h.jobs.size} running")
            else (failing + late).distinct().joinToString(" · ") { it.name },
            when { failing.isNotEmpty() -> AppStats.Health.BAD; late.isNotEmpty() -> AppStats.Health.WATCH; h.jobs.isEmpty() -> AppStats.Health.NO_DATA; else -> AppStats.Health.GOOD },
            t("التعلم والحارس والإصلاح الذاتي والتنظيف وإعادة الإشعارات.", "Learning, the guard, self-repair, clean-up and push retries."),
            failing.firstOrNull()?.lastError?.let { t("آخر خطأ: $it", "Last error: $it") } ?: t("أرسل الخطأ إلى Claude Code.", "Send the error to Claude Code."))
        out += m(t("الإشعارات الفورية", "Instant pushes"),
            t("${h.pushSent24h} أُرسلت في 24 ساعة · ${h.pushStuck} عالقة", "${h.pushSent24h} sent in 24 h · ${h.pushStuck} stuck"),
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
        val oldestDays = h.telemetryOldest?.let { Duration.between(it, now).toDays() }
        out += m(t("التليمتري", "Telemetry"),
            t("${h.telemetryRows} صف · ${h.telemetryRows24h} في 24 ساعة", "${h.telemetryRows} rows · ${h.telemetryRows24h} in 24 h"),
            if (oldestDays != null && oldestDays > 45) AppStats.Health.WATCH else AppStats.Health.GOOD,
            t("أقدم صف عمره ${oldestDays ?: 0} يومًا؛ التنظيف اليومي يحذف القديم.", "The oldest row is ${oldestDays ?: 0} days old; the daily clean-up removes old rows."),
            t("مهمة purge_offer_telemetry لا تحذف: راجع المهام.", "purge_offer_telemetry is not deleting: check the jobs."))
        return out
    }
}
