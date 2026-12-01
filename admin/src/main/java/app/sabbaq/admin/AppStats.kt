package app.sabbaq.admin

import app.sabbaq.LocaleManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One period of the fleet's telemetry (`admin_app_stats`, 0056). */
data class StatsPeriod(
    val devices: Long = 0, val monitoring: Long = 0, val offers: Long = 0, val matched: Long = 0, val rejected: Long = 0,
    val taps: Long = 0, val confirmed: Long = 0, val unconfirmed: Long = 0, val readMisses: Long = 0,
    val crashes: Long = 0, val kills: Long = 0, val freezes: Long = 0, val tapP50: Long? = null, val tapP90: Long? = null,
)

data class StatsDay(val day: String, val period: StatsPeriod)

data class AdminAppStats(
    val days: Int, val current: StatsPeriod, val previous: StatsPeriod, val daily: List<StatsDay>,
    val versions: List<Pair<String, Long>>, val newMembers: Long, val newMembersBefore: Long, val subscribed: Long, val trial: Long,
    val loginFailures: Long, val loginFailuresBefore: Long,
    /** Each ride-app version's taps and confirmations over 48 hours. */
    val rideVersions: List<RideVersion> = emptyList(),
    /** Each screen profile's outcomes on the phones (schema 5). */
    val profiles: List<ProfileOutcome> = emptyList(),
    /** The period's successful sign-ins (admin_sign_ins, 0146); null before it. */
    val signIns: Long? = null,
    /** Each profile's newest mode on the phones (admin_profile_latest, 0146): live, block or shadow. */
    val profileNow: Map<String, String> = emptyMap(),
    /** Each Sabbaq build's efficiency in the period (0080); empty from a server before it. */
    val byVersion: List<VersionEfficiency> = emptyList(),
    /** The build this answer counts alone (0093), or null for the whole fleet. */
    val version: String? = null,
    /** The period's builds, for the tabs (0093); empty from a server before it. */
    val builds: List<StatsBuild> = emptyList(),
    /** Whether the period before has any telemetry (of this build, on a build's tab). */
    val hasPrevious: Boolean = true,
)

/** One Sabbaq build of the period, a tab of «الإحصائيات» (0093). */
data class StatsBuild(val version: String, val running: Boolean, val devices: Long)

/**
 * The tabs of «الإحصائيات» (owner, 2026-11-17): one per Sabbaq build, newest running first, and the fleet's own. A
 * build's numbers are never added to another's.
 */
object StatsTabs {
    /** The fleet's tab: what carries no build, and each build on its own line. */
    const val FLEET = "*"

    /** The build a tab asks the server for; null for the fleet (and before a tab is chosen). */
    fun asked(tab: String): String? = tab.takeIf { it.isNotEmpty() && it != FLEET }

    /** The tab to show once the period's builds are known: the one chosen if it is still there, else the first build. */
    fun next(tab: String, builds: List<StatsBuild>): String = when {
        builds.isEmpty() -> FLEET
        tab == FLEET -> FLEET
        builds.any { it.version == tab } -> tab
        else -> builds.first().version
    }
}

/** One Sabbaq build in the period: [running] when the forced update has not stopped it (0080). */
data class VersionEfficiency(
    val version: String, val running: Boolean, val devices: Long, val offers: Long, val readMisses: Long,
    val taps: Long, val confirmed: Long, val tapP50: Long?,
)

/** One step the engine took by itself (0058). */
data class AutohealStep(val at: java.time.Instant?, val provider: String, val version: String, val stage: String, val policy: Int?, val detail: String?) {
    /** The step in words. */
    val label: String get() = if (LocaleManager.isArabic()) when (stage) {
        "requested" -> "رصد مشكلة وطلب ملف شاشة"
        "waiting" -> "ينتظر Claude Code: انسخ الطلب وأرسله"
        "shadow" -> "كتب ملف شاشة ويجرّبه في الظل"
        "live" -> "فعّل الملف بعد أن طابق"
        "approved" -> "اعتمد الإصلاح لكل الجوالات"
        "dropped" -> "ألغى ملفًا لم يثبت"
        "invalid" -> "رفض ملفًا لم يجتز الفحص"
        "no_key" -> "لا يوجد مفتاح Anthropic في أسرار الخادم"
        "no_samples" -> "لا توجد عيّنات شاشة لهذه النسخة بعد"
        "model_failed" -> "تعذر على النموذج كتابة الملف"
        "notif_waiting" -> "مسار القبول من الإشعار يحتاج إصلاحًا: انسخ الطلب وأرسله"
        "resolved" -> "تعافت النسخة: لم يُطلب إصلاحها مرة أخرى"
        "samples_failed" -> "تعذر قراءة عيّنات الشاشة"
        "replay_failed" -> "تعذر تجربة الملف على العيّنات"
        "submit_failed" -> "تعذر نشر الملف في الظل"
        else -> stage
    } else when (stage) {
        "requested" -> "Found a problem and asked for a profile"
        "waiting" -> "Waiting for Claude Code: copy the request and send it"
        "shadow" -> "Wrote a profile, trying it in shadow"
        "live" -> "Turned the profile on after it agreed"
        "approved" -> "Approved the fix for every phone"
        "dropped" -> "Dropped a profile that did not hold"
        "invalid" -> "Refused a profile that failed the check"
        "no_key" -> "No Anthropic key in the server's secrets"
        "no_samples" -> "No screen samples for this version yet"
        "model_failed" -> "The model could not write the profile"
        "notif_waiting" -> "The notification accept path needs a repair: copy the request and send it"
        "resolved" -> "The version healed: no repair asked again"
        "samples_failed" -> "The screen samples could not be read"
        "replay_failed" -> "The profile could not be tried on the samples"
        "submit_failed" -> "The profile could not be published in shadow"
        else -> stage
    }
}

/** The message the owner sends to Claude Code for a waiting repair (.claude/skills/engine-repair). */
/**
 * The ride-app versions that need a hand now (§8.3): accepting under the bad bar, or not read at all, newest first; with
 * whether each is new (first seen in 48 hours). What the stats page puts at its top with block, samples and repair.
 */
object RideAppRadar {
    data class Alert(val provider: String, val version: String, val fresh: Boolean, val confirmPct: Int?, val notRead: Boolean, val drivers: Long)

    fun alerts(versions: List<RideVersion>, now: java.time.Instant = java.time.Instant.now()): List<Alert> = versions.mapNotNull { v ->
        val rate = AdminMath.pct(v.confirmed, v.taps)
        val notRead = v.taps < AdminMath.MIN_TAPS && v.readMisses > 0 && v.offers * 4 < v.readMisses
        val weak = rate != null && v.taps >= AdminMath.MIN_TAPS && rate < AdminMath.CONFIRM_BAD
        if (!notRead && !weak) return@mapNotNull null
        Alert(v.provider, v.version, v.firstSeen?.isAfter(now.minusSeconds(48 * 3600L)) == true, rate, notRead, v.drivers)
    }.sortedWith(compareByDescending<Alert> { it.fresh }.thenByDescending { it.drivers })
}

/** The notification path's way per Jeeny version (admin_notification_funnel, 0146; §8.5). */
data class NotifOutcome(val version: String, val outcome: String, val n: Long, val drivers: Long)

object NotificationFunnel {
    /** The steps in the order the path takes them, with their words. */
    val STEPS = listOf("notif_offer", "notif_window", "notif_accept", "notif_confirmed", "notif_unconfirmed", "notif_accept_failed", "notif_miss")

    fun label(outcome: String): String = if (LocaleManager.isArabic()) when (outcome) {
        "notif_offer" -> "عروض من الإشعار"; "notif_window" -> "تُركت للنافذة"; "notif_accept" -> "أُرسل القبول"
        "notif_confirmed" -> "تأكد"; "notif_unconfirmed" -> "لم يتأكد"; "notif_accept_failed" -> "فشل الإرسال"; "notif_miss" -> "لم يُقرأ"
        else -> outcome
    } else when (outcome) {
        "notif_offer" -> "Offers from the notification"; "notif_window" -> "Left to the window"; "notif_accept" -> "Accept sent"
        "notif_confirmed" -> "Confirmed"; "notif_unconfirmed" -> "Not confirmed"; "notif_accept_failed" -> "Send failed"; "notif_miss" -> "Not read"
        else -> outcome
    }

    /** One line per Jeeny version: each step's count, and the confirmed share of the accepts sent. */
    fun lines(rows: List<NotifOutcome>): List<Pair<String, String>> = rows.groupBy { it.version }.map { (v, outs) ->
        fun n(o: String) = outs.filter { it.outcome == o }.sumOf { it.n }
        v to (STEPS.filter { n(it) > 0 }.joinToString(" · ") { "${label(it)} ${n(it)}" } +
            (AdminMath.pct(n("notif_confirmed"), n("notif_accept"))?.let { " · ${if (LocaleManager.isArabic()) "تأكد" else "confirmed"} $it%" } ?: ""))
    }
}

object EngineRepairRequest {
    /** Waiting requests: the newest step of each ride-app version is still «waiting». */
    fun waiting(steps: List<AutohealStep>): List<AutohealStep> =
        // The notification path's watch (0101) is its own: its step never hides a waiting screen repair of the same version.
        steps.groupBy { Triple(it.provider, it.version, it.stage == NOTIFICATION) }.values
            .mapNotNull { it.maxByOrNull { s -> s.at ?: java.time.Instant.EPOCH } }.filter { it.stage == "waiting" || it.stage == NOTIFICATION }

    fun text(step: AutohealStep): String =
        if (step.stage == NOTIFICATION)
            "إصلاح محرك سبّاق (إشعار): ${step.provider} ${step.version} — طلب من الإصلاح الذاتي (${step.detail.orEmpty()}). " +
                "نفّذ قسم «طلب الإشعار» في .claude/skills/engine-repair/SKILL.md في مستودع سبّاق على الفرع الحالي."
        else "إصلاح محرك سبّاق: ${step.provider} ${step.version} — طلب من الإصلاح الذاتي (${step.detail.orEmpty()}). " +
            "نفّذ .claude/skills/engine-repair/SKILL.md في مستودع سبّاق على الفرع الحالي."

    /** The notification path's waiting step (0101). */
    const val NOTIFICATION = "notif_waiting"
}

data class RideVersion(val provider: String, val version: String, val drivers: Long, val taps: Long, val confirmed: Long, val firstSeen: java.time.Instant?,
                       /** Its offers read and failed reads (0131); 0 from a server before it. */
                       val offers: Long = 0, val readMisses: Long = 0)

data class ProfileOutcome(val id: String, val outcome: String, val count: Long, val drivers: Long)

/**
 * The statistics layer's judgement (owner, 2026-11-08): each measure of performance, efficiency or quality, its
 * value now and the period before, whether it is good, and where in the administration it is managed. Thresholds
 * are the engine's own standards (tap within 150 ms, nine in ten offers read, eight in ten taps confirmed).
 */
object AppStats {
    enum class Area { PERFORMANCE, EFFICIENCY, QUALITY, RIDE_APPS, GROWTH }
    enum class Health { GOOD, WATCH, BAD, NO_DATA }

    /** Where the administration acts on a measure. */
    enum class Manage { ENGINE, RELEASES, DEVICE_READINESS, LOGIN, DRIVERS, LEARNING, NONE }

    data class Measure(
        val area: Area, val name: String, val value: String, val before: String?, val health: Health, val meaning: String,
        val action: String?, val manage: Manage,
    )

    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

    fun parse(o: JsonObject): AdminAppStats {
        fun period(p: JsonObject?) = StatsPeriod(
            p.l("devices"), p.l("monitoring"), p.l("offers"), p.l("matched"), p.l("rejected"), p.l("taps"), p.l("confirmed"),
            p.l("unconfirmed"), p.l("read_misses"), p.l("crashes"), p.l("kills"), p.l("freezes"),
            p?.int("tap_p50")?.toLong(), p?.int("tap_p90")?.toLong())
        val m = o["members"] as? JsonObject
        val lf = o["login_failures"] as? JsonObject
        return AdminAppStats(
            days = o.int("days") ?: 7, current = period(o["current"] as? JsonObject), previous = period(o["previous"] as? JsonObject),
            daily = (o["daily"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let { StatsDay(it.str("day") ?: return@mapNotNull null, period(it)) } },
            versions = (o["versions"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let { (it.str("app_version") ?: return@mapNotNull null) to it.l("devices") } },
            newMembers = m.l("new"), newMembersBefore = m.l("new_before"), subscribed = m.l("subscribed"), trial = m.l("trial"),
            loginFailures = lf.l("current"), loginFailuresBefore = lf.l("previous"),
            rideVersions = (o["ride_versions"] as? JsonArray).orEmpty().mapNotNull { e ->
                val r = e as? JsonObject ?: return@mapNotNull null
                RideVersion(r.str("provider") ?: return@mapNotNull null, r.str("target_app_version") ?: return@mapNotNull null,
                    r.l("drivers"), r.l("taps"), r.l("confirmed"), r.instant("first_seen"), r.l("offers"), r.l("read_misses"))
            },
            profiles = (o["profiles"] as? JsonArray).orEmpty().mapNotNull { e ->
                val r = e as? JsonObject ?: return@mapNotNull null
                ProfileOutcome(r.str("id") ?: return@mapNotNull null, r.str("outcome").orEmpty(), r.l("n"), r.l("drivers"))
            },
            byVersion = (o["by_version"] as? JsonArray).orEmpty().mapNotNull { e ->
                val r = e as? JsonObject ?: return@mapNotNull null
                VersionEfficiency(r.str("app_version") ?: return@mapNotNull null, r.bool("running") != false, r.l("devices"),
                    r.l("offers"), r.l("read_misses"), r.l("taps"), r.l("confirmed"), r.int("tap_p50")?.toLong())
            },
            version = o.str("version"),
            builds = builds(o["builds"] as? JsonArray),
            hasPrevious = o["previous"] is JsonObject,
        )
    }

    private fun JsonObject?.l(key: String): Long = this?.long(key) ?: 0L

    /** The period's builds as admin_app_stats and admin_stats_builds (0146) list them. */
    fun builds(a: JsonArray?): List<StatsBuild> = a.orEmpty().mapNotNull { e ->
        val r = e as? JsonObject ?: return@mapNotNull null
        StatsBuild(r.str("app_version") ?: return@mapNotNull null, r.bool("running") != false, r.l("devices"))
    }

    // Rounded and kept within 0–100, as every card (audit 21 HIGH-05.1).
    private fun pct(part: Long, whole: Long): Int? = AdminMath.pct(part, whole)

    private fun pctText(v: Int?) = v?.let { "$it%" } ?: "—"

    /**
     * A rate with its 95% Wilson range while the count is small (audit 11 UPG-12): «60%» on five taps read as a
     * verdict, and v3 was withdrawn on it (2026-11-17; the guard's own rule is this range). From 30 the rate alone.
     */
    internal fun pctRange(part: Long, whole: Long): String {
        val v = pct(part, whole) ?: return "—"
        if (whole >= RANGE_UNTIL) return "$v%"
        val n = whole.toDouble(); val p = part / n; val z = 1.96; val z2 = z * z
        val centre = (p + z2 / (2 * n)) / (1 + z2 / n)
        val half = z * kotlin.math.sqrt(p * (1 - p) / n + z2 / (4 * n * n)) / (1 + z2 / n)
        val low = kotlin.math.floor((centre - half).coerceAtLeast(0.0) * 100).toInt()
        val high = kotlin.math.ceil((centre + half).coerceAtMost(1.0) * 100).toInt()
        return "$v% ($low–$high%)"
    }

    private const val RANGE_UNTIL = 30L

    /**
     * The measures of one tab (owner, 2026-11-17: «لا تخلط بين إحصائيات النسخ»): a build's own ([AdminAppStats.version]),
     * the fleet's facts that carry no build when the server lists the builds, or, from a server before 0093, everything.
     */
    fun measures(s: AdminAppStats): List<Measure> = when {
        s.version != null -> buildMeasures(s)
        s.builds.isNotEmpty() -> fleetMeasures(s)
        else -> legacyMeasures(s)
    }

    /** One build: its speed, reading, accepts, stability and ride apps, against the same build the period before. */
    private fun buildMeasures(s: AdminAppStats): List<Measure> {
        val c = s.current; val p = s.previous
        val list = mutableListOf<Measure>()
        list += performance(s)
        val read = pct(c.offers, c.offers + c.readMisses)
        list += Measure(Area.EFFICIENCY, t("نسبة قراءة الطلبات", "Offers read"), pctText(read), pctText(pct(p.offers, p.offers + p.readMisses)),
            readHealth(read),
            t("من كل الطلبات التي ظهرت لسائقي هذه النسخة، كم قرأ سبّاق كاملًا (${c.readMisses} فاتت قراءتها).", "Of all offers shown to this build's drivers, how many Sabbaq read fully (${c.readMisses} missed)."),
            t("راجع «عيّنات الشاشات» و«التعلم»، أو أضف كلمات من «المحرك عن بعد».", "Review the screen samples and learning, or add words in the remote engine."), Manage.LEARNING)
        val confirm = pct(c.confirmed, c.taps)
        list += Measure(Area.EFFICIENCY, t("نسبة القبول المؤكد", "Accepts confirmed"), pctRange(c.confirmed, c.taps), pctRange(p.confirmed, p.taps),
            confirmHealth(confirm, c.taps),
            t("من كل نقرة قبول في هذه النسخة، كم انتهت برحلة فعلًا (${c.confirmed} من ${c.taps}). الباقي سبقه سائق آخر أو لم تقع النقرة.", "Of every accept tap on this build, how many became a trip (${c.confirmed} of ${c.taps}). The rest were taken by another driver or missed."),
            t("راجع «إعادة النقر» في المحرك عن بعد.", "Review «tap again» in the remote engine."), Manage.ENGINE)
        list += offersSeen(s)
        list += quality(s)
        list += rideApps(s)
        list += activeDevices(s)
        // A new build has no period before: no «before» line rather than the other builds' numbers or a false zero.
        return if (s.hasPrevious) list else list.map { it.copy(before = null) }
    }

    /** The fleet's tab: each build on its own line, never added together, and what carries no build. */
    private fun fleetMeasures(s: AdminAppStats): List<Measure> =
        perBuild(s) + loginFailures(s) + activeDevices(s) + newMembers(s)

    /** A server before 0093: one answer for every build, the running builds' rates with each build's line. */
    private fun legacyMeasures(s: AdminAppStats): List<Measure> {
        val c = s.current; val p = s.previous
        val list = mutableListOf<Measure>()
        list += performance(s)
        // Efficiency: from an offer seen to an accept that holds. With the per-build figures (0080) the headline counts the
        // builds that run only, and each build has its own line; one total mixed a build the forced update had stopped
        // with the ones that run (owner, 2026-11-12).
        val running = s.byVersion.filter { it.running }
        val runOffers = if (running.isEmpty()) c.offers else running.sumOf { it.offers }
        val runMisses = if (running.isEmpty()) c.readMisses else running.sumOf { it.readMisses }
        val read = pct(runOffers, runOffers + runMisses)
        list += Measure(Area.EFFICIENCY, if (running.isEmpty()) t("نسبة قراءة الطلبات", "Offers read") else t("نسبة قراءة الطلبات (النسخ العاملة)", "Offers read (running builds)"),
            pctText(read), if (running.isEmpty()) pctText(pct(p.offers, p.offers + p.readMisses)) else null,
            readHealth(read),
            t("من كل الطلبات التي ظهرت للسائقين، كم قرأ سبّاق كاملًا ($runMisses فاتت قراءتها).", "Of all offers shown to drivers, how many Sabbaq read fully ($runMisses missed)."),
            t("راجع «عيّنات الشاشات» و«التعلم»، أو أضف كلمات من «المحرك عن بعد».", "Review the screen samples and learning, or add words in the remote engine."), Manage.LEARNING)
        val runTaps = if (running.isEmpty()) c.taps else running.sumOf { it.taps }
        val runConfirmed = if (running.isEmpty()) c.confirmed else running.sumOf { it.confirmed }
        val confirm = pct(runConfirmed, runTaps)
        list += Measure(Area.EFFICIENCY, if (running.isEmpty()) t("نسبة القبول المؤكد", "Accepts confirmed") else t("نسبة القبول المؤكد (النسخ العاملة)", "Accepts confirmed (running builds)"),
            pctRange(runConfirmed, runTaps), if (running.isEmpty()) pctRange(p.confirmed, p.taps) else null,
            confirmHealth(confirm, runTaps),
            t("من كل نقرة قبول، كم انتهت برحلة فعلًا ($runConfirmed من $runTaps، و${c.unconfirmed} لم تتأكد). الباقي سبقه سائق آخر أو لم تقع النقرة.",
                "Of every accept tap, how many became a trip ($runConfirmed of $runTaps, ${c.unconfirmed} unconfirmed). The rest were taken by another driver or missed."),
            t("راجع «إعادة النقر» في المحرك عن بعد.", "Review «tap again» in the remote engine."), Manage.ENGINE)
        list += perBuild(s)
        list += offersSeen(s)
        list += quality(s)
        list += loginFailures(s)
        list += rideApps(s)
        list += activeDevices(s)
        list += newMembers(s)
        return list
    }

    private fun health(l: AdminMath.Level) = when (l) { AdminMath.Level.GOOD -> Health.GOOD; AdminMath.Level.WATCH -> Health.WATCH; AdminMath.Level.BAD -> Health.BAD; AdminMath.Level.NONE -> Health.NO_DATA }
    private fun readHealth(read: Int?) = health(AdminMath.readLevel(read))
    /**
     * Below [MIN_CONFIRM_TAPS] taps a confirmed share says nothing (1 of 2 is «50 %»): no verdict, the same minimum as
     * each build's line (review admin #29).
     */
    internal const val MIN_CONFIRM_TAPS = 5

    internal fun confirmHealth(confirm: Int?, taps: Long) = when {
        confirm == null || taps < MIN_CONFIRM_TAPS -> Health.NO_DATA
        else -> health(AdminMath.confirmLevel(confirm, taps))
    }

    // Performance: how fast Sabbaq taps.
    private fun performance(s: AdminAppStats): List<Measure> {
        val c = s.current; val p = s.previous
        val p50 = c.tapP50
        return listOf(
            Measure(Area.PERFORMANCE, t("سرعة النقر (الوسيط)", "Tap speed (median)"), p50?.let { t("$it مللي ثانية", "$it ms") } ?: "—",
                p.tapP50?.let { t("$it مللي ثانية", "$it ms") },
                when { p50 == null -> Health.NO_DATA; p50 <= 150 -> Health.GOOD; p50 <= 300 -> Health.WATCH; else -> Health.BAD },
                t("من ظهور الطلب إلى نقرة القبول. كل جزء من الثانية يسبق سائقًا آخر.", "From the offer appearing to the accept tap. Every fraction of a second beats another driver."),
                t("فعّل «التيربو» افتراضيًا أو راجع توقيتات المحرك عن بعد.", "Turn Turbo on by default or review the remote engine's timings."), Manage.ENGINE),
            Measure(Area.PERFORMANCE, t("أبطأ 10% من النقرات", "Slowest 10% of taps"), c.tapP90?.let { t("$it مللي ثانية", "$it ms") } ?: "—",
                p.tapP90?.let { t("$it مللي ثانية", "$it ms") },
                when { c.tapP90 == null -> Health.NO_DATA; c.tapP90 <= 400 -> Health.GOOD; c.tapP90 <= 800 -> Health.WATCH; else -> Health.BAD },
                t("الأجهزة البطيئة أو المشغولة؛ إن ارتفع فجوال أو نسخة بعينها تبطئ.", "Slow or busy phones; when it rises, a phone model or version slows down."), null, Manage.NONE))
    }

    // One line per build: its reading and its confirmed accepts side by side.
    private const val BUILDS_SHOWN = 6

    private fun perBuild(s: AdminAppStats): List<Measure> = s.byVersion.take(BUILDS_SHOWN).map { v ->
        val vRead = pct(v.offers, v.offers + v.readMisses)
        val vConfirm = pct(v.confirmed, v.taps)
        val worst = listOfNotNull(vRead?.let { readHealth(it) }, vConfirm?.takeIf { v.taps >= MIN_CONFIRM_TAPS }?.let { confirmHealth(it, v.taps) })
        Measure(Area.EFFICIENCY, t("النسخة ${v.version}", "Build ${v.version}") + if (v.running) "" else t(" (أوقفها التحديث الإجباري)", " (stopped by the forced update)"),
            t("قراءة ${pctText(vRead)} · قبول ${pctRange(v.confirmed, v.taps)}", "read ${pctText(vRead)} · accepts ${pctRange(v.confirmed, v.taps)}"), null,
            when { !v.running -> Health.NO_DATA; worst.isEmpty() -> Health.NO_DATA; Health.BAD in worst -> Health.BAD; Health.WATCH in worst -> Health.WATCH; else -> Health.GOOD },
            t("${app.sabbaq.ui.ArabicCount.devices(v.devices)} · ${v.offers} طلب قُرئ و${v.readMisses} فاتت قراءته · ${v.confirmed} قبول مؤكد من ${v.taps} نقرة${v.tapP50?.let { " · وسيط النقر $it مللي ثانية" } ?: ""}.",
                "${v.devices} devices · ${v.offers} offers read, ${v.readMisses} missed · ${v.confirmed} of ${v.taps} taps confirmed${v.tapP50?.let { " · median tap $it ms" } ?: ""}."),
            null, Manage.RELEASES)
    } + listOfNotNull(s.byVersion.drop(BUILDS_SHOWN).takeIf { it.isNotEmpty() }?.let { rest ->
        // The builds past the six were dropped unsaid (NAIVE-03): named, with their own tab above.
        Measure(Area.EFFICIENCY, t("و${rest.size} نسخ أخرى", "And ${rest.size} more builds"), rest.joinToString(" · ") { it.version }, null, Health.NO_DATA,
            t("لكل نسخة تبويبها أعلى الصفحة.", "Each build has its own tab at the top."), null, Manage.RELEASES)
    })

    private fun offersSeen(s: AdminAppStats): Measure {
        val c = s.current
        // No offer at all is no data, or a stop worth a look while phones report (NAIVE-03: it read «good»).
        val health = when { c.offers > 0 -> Health.GOOD; c.monitoring > 0 -> Health.WATCH; else -> Health.NO_DATA }
        return Measure(Area.EFFICIENCY, t("طلبات رآها سبّاق", "Offers seen"), c.offers.toString(), s.previous.offers.toString(), health,
            t("طابق منها ${c.matched} شروط السائقين، ورُفض ${c.rejected} بشروطهم.", "${c.matched} matched drivers' conditions; ${c.rejected} were rejected by them."), null, Manage.NONE)
    }

    // Quality: stability on the phones.
    private fun quality(s: AdminAppStats): List<Measure> {
        val c = s.current; val p = s.previous
        val perDevice = { n: Long -> if (c.devices <= 0) null else n.toDouble() / c.devices / s.days.coerceAtLeast(1) }
        val crashRate = perDevice(c.crashes)
        val killRate = perDevice(c.kills)
        return listOf(
            Measure(Area.QUALITY, t("الأعطال", "Crashes"), c.crashes.toString(), p.crashes.toString(),
                when { crashRate == null -> Health.NO_DATA; c.crashes == 0L -> Health.GOOD; crashRate < 0.1 -> Health.WATCH; else -> Health.BAD },
                t("انهيار سبّاق على جوالات السائقين. أي رقم فوق الصفر عطل يحتاج إصلاحًا.", "Sabbaq crashing on drivers' phones. Anything above zero is a fault to fix."),
                t("راجع «تقرير الإصدارات» لترى النسخة، وأرسل للمطوّر.", "See the version report for the version, and tell the developer."), Manage.RELEASES),
            Measure(Area.QUALITY, t("إيقاف أندرويد لسبّاق", "Android killing Sabbaq"), c.kills.toString(), p.kills.toString(),
                when { killRate == null -> Health.NO_DATA; killRate < 1 -> Health.GOOD; killRate < 3 -> Health.WATCH; else -> Health.BAD },
                t("مرات أوقف فيها نظام الجوال سبّاق في الخلفية (${killRate?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "—"} لكل جهاز يوميًا).",
                    "Times the phone's system stopped Sabbaq in the background (${killRate?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "—"} per device a day)."),
                t("راجع شركات الجوالات في «تقرير الإصدارات» وأرسل للسائقين إشعارًا بخطوات «جاهزية الجهاز».", "See the makers in the version report and send drivers the «device readiness» steps."), Manage.DEVICE_READINESS),
            Measure(Area.QUALITY, t("تجمّد التطبيق", "App freezes"), c.freezes.toString(), p.freezes.toString(),
                if (c.freezes == 0L) Health.GOOD else Health.WATCH,
                t("مرات علّق فيها سبّاق فأغلقه أندرويد.", "Times Sabbaq hung and Android closed it."), null, Manage.RELEASES))
    }

    // Against the period's successful sign-ins (NAIVE-03), new members only from a server before 0146.
    private fun loginFailures(s: AdminAppStats) = (s.signIns ?: s.newMembers).let { base -> Measure(Area.QUALITY, t("فشل الدخول", "Failed sign-ins"), s.loginFailures.toString(), s.loginFailuresBefore.toString(),
        when { s.loginFailures == 0L -> Health.GOOD; s.loginFailures <= base -> Health.WATCH; else -> Health.BAD },
        if (s.signIns != null) t("محاولات دخول فشلت مقابل $base دخولًا ناجحًا.", "Failed sign-ins against $base successful sign-ins.")
        else t("محاولات دخول فشلت مقابل ${s.newMembers} عضوًا جديدًا.", "Failed sign-ins against ${s.newMembers} new members."),
        t("افتح «مشاكل الدخول» لترى السبب ومن يحلّه.", "Open «Sign-in problems» for the cause and who fixes it."), Manage.LOGIN) }

    // Ride apps: a new version that breaks accepting shows here first (Jeeny 24.1.0, 2026-11-08).
    private fun rideApps(s: AdminAppStats): List<Measure> {
        val list = mutableListOf<Measure>()
        for (v in s.rideVersions) {
            // A version whose screens are not read has no taps to judge (audit 11 UPG-12: it was left out altogether); it
            // is judged by its failed reads, as the self-repair finds it (more than four failed reads to an offer).
            if (v.taps < MIN_CONFIRM_TAPS && v.readMisses > 0 && v.offers * 4 < v.readMisses) {
                list += Measure(Area.RIDE_APPS, "${providerName(v.provider)} ${v.version}", t("لا يُقرأ", "not read"), null, Health.BAD,
                    t("${v.readMisses} قراءة فاشلة مقابل ${v.offers} عرض مقروء عند ${v.drivers} سائق خلال 48 ساعة.",
                        "${v.readMisses} failed reads against ${v.offers} offers read for ${v.drivers} drivers in 48 hours."),
                    t("نسخة تطبيق رحلات لا يقرؤها سبّاق: «إصلاح المحرك الذاتي» يرصدها ويطلب ملف شاشة لها، أو انشر ملفًا من «المحرك عن بعد» ← «النقر وملفات الشاشات».",
                        "A ride-app version Sabbaq does not read: the self-repair finds it and asks for a screen profile, or publish one from the remote engine → «Taps & screen profiles»."),
                    Manage.ENGINE)
                continue
            }
            val rate = pct(v.confirmed, v.taps)
            // A ride-app version first seen in the last two days is named new (DEAD-03: firstSeen was never shown).
            val fresh = v.firstSeen?.isAfter(java.time.Instant.now().minusSeconds(48 * 3600L)) == true
            list += Measure(Area.RIDE_APPS, "${providerName(v.provider)} ${v.version}" + (if (fresh) t(" (جديدة)", " (new)") else ""), pctText(rate), null,
                // The same bar as every confirmation card (HIGH-05.3: 70/40 here, 80/60 elsewhere).
                confirmHealth(rate, v.taps),
                t("قبول مؤكد ${v.confirmed} من ${v.taps} نقرة عند ${v.drivers} سائق خلال 48 ساعة.", "${v.confirmed} of ${v.taps} taps confirmed for ${v.drivers} drivers in 48 hours."),
                t("نسخة تطبيق رحلات يهبط معها القبول: أوقف النقر عليها بملف «block» فورًا، ثم انشر ملف شاشة لها في وضع «shadow» ثم «live» من «المحرك عن بعد» ← «النقر وملفات الشاشات».",
                    "A ride-app version where accepting drops: stop tapping on it with a «block» profile at once, then publish a screen profile for it as «shadow» then «live» from the remote engine → «Taps & screen profiles»."),
                Manage.ENGINE)
        }
        for ((id, outcomes) in s.profiles.groupBy { it.id }) {
            val n = { o: String -> outcomes.filter { it.outcome == o }.sumOf { it.count } }
            // An offer the built-in reader missed and the profile read is agreement for a repair (0131, audit 11 UPG-01).
            val agree = n("agree") + n("recover"); val differ = n("differ")
            val shadowRate = pct(agree, agree + differ)
            // The newest reports decide the mode (HIGH-05.2: a week's «live» hid newer shadow reports); without them, the counts.
            val now = s.profileNow[id]
            val block = if (now != null) now == "block" else n("block") > 0
            val live = !block && (if (now != null) now == "live" else n("live") > 0)
            // A profile whose walk was cut (deadline, abort, error) reads nothing on that screen: said, never «good».
            val cut = n("cut"); val cutRate = pct(cut, cut + n("live") + agree + differ + n("block"))
            val cutHealth = when { cut == 0L || cutRate == null -> null; cutRate >= 20 -> Health.BAD; cutRate >= 5 -> Health.WATCH; else -> null }
            list += Measure(Area.RIDE_APPS, t("ملف الشاشة $id", "Screen profile $id"),
                (when { block -> t("يوقف النقر (${n("block")})", "blocking (${n("block")})"); live -> t("حي (${n("live")})", "live (${n("live")})")
                       else -> t("ظل: يطابق ${pctText(shadowRate)}", "shadow: agrees ${pctText(shadowRate)}") }) +
                    (if (cut > 0) t(" · انقطع ${pctText(cutRate)}", " · cut ${pctText(cutRate)}") else ""), null,
                // A block profile stops taps for that version: something to watch, never «good» (audit A6-12).
                cutHealth ?: when { block -> Health.WATCH; live -> Health.GOOD; shadowRate == null -> Health.NO_DATA; shadowRate >= 90 -> Health.GOOD; shadowRate >= 70 -> Health.WATCH; else -> Health.BAD },
                // What the line says follows the profile's mode on the phones (2026-11-19: a live profile was described as shadow).
                // Drivers are counted per outcome, so the largest count is the honest one (a driver may report several).
                profileMeaning(block, live, outcomes.maxOf { it.drivers }) +
                    (if (cutHealth != null) t(" وانقطع مشيه في ${pctText(cutRate)} من قراءاته (مهلة أو خطأ): القارئ المدمج يقرر وحده هناك.",
                        " Its walk was cut in ${pctText(cutRate)} of its reads (deadline or error): the built-in reader decides alone there.") else ""),
                profileAction(block, live), Manage.ENGINE)
        }
        return list
    }

    private fun profileMeaning(block: Boolean, live: Boolean, drivers: Long): String = when {
        block -> t("$drivers سائق. يوقف النقر على هذه النسخة من تطبيق الرحلات حتى يُنشر ملف يقرؤها.",
            "$drivers drivers. Taps are stopped on this ride-app version until a profile that reads it is published.")
        live -> t("$drivers سائق. حي: يُقرأ به العرض فعلًا على جوالاتهم، والعدد بين القوسين قراءاته.",
            "$drivers drivers. Live: offers are read with it on their phones; the number is its reads.")
        else -> t("$drivers سائق. ظل: يُقرأ الملف ولا يُستعمل، ويُقارن بالقارئ المدمج.",
            "$drivers drivers. Shadow: the profile is read, not used, and compared with the built-in reader.")
    }

    private fun profileAction(block: Boolean, live: Boolean): String = when {
        block -> t("انشر ملف شاشة لهذه النسخة في الظل، ثم ارفعه «live» إذا طابق 90%.", "Publish a screen profile for this version in shadow, then «live» when it agrees 90%.")
        live -> t("لا شيء: يعمل. راقب القبول المؤكد لنسخة تطبيق الرحلات أعلاه.", "Nothing: it works. Watch the ride-app version's confirmed accepts above.")
        else -> t("إذا طابق 90% أو أكثر في الظل فارفعه إلى «live».", "When it agrees 90% or more in shadow, promote it to «live».")
    }

    // Growth: the fleet.
    private fun activeDevices(s: AdminAppStats): Measure {
        val c = s.current; val p = s.previous
        return Measure(Area.GROWTH, t("أجهزة نشطة", "Active devices"), c.devices.toString(), p.devices.toString(),
            when { c.devices == 0L -> Health.NO_DATA; c.devices >= p.devices -> Health.GOOD; else -> Health.WATCH },
            t("جوالات أرسلت نبضة خلال الفترة؛ ${c.monitoring} سائق راقب فعلًا.", "Phones that reported in the period; ${c.monitoring} drivers actually monitored."), null, Manage.DRIVERS)
    }

    private fun newMembers(s: AdminAppStats) = Measure(Area.GROWTH, t("أعضاء جدد", "New members"), s.newMembers.toString(), s.newMembersBefore.toString(),
        if (s.newMembers >= s.newMembersBefore) Health.GOOD else Health.WATCH,
        t("الآن ${s.subscribed} مشترك و${s.trial} في التجربة.", "Now ${s.subscribed} subscribers and ${s.trial} on trial."), null, Manage.DRIVERS)

    /** The one line at the top: the worst measure, or that all is well. */
    fun headline(measures: List<Measure>): String {
        val bad = measures.filter { it.health == Health.BAD }
        val watch = measures.filter { it.health == Health.WATCH }
        return when {
            bad.isNotEmpty() -> t("يحتاج تدخلًا: ${bad.joinToString("، ") { it.name }}.", "Needs action: ${bad.joinToString(", ") { it.name }}.")
            watch.isNotEmpty() -> t("جيد، مع متابعة: ${watch.joinToString("، ") { it.name }}.", "Good, keep an eye on: ${watch.joinToString(", ") { it.name }}.")
            measures.all { it.health == Health.NO_DATA } -> t("لا بيانات بعد في هذه الفترة.", "No data in this period yet.")
            else -> t("التطبيق يعمل جيدًا في كل المقاييس.", "The app is doing well on every measure.")
        }
    }

    private fun providerName(p: String) = AdminFleet.appName(p, LocaleManager.isArabic())

    fun areaLabel(a: Area): String = when (a) {
        Area.PERFORMANCE -> t("الأداء", "Performance")
        Area.EFFICIENCY -> t("الكفاءة", "Efficiency")
        Area.QUALITY -> t("الجودة والاستقرار", "Quality and stability")
        Area.RIDE_APPS -> t("تطبيقات الرحلات والمحرك عن بعد", "Ride apps and the remote engine")
        Area.GROWTH -> t("الأسطول والنمو", "Fleet and growth")
    }
}
