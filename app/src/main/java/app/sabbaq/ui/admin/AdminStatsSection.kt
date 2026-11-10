package app.sabbaq.ui.admin

import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.AdminAppStats
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.AppStats
import app.sabbaq.admin.DriverFilter
import app.sabbaq.ui.SabbaqAnimatedMessage
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import app.sabbaq.ui.SabbaqMessage
import app.sabbaq.ui.SabbaqTone

/**
 * «الإحصائيات» (owner, 2026-11-08): the app's performance, efficiency and quality over the fleet, each measure
 * against the period before with whether it is good, what it means, and a button to where it is managed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdminStatsSection(session: AdminSession, go: (HomeTarget) -> Unit) {
    val ar = LocaleManager.isArabic()
    var days by rememberSaveable { mutableIntStateOf(7) }
    var reload by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<AdminAppStats?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var autoheal by remember { mutableStateOf<Pair<Boolean, List<app.sabbaq.admin.AutohealStep>>?>(null) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    LaunchedEffect(reload) { autoheal = AdminRepository.autohealLog().getOrNull() }
    var rideApps by remember { mutableStateOf<app.sabbaq.admin.AdminRideAppStats?>(null) }
    var server by remember { mutableStateOf<app.sabbaq.admin.AdminServerHealth?>(null) }
    LaunchedEffect(reload) { server = AdminRepository.serverHealth().getOrNull() }
    var funnel by remember { mutableStateOf<app.sabbaq.admin.AdminOnboardingFunnel?>(null) }
    LaunchedEffect(reload) { funnel = AdminRepository.onboardingFunnel(30).getOrNull() }
    LaunchedEffect(days, reload) { rideApps = AdminRepository.rideAppStats(days).getOrNull() }
    LaunchedEffect(days, reload) {
        busy = true
        AdminRepository.appStats(days).fold(
            onSuccess = { stats = it; failure = null },
            onFailure = { failure = session.failureOf(it, if (ar) "تعذر تحميل الإحصائيات. تحقق من الاتصال." else "Could not load the statistics. Check the connection.").text },
        )
        busy = false
    }
    LazyColumn(Modifier.fillMaxSize().testTag("admin-stats"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "period") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 7, 30).forEach { d ->
                    SabbaqChip(selected = days == d, onClick = { days = d }, label = {
                        Text(when (d) { 1 -> if (ar) "اليوم" else "Today"; 7 -> if (ar) "7 أيام" else "7 days"; else -> if (ar) "30 يومًا" else "30 days" })
                    })
                }
            }
        }
        failure?.let { item(key = "failure") { SabbaqAnimatedMessage(it, SabbaqTone.Error) } }
        val s = stats
        if (s == null) {
            item(key = "loading") { Text(if (busy) (if (ar) "جارٍ التحميل…" else "Loading…") else "", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@LazyColumn
        }
        val measures = AppStats.measures(s)
        item(key = "headline") {
            val bad = measures.any { it.health == AppStats.Health.BAD }
            SabbaqMessage(AppStats.headline(measures), tone = if (bad) SabbaqTone.Error else SabbaqTone.Success)
            Text(if (ar) "مقارنة بالـ${s.days} ${if (s.days == 1) "يوم" else "أيام"} التي قبلها." else "Compared with the ${s.days} days before.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AppStats.Area.entries.forEach { area ->
            val inArea = measures.filter { it.area == area }
            if (inArea.isEmpty()) return@forEach
            item(key = "area-${area.name}") {
                SabbaqCard(title = AppStats.areaLabel(area), icon = Icons.Outlined.Insights) {
                    inArea.forEachIndexed { i, m ->
                        if (i > 0) HorizontalDivider()
                        MeasureRow(m, ar) { target -> go(target) }
                    }
                }
            }
        }
        funnel?.let { fu ->
            item(key = "onboarding") {
                SabbaqCard(title = if (ar) "رحلة السائق الجديد (${fu.days} يومًا)" else "The new driver's journey (${fu.days} days)", icon = Icons.Outlined.Insights) {
                    app.sabbaq.admin.OnboardingFunnel.biggestLoss(fu)?.let { loss ->
                        SabbaqMessage((if (ar) "أكبر توقف قبل «${loss.name}»: ${loss.stoppedBefore} سائق. " else "Most drivers stop before «${loss.name}»: ${loss.stoppedBefore}. ") + loss.hint,
                            tone = SabbaqTone.Error)
                    }
                    app.sabbaq.admin.OnboardingFunnel.steps(fu).forEachIndexed { i, st ->
                        if (i > 0) HorizontalDivider()
                        AdminFact(st.name, (if (ar) "${st.reached} (${st.share}%)" else "${st.reached} (${st.share}%)") +
                            if (i > 0 && st.stoppedBefore > 0) (if (ar) " · توقف ${st.stoppedBefore}" else " · ${st.stoppedBefore} stopped") else "")
                    }
                    Text(fu.medianHoursToAccept?.let { h -> if (ar) "الوسيط من التسجيل إلى أول قبول: $h ساعة." else "Median from sign-up to the first accept: $h h." }
                        ?: (if (ar) "لم يقبل سبّاق بعد أول طلب لأي سائق جديد في هذه الفترة." else "No new driver had a first accept in this period yet."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        server?.let { sv ->
            item(key = "server") {
                SabbaqCard(title = if (ar) "الخادم وقاعدة البيانات" else "Server and database", icon = Icons.Outlined.Insights) {
                    app.sabbaq.admin.ServerHealth.measures(sv).forEachIndexed { i, m ->
                        if (i > 0) HorizontalDivider()
                        MeasureRow(m, ar) { target -> go(target) }
                    }
                    HorizontalDivider()
                    Text(if (ar) "أكبر الجداول" else "Largest tables", style = MaterialTheme.typography.titleSmall)
                    sv.tables.take(5).forEach { (name, bytes, rows) ->
                        AdminFact(name, "${app.sabbaq.admin.ServerHealth.mb(bytes)} · " + (if (ar) "$rows صف" else "$rows rows"), ltr = true)
                    }
                    if (sv.storage.isNotEmpty()) Text(if (ar) "الملفات" else "Files", style = MaterialTheme.typography.titleSmall)
                    sv.storage.forEach { (bucket, files, bytes) ->
                        AdminFact(bucket, "${app.sabbaq.admin.ServerHealth.mb(bytes)} · " + (if (ar) "$files ملف" else "$files files"), ltr = true)
                    }
                    Text(if (ar) "${sv.accounts} حساب · ${sv.sessions} جلسة دخول · حدود الخطة المجانية لـSupabase"
                         else "${sv.accounts} accounts · ${sv.sessions} sessions · Supabase free plan limits",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        rideApps?.let { ra ->
            item(key = "ride-apps") {
                SabbaqCard(title = if (ar) "تطبيقات الرحلات عند السائقين" else "Ride apps the drivers use", icon = Icons.Outlined.Insights) {
                    SabbaqMessage(app.sabbaq.admin.RideAppStats.focus(ra), tone = SabbaqTone.Info)
                    ra.apps.forEachIndexed { i, a ->
                        if (i > 0) HorizontalDivider()
                        val rate = app.sabbaq.admin.RideAppStats.confirmRate(a)
                        Text(app.sabbaq.admin.RideAppStats.name(a.provider), style = MaterialTheme.typography.titleSmall)
                        AdminFact(if (ar) "مثبت عند" else "Installed on", if (ar) "${a.installed} سائق · ${a.installedPaying} مشترك" else "${a.installed} drivers · ${a.installedPaying} paying")
                        if (a.unreadable > 0) AdminFact(if (ar) "مثبت حيث لا يقرؤه سبّاق" else "Where Sabbaq cannot read it",
                            if (ar) "${a.unreadable} سائق (ملف عمل أو نسخة مزدوجة)" else "${a.unreadable} drivers (work profile or dual app)")
                        AdminFact(if (ar) "رأوا طلبات" else "Saw offers", if (ar) "${a.seeingOffers} سائق · ${a.offers} طلب" else "${a.seeingOffers} drivers · ${a.offers} offers")
                        AdminFact(if (ar) "القبول المؤكد" else "Confirmed accepts",
                            "${a.confirmed}/${a.taps}" + (rate?.let { " ($it%)" } ?: ""))
                        if (a.versions.isNotEmpty()) AdminFact(if (ar) "النسخ" else "Versions",
                            a.versions.joinToString(" · ") { (v, n) -> "$v ($n)" }, ltr = true)
                    }
                    Text(if (ar) "${ra.reporting} سائق أبلغ عن تطبيقاته من ${ra.active} نشط · ${ra.multi} لديه أكثر من تطبيق. النسخ الأقدم لا تبلّغ، فتُعدّ من الطلبات التي رأتها."
                         else "${ra.reporting} of ${ra.active} active drivers reported their apps · ${ra.multi} have more than one. Older versions do not report; they count by the offers they saw.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        autoheal?.let { (enabled, steps) ->
            item(key = "autoheal") {
                SabbaqCard(title = if (ar) "إصلاح المحرك الذاتي" else "The engine's self-repair") {
                    Text(if (enabled) (if (ar) "يعمل: حين تكسر نسخة تطبيق رحلات القبول يظهر هنا طلب إصلاح. انسخه إلى Claude Code، فيكتب ملف الشاشة ويجرّبه في الظل، ثم يفعّله المحرك ويعتمده وحده."
                                       else "On: when a ride-app version breaks accepting, a repair request shows here. Copy it to Claude Code; it writes the screen profile and tries it in shadow, then the engine turns it on and approves it by itself.")
                         else (if (ar) "متوقف." else "Off."), style = MaterialTheme.typography.bodySmall)
                    app.sabbaq.admin.EngineRepairRequest.waiting(steps).forEach { w ->
                        SabbaqMessage(if (ar) "${w.provider} ${w.version} يحتاج إصلاحًا: انسخ الطلب وأرسله إلى Claude Code، وأكمل الباقي وحدي."
                                      else "${w.provider} ${w.version} needs a repair: copy the request and send it to Claude Code; the rest is automatic.", tone = SabbaqTone.Error)
                        SabbaqButton(if (ar) "انسخ الطلب لـClaude Code" else "Copy the request for Claude Code", style = SabbaqButtonStyle.Secondary,
                            modifier = Modifier.testTag("admin-autoheal-copy"),
                            onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(app.sabbaq.admin.EngineRepairRequest.text(w))); copied = true })
                    }
                    if (copied) Text(if (ar) "نُسخ الطلب." else "Request copied.", style = MaterialTheme.typography.bodySmall)
                    if (steps.isEmpty()) Text(if (ar) "لم يحتج المحرك إلى إصلاح بعد." else "The engine has not needed a repair yet.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    steps.take(10).forEach { st ->
                        Text("${formatDateTime(st.at)} · ${st.provider} ${st.version} · ${st.label}" + (st.detail?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (s.versions.isNotEmpty()) item(key = "versions") {
            SabbaqCard(title = if (ar) "النسخ المستخدمة اليوم" else "Versions in use today") {
                s.versions.forEach { (v, n) -> AdminFact(v, if (ar) "$n جهاز" else "$n devices", ltr = true) }
                TextButton(onClick = { go(HomeTarget.Releases) }) { Text(if (ar) "إدارة الإصدارات" else "Manage releases") }
            }
        }
        if (s.daily.size > 1) item(key = "daily") {
            SabbaqCard(title = if (ar) "يومًا بيوم" else "Day by day") {
                s.daily.reversed().forEach { d ->
                    val p = d.period
                    Text(if (ar) "${d.day}: ${p.devices} جهاز · ${p.offers} طلب · ${p.confirmed}/${p.taps} قبول مؤكد · ${p.crashes} عطل · ${p.kills} إيقاف"
                         else "${d.day}: ${p.devices} devices · ${p.offers} offers · ${p.confirmed}/${p.taps} confirmed · ${p.crashes} crashes · ${p.kills} kills",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item(key = "refresh") {
            SabbaqButton(if (ar) "تحديث" else "Refresh", onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, busy = busy,
                busyText = if (ar) "جارٍ التحديث…" else "Refreshing…")
        }
    }
}

// The drivers page's «monitoring» green: the same colour means «good» across the administration.
private val GoodGreen = androidx.compose.ui.graphics.Color(0xFF1E9E5A)

@Composable
private fun MeasureRow(m: AppStats.Measure, ar: Boolean, go: (HomeTarget) -> Unit) {
    val color = when (m.health) {
        AppStats.Health.GOOD -> GoodGreen
        AppStats.Health.WATCH -> MaterialTheme.colorScheme.tertiary
        AppStats.Health.BAD -> MaterialTheme.colorScheme.error
        AppStats.Health.NO_DATA -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val healthText = when (m.health) {
        AppStats.Health.GOOD -> if (ar) "جيد" else "Good"
        AppStats.Health.WATCH -> if (ar) "تابِع" else "Watch"
        AppStats.Health.BAD -> if (ar) "يحتاج تدخلًا" else "Needs action"
        AppStats.Health.NO_DATA -> if (ar) "لا بيانات" else "No data"
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(m.name, style = MaterialTheme.typography.titleSmall)
            Text("${m.value} · $healthText", style = MaterialTheme.typography.titleSmall, color = color)
        }
        m.before?.let { Text((if (ar) "قبلها: " else "Before: ") + it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text(m.meaning, style = MaterialTheme.typography.bodySmall)
        if (m.health == AppStats.Health.BAD || m.health == AppStats.Health.WATCH) m.action?.let {
            Text((if (ar) "ماذا تفعل: " else "What to do: ") + it, style = MaterialTheme.typography.bodySmall, color = color)
        }
        target(m.manage)?.let { (label, t) -> TextButton(onClick = { go(t) }) { Text(label) } }
    }
}

private fun target(m: AppStats.Manage): Pair<String, HomeTarget>? {
    val ar = LocaleManager.isArabic()
    return when (m) {
        AppStats.Manage.ENGINE -> (if (ar) "المحرك عن بعد" else "Remote engine") to HomeTarget.Engine
        AppStats.Manage.RELEASES -> (if (ar) "الإصدارات" else "Releases") to HomeTarget.Releases
        AppStats.Manage.LEARNING -> (if (ar) "التعلم وعيّنات الشاشات" else "Learning and screen samples") to HomeTarget.Learning
        AppStats.Manage.DEVICE_READINESS -> (if (ar) "إشعار للسائقين بخطوات البطارية" else "Notify drivers of the battery steps") to HomeTarget.GroupMessage
        AppStats.Manage.LOGIN -> (if (ar) "مشاكل الدخول" else "Sign-in problems") to HomeTarget.LoginProblems
        AppStats.Manage.DRIVERS -> (if (ar) "السائقون" else "Drivers") to HomeTarget.Drivers(DriverFilter.ALL)
        AppStats.Manage.NONE -> null
    }
}
