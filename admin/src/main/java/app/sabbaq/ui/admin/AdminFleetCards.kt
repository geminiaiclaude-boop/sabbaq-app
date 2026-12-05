package app.sabbaq.ui.admin

import androidx.compose.foundation.horizontalScroll
import app.sabbaq.ui.SabbaqChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import app.sabbaq.admin.AdminEngine
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import app.sabbaq.admin.AdminFleet
import app.sabbaq.admin.VersionReportView
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqButtonStyle
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch

/**
 * «الإصدارات والأجهزة»: per version what the fleet did, which phones Android kills and why. Each build with its verdict
 * and every number named (owner, 2026-11-17: «حسن عرض بطاقة الإصدارات والاجهزة»), the makers with what to do, and
 * Android's reasons in words.
 */
@Composable
internal fun AdminVersionReportCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    var report by remember { mutableStateOf<AdminFleet.VersionReport?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        busy = true
        AdminFleet.versionReport().fold({ report = it; message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل تقرير الإصدارات." else "Could not load the version report.")
        })
        busy = false
    }
    SabbaqCard(title = stringResource(R.string.ad_versions_and_devices_7_days),
        modifier = Modifier.testTag("admin-version-report")) {
        report?.let { r ->
            if (r.versions.isEmpty()) Text(stringResource(R.string.ad_vr_no_builds), style = MaterialTheme.typography.bodySmall)
            // Every build the server reports, a long list folded behind «and N more» (review admin #25).
            var allVersions by remember { mutableStateOf(false) }
            val shownVersions = if (allVersions) r.versions else r.versions.take(8)
            shownVersions.forEachIndexed { i, v ->
                if (i > 0) androidx.compose.material3.HorizontalDivider()
                val (line, tone) = VersionReportView.verdict(v)
                Text(v.version + when (v.running) { true -> stringResource(R.string.ad_vr_running); false -> stringResource(R.string.ad_vr_stopped); null -> "" },
                    style = MaterialTheme.typography.titleSmall)
                Text(line, style = MaterialTheme.typography.bodyMedium, color = when (tone) {
                    VersionReportView.Tone.GOOD -> MaterialTheme.colorScheme.primary
                    VersionReportView.Tone.BAD -> MaterialTheme.colorScheme.error
                    VersionReportView.Tone.WATCH -> MaterialTheme.colorScheme.tertiary
                    VersionReportView.Tone.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                })
                VersionReportView.facts(v).forEach { (label, value) -> AdminFact(label, value) }
                VersionReportView.lastSeen(v.lastSeen)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            MoreToggle(r.versions.size - 8, allVersions) { allVersions = it }
            if (r.makers.isNotEmpty()) {
                androidx.compose.material3.HorizontalDivider()
                Text(stringResource(R.string.ad_manufacturers), style = MaterialTheme.typography.titleSmall)
                var allMakers by remember { mutableStateOf(false) }
                (if (allMakers) r.makers else r.makers.take(10)).forEach { m ->
                    AdminFact(VersionReportView.makerName(m.maker), VersionReportView.makerLine(m))
                    VersionReportView.makerAdvice(m)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
                MoreToggle(r.makers.size - 10, allMakers) { allMakers = it }
            }
            val kills = androidx.compose.runtime.remember(r.exits) { VersionReportView.killReasons(r.exits) }
            if (kills.isNotEmpty()) {
                androidx.compose.material3.HorizontalDivider()
                Text(stringResource(R.string.ad_why_android_ended_sabbaq), style = MaterialTheme.typography.titleSmall)
                var allKills by remember { mutableStateOf(false) }
                (if (allKills) kills else kills.take(8)).forEach { (reason, count) -> AdminFact(VersionReportView.exitLabel(reason), stringResource(R.string.ad_vr_times, count)) }
                MoreToggle(kills.size - 8, allKills) { allKills = it }
            }
        }
        // One failure line (audit 21 MED-04: the notice and a second «could not load» said it twice).
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy, busy = busy)
    }
}

/** «and N more» under a list cut short, and «show fewer» once it is open; nothing when [hidden] is not positive. */
@Composable
private fun MoreToggle(hidden: Int, open: Boolean, onToggle: (Boolean) -> Unit) {
    if (hidden <= 0) return
    androidx.compose.material3.TextButton(onClick = { onToggle(!open) }, modifier = Modifier.testTag("admin-more")) {
        Text(if (open) stringResource(R.string.ad_show_fewer) else stringResource(R.string.ad_and_n_more, hidden))
    }
}

/**
 * «تعلّم المحرك»: how confirmed accepts were found, where reading fails per ride-app version,
 * and the words seen on unread offer screens; a word added here reaches every app's reader.
 */
@Composable
internal fun AdminLearningCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<AdminFleet.LearningReport?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    // Every change here reaches all the phones: each waits for the administrator's yes (AdminAskDialog).
    var asking by remember { mutableStateOf<AdminAsk?>(null) }
    var accept by remember { mutableStateOf("") }
    var time by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("") }
    var noise by remember { mutableStateOf("") }
    var proposals by remember { mutableStateOf<List<AdminFleet.Proposal>>(emptyList()) }
    var accepts by remember { mutableStateOf<app.sabbaq.admin.AdminAcceptLearning?>(null) }

    // What each lexicon field was last filled with: a reload (after a decision, an approval or «reload») refills only
    // the fields still equal to it, so words being typed are kept (review admin #23).
    var loaded by remember { mutableStateOf(listOf("", "", "", "")) }
    var proposalsFailed by remember { mutableStateOf(false) }
    fun show(r: AdminFleet.LearningReport) {
        report = r
        val fresh = listOf(r.lexicon.accept, r.lexicon.time, r.lexicon.currency, r.lexicon.noise).map { it.joinToString(", ") }
        val now = listOf(accept, time, currency, noise)
        val next = now.indices.map { i -> if (now[i] == loaded[i]) fresh[i] else now[i] }
        accept = next[0]; time = next[1]; currency = next[2]; noise = next[3]
        loaded = fresh
    }
    // The Arabic comma and a new line separate words too, as in the engine's drafts (audit 21 MED-03.4).
    fun words(s: String) = app.sabbaq.admin.EngineDraft.split(s).distinct()
    fun append(list: String, word: String) = (words(list) + word).distinct().joinToString(", ")

    LaunchedEffect(reload) {
        busy = true
        AdminFleet.learningReport().fold({ show(it) }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل تقرير التعلم." else "Could not load the learning report.")
        })
        AdminFleet.proposals().fold({ proposals = it; proposalsFailed = false }, {
            proposalsFailed = true
            message = session.failureOf(it, if (ar) "تعذر تحميل الكلمات المقترحة." else "Could not load the proposed words.")
        })
        app.sabbaq.admin.AdminRepository.acceptLearning().fold({ accepts = it }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل التعلم من الطلبات المقبولة." else "Could not load learning from accepted offers.")
        })
        busy = false
    }
    AdminAskDialog(asking) { asking = null }
    SabbaqCard(title = stringResource(R.string.ad_engine_learning_from_fleet_screens),
        modifier = Modifier.testTag("admin-learning")) {
        Text(stringResource(R.string.ad_automatic_learning_every_hour_words),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        accepts?.let { a ->
            Text(stringResource(R.string.ad_learning_from_accepted_orders), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.ad_every_accept_android_confirms_records, a.confirmed30d),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AdminFact(stringResource(R.string.ad_buttons_live_on_every_phone), a.live.joinToString(", ").ifEmpty { stringResource(R.string.ad_none_yet) }, ltr = a.live.isNotEmpty())
            (a.live.map { id -> a.candidates.firstOrNull { it.viewId == id } ?: app.sabbaq.admin.AdminAcceptCandidate(id, 0, 0, true) } +
                a.candidates.filter { it.viewId !in a.live }).take(8).forEach { c ->
                val live = c.viewId in a.live
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(c.viewId, style = MaterialTheme.typography.bodyMedium)
                        Text((stringResource(R.string.ad_accepts_from_drivers, c.accepts, c.drivers)) +
                            when { live -> stringResource(R.string.ad_live_3); c.proven -> stringResource(R.string.ad_proven); else -> stringResource(R.string.ad_gathering_proof) },
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (live || c.proven) TextButton(enabled = !busy, onClick = {
                        asking = AdminAsk(if (live) AdminAsk.Kind.ACCEPT_ID_OFF else AdminAsk.Kind.ACCEPT_ID_ON, c.viewId) {
                            scope.launch {
                                busy = true
                                app.sabbaq.admin.AdminRepository.setAcceptId(c.viewId, publish = !live).fold(
                                    { message = success(if (live) (if (ar) "سُحب الزر من الهواتف." else "Button withdrawn.") else (if (ar) "اعتُمد الزر لكل الهواتف." else "Button approved for every phone.")); reload++ },
                                    { message = session.failureOf(it, if (ar) "تعذر حفظ القرار." else "Could not save the decision.") },
                                )
                                busy = false
                            }
                        }
                    }) { Text(if (live) (stringResource(R.string.ad_withdraw_2)) else (stringResource(R.string.ad_approve)), color = if (live) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
                }
            }
        }
        if (proposalsFailed) Text(stringResource(R.string.ad_load_failed_retry), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        else if (proposals.isEmpty()) Text(stringResource(R.string.ad_learning_no_proposals),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        proposals.forEach { p ->
            // Bolt's and Petra's lists are named by their policy list («bolt.accept_ids» …, Gemini 279 #133).
            val category = when (p.category) {
                "accept" -> stringResource(R.string.ad_accept); "time" -> stringResource(R.string.ad_time); "currency" -> stringResource(R.string.ad_fare)
                else -> app.sabbaq.admin.AdminFleet.appName(p.category.substringBefore('.'), ar) + " · " +
                    stringResource(if (p.category.endsWith("_ids")) R.string.ad_accept_button_id else R.string.ad_accept)
            }
            val status = when (p.status) {
                "shadow" -> stringResource(R.string.ad_testing)
                "awaiting_approval" -> stringResource(R.string.ad_awaiting_your_approval)
                "adopted" -> stringResource(R.string.ad_adopted_automatically)
                "approved" -> stringResource(R.string.ad_approved)
                "rejected" -> stringResource(R.string.ad_rejected_2)
                "reverted" -> stringResource(R.string.ad_reverted)
                "queued" -> stringResource(R.string.ad_learning_queued)
                "adopting" -> stringResource(R.string.ad_learning_adopting)
                else -> stringResource(R.string.ad_expired_3)
            }
            Text("«${p.word}» · $category · $status · ${stringResource(R.string.ad_drivers)} ${p.drivers} · ${stringResource(R.string.ad_successful_reads)} ${p.shadowHits}/${p.shadowDrivers}" +
                (if (p.fromManualAccept) (stringResource(R.string.ad_a_driver_s_phone_reported)) else "") +
                (if (p.falseOffers > 0) " · " + stringResource(R.string.ad_shadow_false_offers, p.falseOffers) else ""),
                style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fun decide(d: String) {
                    asking = AdminAsk(AdminAsk.Kind.PROPOSAL, p.word, d) {
                        scope.launch {
                            busy = true
                            AdminFleet.decide(p.id, d).fold({ message = success(if (ar) "نُفّذ القرار." else "The decision was applied.") }, {
                                message = session.failureOf(it, if (ar) "لم يُنفّذ القرار." else "The decision was not applied.") })
                            reload++; busy = false
                        }
                    }
                }
                if (p.status in setOf("shadow", "awaiting_approval", "rejected", "expired", "reverted"))
                    AssistChip(onClick = { decide("approve") }, enabled = !busy, label = { Text(stringResource(R.string.ad_approve)) })
                if (p.status in setOf("shadow", "awaiting_approval", "queued"))
                    AssistChip(onClick = { decide("reject") }, enabled = !busy, label = { Text(stringResource(R.string.ad_reject)) })
                if (p.status in setOf("adopted", "approved"))
                    AssistChip(onClick = { decide("revert") }, enabled = !busy, label = { Text(stringResource(R.string.ad_revert)) })
            }
        }
        SabbaqButton(stringResource(R.string.ad_run_learning_now), enabled = !busy, style = SabbaqButtonStyle.Secondary,
            modifier = Modifier.testTag("admin-learning-run"), onClick = {
                scope.launch { busy = true; AdminFleet.runLearning().onFailure {
                    message = session.failureOf(it, if (ar) "تعذر تشغيل التعلم." else "Could not run learning.") }; reload++; busy = false }
            })
        report?.let { r ->
            Text(stringResource(R.string.ad_shared_lexicon_version_new_samples, r.lexicon.version, r.newSamples), style = MaterialTheme.typography.labelMedium)
            val ways = remember(r) { AdminFleet.acceptWays(r.signatures) }
            if (ways.isNotEmpty()) {
                Text(stringResource(R.string.ad_how_the_accept_control_was),
                    style = MaterialTheme.typography.labelLarge)
                ways.take(6).forEach { w ->
                    Text(stringResource(R.string.ad_learning_accept_way_line, AdminFleet.appName(w.provider, ar), w.targetVersion,
                        AdminFleet.acceptWayLabel(w, ar), w.count), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (r.misses.isNotEmpty()) {
                Text(stringResource(R.string.ad_where_reading_fails_per_ride),
                    style = MaterialTheme.typography.labelLarge)
                // In words, not codes (owner, 2026-11-12: «شاشة التعلم تعرض اشياء غير مفهومة»).
                r.misses.take(8).forEach { m ->
                    Text(stringResource(R.string.ad_learning_miss_line, app.sabbaq.admin.AdminFleet.appName(m.provider, ar), m.targetVersion,
                        app.sabbaq.admin.AdminDiagnostics.reasonLabel(m.stage, m.reason), m.count), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (r.candidates.isNotEmpty()) {
                Text(stringResource(R.string.ad_new_words_on_unread_screens),
                    style = MaterialTheme.typography.labelLarge)
                r.candidates.take(15).forEach { c ->
                    val kind = when (c.category) { "accept" -> stringResource(R.string.ad_accept); "time" -> stringResource(R.string.ad_time); "currency" -> stringResource(R.string.ad_fare); else -> null }
                    Text("«${c.word}»${if (kind != null) " · $kind" else if (c.onButton) (stringResource(R.string.ad_button_2)) else ""} · " +
                        stringResource(R.string.ad_learning_candidate_counts, c.count, c.drivers),
                        style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(onClick = { accept = append(accept, c.word) }, label = { Text(stringResource(app.sabbaq.R.string.zp_unknown_accept)) })
                        AssistChip(onClick = { time = append(time, c.word) }, label = { Text(stringResource(R.string.ad_time_2)) })
                        AssistChip(onClick = { currency = append(currency, c.word) }, label = { Text(stringResource(R.string.ad_currency)) })
                        AssistChip(onClick = { noise = append(noise, c.word) }, label = { Text(stringResource(R.string.ad_noise)) })
                    }
                }
            }
        }
        AdminField(stringResource(R.string.ad_accept_words_comma_separated), accept, { accept = it }, enabled = !busy, maxLength = 800)
        AdminField(stringResource(R.string.ad_time_words), time, { time = it }, enabled = !busy, maxLength = 800)
        AdminField(stringResource(R.string.ad_currency_fare_words), currency, { currency = it }, enabled = !busy, maxLength = 800)
        AdminField(stringResource(R.string.ad_noise_words), noise, { noise = it }, enabled = !busy, maxLength = 800)
        Text(stringResource(R.string.ad_a_wrong_accept_word_can),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_publish_the_lexicon_to_every), enabled = report != null && !busy, busy = busy,
            modifier = Modifier.testTag("admin-lexicon-publish"), onClick = {
                val next = listOf(words(accept), words(time), words(currency), words(noise))
                val changes = report?.let { AdminFleet.lexiconChanges(it.lexicon, next) }.orEmpty()
                asking = AdminAsk(AdminAsk.Kind.LEXICON, AdminFleet.lexiconChangeText(changes, ar)) {
                    scope.launch {
                        busy = true
                        AdminFleet.publishLexicon(words(accept), words(time), words(currency), words(noise)).fold({
                            loaded = listOf(accept, time, currency, noise); reload++; message = success(if (ar) "نُشر المعجم؛ يصل الهواتف مع تحديث الأسطول." else "The lexicon is published; phones get it with the fleet refresh.")
                        }, {
                            message = session.failureOf(it, if (ar) "كل كلمة 1–24 حرفًا بلا أرقام، وحتى 30 كلمة لكل قائمة."
                                else "Each word 1–24 characters without digits, up to 30 per list.")
                        })
                        busy = false
                    }
                }
            })
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}

/** «نشر تحديث»: the release every app offers (and, below the minimum, requires), plus adoption per version. */
@Composable
internal fun AdminReleaseCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<AdminFleet.Release?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var asking by remember { mutableStateOf<AdminAsk?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    var size by remember { mutableStateOf("") }
    var notesAr by remember { mutableStateOf("") }
    var notesEn by remember { mutableStateOf("") }
    var minCode by remember { mutableStateOf("") }

    LaunchedEffect(reload) {
        busy = true
        AdminFleet.release().fold({ c ->
            current = c
            // The published release fills an empty form, so a new release changes only what differs.
            if (code.isEmpty() && name.isEmpty() && url.isEmpty()) {
                val r = c.release
                if (r.latestCode > 0) code = r.latestCode.toString()
                name = r.latestName; url = r.apkUrl; sha = r.apkSha256
                if (r.apkSize > 0) size = r.apkSize.toString()
                notesAr = r.notesAr; notesEn = r.notesEn
                if (r.minCode > 0) minCode = r.minCode.toString()
            }
        }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل التحديث المنشور." else "Could not load the published release.")
        })
        busy = false
    }
    AdminAskDialog(asking) { asking = null }
    SabbaqCard(title = stringResource(R.string.ad_publish_an_app_update),
        modifier = Modifier.testTag("admin-release")) {
        current?.let { c ->
            val r = c.release
            Text(stringResource(R.string.ad_release_published,
                r.latestName.ifEmpty { "—" }, r.latestCode, r.minCode), style = MaterialTheme.typography.labelMedium)
            if (c.adoption.isNotEmpty()) {
                Text(stringResource(R.string.ad_drivers_per_version_last_3), style = MaterialTheme.typography.labelLarge)
                c.adoption.take(8).forEach { Text("${it.version}: ${it.drivers}", style = MaterialTheme.typography.bodySmall) }
            }
        }
        AdminField(stringResource(R.string.ad_version_code), code, { code = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = !busy, keyboard = KeyboardType.Number, ltr = true)
        AdminField(stringResource(R.string.ad_version_name), name, { name = it.trim() }, enabled = !busy, ltr = true, maxLength = 32)
        AdminField(stringResource(R.string.ad_apk_link_https), url, { url = it.trim() }, enabled = !busy, ltr = true, maxLength = 300)
        AdminField("SHA-256", sha, { sha = it.trim().lowercase() }, enabled = !busy, ltr = true, maxLength = 64)
        AdminField(stringResource(R.string.ad_size_in_bytes), size, { size = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = !busy, keyboard = KeyboardType.Number, ltr = true)
        AdminField(stringResource(R.string.ad_what_s_new_arabic), notesAr, { notesAr = it }, enabled = !busy, maxLength = 1000, singleLine = false, minLines = 2)
        AdminField(stringResource(R.string.ad_what_s_new_english), notesEn, { notesEn = it }, enabled = !busy, maxLength = 1000, singleLine = false, minLines = 2)
        AdminField(stringResource(R.string.ad_minimum_allowed_optional_below_it),
            minCode, { minCode = app.sabbaq.admin.AdminInputs.digits(it) }, enabled = !busy, keyboard = KeyboardType.Number, ltr = true)
        AdminNoticeLine(message)
        SabbaqButton(stringResource(R.string.ad_publish_the_update), enabled = !busy, busy = busy,
            modifier = Modifier.fillMaxWidth().testTag("admin-release-publish"), onClick = {
                // Checked before the confirmation, by the server's rules (0111), so a yes is never given to a refusal (MED-04).
                AdminFleet.releaseProblem(code, name, url, sha, size, minCode, current?.release?.latestCode, ar)?.let { message = failure(it); return@SabbaqButton }
                val impact = AdminFleet.releaseImpact(current?.adoption.orEmpty(), minCode.toLongOrNull())
                asking = AdminAsk(AdminAsk.Kind.RELEASE, name.ifBlank { code }, impact = impact, minimum = minCode.toLongOrNull()) {
                    scope.launch {
                        busy = true
                        AdminFleet.publishRelease(code.toLongOrNull() ?: 0, name, url, sha, size.toLongOrNull() ?: 0, notesAr, notesEn, minCode.toLongOrNull())
                            .fold({
                                reload++
                                message = success(if (ar) "نُشر التحديث؛ تعرضه الهواتف في فحصها التالي." else "The update is published; phones offer it at their next check.")
                            }, {
                                message = session.failureOf(it, if (ar) "تحقق من الحقول: رابط https ينتهي بـ .apk، وبصمة من 64 خانة، والحد الأدنى لا يتجاوز رقم الإصدار."
                                    else "Check the fields: an https link ending in .apk, a 64-character hash, and a minimum not above the version code.")
                            })
                        busy = false
                    }
                }
            })
        SabbaqButton(stringResource(R.string.ad_reload), onClick = { reload++ }, style = SabbaqButtonStyle.Secondary, enabled = !busy)
    }
}

/**
 * The screens the phones sent by themselves, to check readings without asking a driver: each with
 * why it was sent and, for a rejected offer, what Sabbaq read next to the screen's own numbers.
 */
@Composable
internal fun AdminSamplesCard(session: AdminSession) {
    val ar = LocaleManager.isArabic()
    val scope = rememberCoroutineScope()
    var onlyNew by remember { mutableStateOf(true) }
    // By ride app and by reason (MED-04), and one mark at a time so a double tap is not sent twice.
    var appFilter by remember { mutableStateOf<String?>(null) }
    var reasonFilter by remember { mutableStateOf<String?>(null) }
    var marking by remember { mutableStateOf<Long?>(null) }
    // One sample opened to its tree and its profile test at a time (§8.4).
    var opened by remember { mutableStateOf<Long?>(null) }
    var trial by remember { mutableStateOf("") }
    var trialResult by remember { mutableStateOf<String?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var samples by remember { mutableStateOf<List<AdminFleet.ScreenSample>?>(null) }
    var message by remember { mutableStateOf<AdminNotice?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    // A read in progress shows and holds the refresh (Gemini 279 #209: a second tap read the list twice, with no sign).
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(reload, onlyNew) {
        loading = true
        AdminFleet.samples(if (onlyNew) "new" else null).fold({ samples = it; message = null }, {
            message = session.failureOf(it, if (ar) "تعذر تحميل عيّنات الشاشات." else "Could not load the screen samples.")
        })
        loading = false
    }
    fun reasonText(r: String): String = when {
        r == "check_price" -> if (ar) "طلب رُفض بالأجرة: تحقق أن الأجرة قُرئت صحيحة" else "Rejected on the fare: check the fare was read right"
        r == "check_time" -> if (ar) "طلب رُفض بالوقت: تحقق أن الوقت قُرئ صحيحًا" else "Rejected on the time: check the time was read right"
        r.startsWith("manual_") -> (if (ar) "طلب فات سبّاق وقبله السائق بيده" else "An offer Sabbaq missed and the driver took by hand") +
            AdminFleet.missingPart(r.removePrefix("manual_"), ar)?.let { " · $it" }.orEmpty()
        r.startsWith("miss_") -> (if (ar) "عرض لم يُقرأ كاملًا" else "An offer not read in full") +
            AdminFleet.missingPart(r.removePrefix("miss_"), ar)?.let { " · $it" }.orEmpty()
        r.startsWith("notif_") -> (if (ar) "إشعار عرض من جيني (الشاشة مطفأة أو مقفلة)" else "A Jeeny offer notification (screen off or locked)") +
            AdminFleet.missingPart(r.removePrefix("notif_"), ar)?.let { " · $it" }.orEmpty()
        r.startsWith("not_sent_") -> if (ar) "نقرة لم تُرسل" else "A tap that was not sent"
        r == "confirmation_timeout" || r == "offer_disappeared" -> if (ar) "قبول لم يتأكد" else "An accept not confirmed"
        else -> r
    }
    SabbaqCard(title = stringResource(R.string.ad_screen_samples_from_the_phones),
        modifier = Modifier.testTag("admin-samples")) {
        Text(stringResource(R.string.ad_sent_by_the_phones_themselves),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AssistChip(onClick = { onlyNew = true }, label = { Text((stringResource(R.string.ad_new)) + if (onlyNew) " ✓" else "") })
            AssistChip(onClick = { onlyNew = false }, label = { Text((stringResource(app.sabbaq.R.string.afe_target_all)) + if (!onlyNew) " ✓" else "") })
            TextButton(onClick = { reload++ }, enabled = !loading) { Text(stringResource(app.sabbaq.R.string.sub_refresh)) }
        }
        if (loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        AdminNoticeLine(message)
        val all = samples
        // The reason's kind before its detail («manual_no_minutes» → «manual»).
        fun kind(r: String) = r.substringBefore('_').let { if (it == "check" || it == "not") r.substringBeforeLast('_') else it }
        if (!all.isNullOrEmpty()) {
            Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf<String?>(null) + all.map { it.provider }.distinct()).forEach { p ->
                    SabbaqChip(selected = appFilter == p, onClick = { appFilter = p }, label = { Text(p?.let { AdminFleet.appName(it, ar) } ?: stringResource(app.sabbaq.R.string.afe_target_all)) })
                }
            }
            Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf<String?>(null) + all.map { kind(it.reason) }.distinct()).forEach { k ->
                    SabbaqChip(selected = reasonFilter == k, onClick = { reasonFilter = k }, label = { Text(k ?: stringResource(app.sabbaq.R.string.afe_target_all), maxLines = 1) })
                }
            }
        }
        val list = all?.filter { (appFilter == null || it.provider == appFilter) && (reasonFilter == null || kind(it.reason) == reasonFilter) }
        if (list != null && list.isEmpty()) Text(stringResource(R.string.ad_no_samples), style = MaterialTheme.typography.bodySmall)
        list?.let { AdminCapNote(it.size, AdminFleet.SAMPLES_CAP) }
        list.orEmpty().forEachIndexed { i, smp ->
            if (i > 0) androidx.compose.material3.HorizontalDivider()
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(reasonText(smp.reason), style = MaterialTheme.typography.titleSmall)
                Text("${AdminFleet.appName(smp.provider, ar)} ${ltr(smp.targetVersion)} · ${stringResource(app.sabbaq.R.string.app_name)} ${ltr(smp.appVersion)} · ${formatServerTime(smp.receivedAt)}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                smp.sabbaqRead?.let { read ->
                    // p = fare, m = minutes, s = where the fare came from (cur/near/bare/id).
                    Text((stringResource(R.string.ad_what_sabbaq_read)) + read, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                Text(androidx.compose.runtime.remember(smp.texts) { AdminFleet.readableTexts(smp.texts).take(30).joinToString(" | ") }, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fun mark(status: String) {
                        if (marking != null) return
                        marking = smp.id
                        scope.launch {
                            AdminFleet.markSample(smp.id, status).onSuccess { reload++ }.onFailure {
                                message = session.failureOf(it, if (ar) "تعذر الحفظ." else "Could not save.") }
                            marking = null
                        }
                    }
                    if (smp.status != "reviewed") TextButton(enabled = marking == null, onClick = { mark("reviewed") }) { Text(stringResource(R.string.ad_reviewed)) }
                    if (smp.status != "ignored") TextButton(enabled = marking == null, onClick = { mark("ignored") }) { Text(stringResource(R.string.ad_ignore)) }
                    TextButton(onClick = { opened = if (opened == smp.id) null else smp.id; trialResult = null }) {
                        Text(stringResource(if (opened == smp.id) R.string.ad_sample_tree_hide else R.string.ad_sample_tree))
                    }
                    // The sample as text, to send to Claude Code with a repair request.
                    TextButton(onClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString("${smp.provider} ${smp.targetVersion} · ${smp.reason}\n" + smp.texts.joinToString("\n")))
                        AdminToast.show(info(if (ar) "نُسخت العيّنة." else "The sample was copied."))
                    }) { Text(stringResource(R.string.ad_sample_copy)) }
                }
                if (opened == smp.id) {
                    // The nodes as the phone walked them (● clickable), and a screen profile tried on this sample here, offline.
                    Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                        androidx.compose.runtime.remember(smp.nodes) { AdminFleet.treeLines(smp.nodes) }.forEach {
                            Text(it, style = monoStyle.copy(fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)))
                        }
                    }
                    AdminField(stringResource(R.string.ad_sample_profile), trial, { trial = it.take(20_000) }, maxLength = 20_000, ltr = true,
                        singleLine = false, minLines = 4, textStyle = monoStyle)
                    TextButton(enabled = trial.isNotBlank(), onClick = {
                        val active = app.sabbaq.core.engine.EnginePolicy.DEFAULT
                        trialResult = AdminFleet.tryProfiles(smp, trial, active).fold({ (before, after) ->
                            fun o(x: app.sabbaq.core.engine.SampleReplay.Outcome) = when {
                                x.trip -> if (ar) "رحلة" else "trip"
                                x.accept -> (if (ar) "عرض" else "offer") + " ${x.price ?: "?"} · ${x.minutes ?: "?"}" + (x.profile?.let { " · $it" } ?: "")
                                else -> x.miss ?: (if (ar) "ليس عرضًا" else "not an offer")
                            }
                            (if (ar) "المدمج: " else "Built-in: ") + o(before) + "\n" + (if (ar) "بالملف: " else "With the profile: ") + o(after)
                        }, { (if (ar) "الملف غير صالح: " else "The profile is invalid: ") + ((it as? app.sabbaq.core.engine.EnginePolicy.Invalid)?.errors?.take(3)
                            ?.joinToString("، ") { e -> AdminEngine.errorLabel(e) } ?: it.message.orEmpty()) })
                    }) { Text(stringResource(R.string.ad_sample_try)) }
                    trialResult?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    // Kept as a golden sample (Gemini 279 #141): the built-in reading, once the administrator says it is right,
                    // or «no offer»; no later draft that reads it otherwise is saved.
                    val reading = androidx.compose.runtime.remember(smp.id) {
                        AdminEngine.sampleTree(smp.nodes)?.let { app.sabbaq.core.engine.SampleReplay.read(it, smp.provider, app.sabbaq.core.engine.EngineConfig(), smp.targetVersion) }
                    }
                    val context = androidx.compose.ui.platform.LocalContext.current
                    reading?.let { o ->
                        fun golden(offer: Boolean, trip: Boolean) {
                            if (marking != null) return
                            marking = smp.id
                            scope.launch {
                                AdminFleet.goldenAdd(smp.id, offer, if (offer) o.price else null, if (offer) o.minutes else null, trip).fold(
                                    { ok -> AdminToast.show(if (ok) success(context.getString(R.string.ad_golden_saved)) else failure(context.getString(R.string.ad_golden_failed))) },
                                    { message = session.failureOf(it, context.getString(R.string.ad_golden_failed)) })
                                marking = null
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(enabled = marking == null, onClick = { golden(o.offer && !o.trip, o.trip) }) { Text(stringResource(R.string.ad_golden_right)) }
                            TextButton(enabled = marking == null, onClick = { golden(false, false) }) { Text(stringResource(R.string.ad_golden_no_offer)) }
                        }
                    }
                }
            }
        }
    }
}
