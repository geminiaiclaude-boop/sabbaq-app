package app.sabbaq.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.admin.R
import androidx.compose.ui.res.stringResource
import app.sabbaq.admin.AdminProfile
import app.sabbaq.admin.AdminRepository
import app.sabbaq.admin.int
import app.sabbaq.admin.str
import app.sabbaq.ui.SabbaqButton
import app.sabbaq.ui.SabbaqCard
import kotlinx.coroutines.launch

private const val NEW_PROFILE = ""

/** Whether the editor holds changes the published [saved] profile does not (a new profile: any text). */
internal object AdminProfileEdit {
    fun dirty(body: String, enabled: Boolean, saved: AdminProfile?): Boolean =
        if (saved == null) body.isNotBlank() else body != saved.body || enabled != saved.enabled
}

/**
 * «ملفات التطبيقات»: how Jeeny, Bolt and Petra screens are read. A published profile reaches every
 * driver within 6 hours without a new release, and only when its version is higher than the one
 * already published, so the editor refuses a lower or equal version before it reaches the server.
 */
@Composable
internal fun AdminProfilesSection(session: AdminSession) {
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<List<AdminProfile>?>(null) }
    // Kept over a rotation, the idle lock and a rebuilt process (audit 21 HIGH-04.1).
    var selected by rememberSaveable { mutableStateOf(NEW_PROFILE) }
    var body by rememberSaveable { mutableStateOf("") }
    var enabled by rememberSaveable { mutableStateOf(true) }
    // The text was restored from saved state: the first load keeps it instead of the published one.
    var restored by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<AdminNotice?>(null) }
    var loading by remember { mutableStateOf(false) }
    var publishing by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var selectAfterLoad by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf<AdminAsk?>(null) }
    // A switch of profile or a refresh that would drop typed JSON waits for «discard» first.
    var discarding by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun guarded(action: () -> Unit) {
        if (AdminProfileEdit.dirty(body, enabled, profiles?.firstOrNull { it.id == selected })) discarding = action else action()
    }

    fun select(id: String, list: List<AdminProfile>?) {
        selected = id
        val profile = list?.firstOrNull { it.id == id }
        body = profile?.body.orEmpty()
        enabled = profile?.enabled ?: true
    }

    LaunchedEffect(reload) {
        loading = true
        val published = notice.takeIf { selectAfterLoad != null }
        notice = info(app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_1))
        AdminRepository.profiles().fold(
            onSuccess = { list ->
                profiles = list
                val keep = selectAfterLoad ?: selected.takeIf { id -> id == NEW_PROFILE && body.isNotBlank() || list.any { it.id == id } } ?: list.firstOrNull()?.id ?: NEW_PROFILE
                // An edit kept over a rebuilt screen stays; otherwise the profile as published.
                if (!(restored && keep == selected && selectAfterLoad == null)) select(keep, list)
                restored = true
                notice = published ?: info(
                    if (list.isNotEmpty()) app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_2)
                    else app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_3))
                selectAfterLoad = null
            },
            onFailure = { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_4)) },
        )
        loading = false
    }

    AdminAskDialog(asking) { asking = null }
    discarding?.let { action ->
        AdminConfirm(stringResource(R.string.ad_profile_discard_t), stringResource(R.string.ad_profile_discard),
            stringResource(R.string.ad_profile_discard_yes), onConfirm = action, onDismiss = { discarding = null })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("admin-profiles"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SabbaqCard(title = stringResource(R.string.ad_profiles_title), subtitle = stringResource(R.string.ad_profiles_sub)) {
            val disabledWord = stringResource(R.string.ad_profiles_disabled)
            val options = profiles.orEmpty().map { it.id to stringResource(R.string.ad_profiles_option, it.id, it.version) + (if (it.enabled) "" else " · $disabledWord") } +
                (NEW_PROFILE to stringResource(R.string.ad_profiles_new))
            AdminChoice(stringResource(R.string.ad_profiles_choice), options, selected, onSelect = { id -> if (id != selected) guarded { select(id, profiles) } }, enabled = !publishing)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ad_profiles_enabled), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = !publishing)
            }
            AdminField(stringResource(R.string.ad_profiles_body), body, { body = it }, maxLength = AdminRepository.PROFILE_MAX_CHARS, ltr = true, singleLine = false, minLines = 14,
                textStyle = monoStyle, enabled = !publishing, modifier = Modifier.testTag("admin-profile-body"))
            // Format and check before publishing (HIGH-04.2): the same rules the publish uses.
            TextButton(enabled = body.isNotBlank() && !publishing, onClick = {
                val ar = LocaleManager.isArabic()
                val pretty = runCatching { kotlinx.serialization.json.Json { prettyPrint = true }.let { j -> j.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), j.parseToJsonElement(body)) } }.getOrNull()
                if (pretty != null) body = pretty
                notice = AdminRepository.validateProfile(body, profiles.orEmpty()).fold({ info(app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_5)) }, { failure(it.message ?: "") })
            }) { Text(stringResource(R.string.ad_profiles_format)) }
            AdminNoticeLine(notice)
            SabbaqButton(stringResource(R.string.ad_profiles_publish), busy = publishing, busyText = stringResource(R.string.ad_profiles_publishing), enabled = !loading, modifier = Modifier.testTag("admin-profile-publish"), onClick = {
                val draft = AdminRepository.validateProfile(body, profiles.orEmpty())
                draft.exceptionOrNull()?.let { notice = failure(it.message ?: app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_6)); return@SabbaqButton }
                val profileBody = draft.getOrThrow()
                // What changes against the published profile, in the confirmation (HIGH-04.2).
                val changed = AdminRepository.profileDiff(profileBody, profiles?.firstOrNull { it.id == profileBody.str("id") })
                val ar = LocaleManager.isArabic()
                asking = AdminAsk(AdminAsk.Kind.PROFILE_PUBLISH, "${profileBody.str("id").orEmpty()} · ${profileBody.int("version") ?: ""}",
                    detail = app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_7) + changed.joinToString("، ").ifEmpty { app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_8) }) { scope.launch {
                    publishing = true
                    AdminRepository.publishProfile(profileBody, enabled).fold(
                        onSuccess = {
                            val id = profileBody.str("id").orEmpty()
                            val version = profileBody.int("version")?.toString().orEmpty()
                            notice = success(app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_9, (id).toString(), (version).toString()))
                            selectAfterLoad = id
                            reload++
                        },
                        onFailure = {
                            notice = if (app.sabbaq.network.SupabaseClient.featureFailureOf(it) == app.sabbaq.network.SupabaseClient.FeatureFailure.REJECTED)
                                failure(app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_10))
                            else session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_11))
                        },
                    )
                    publishing = false
                } }
            })
            TextButton(onClick = { guarded { reload++ } }, enabled = !loading && !publishing) { Text(stringResource(R.string.ad_profiles_refresh)) }
            // A wrong profile reaches every phone: the one before it comes back into the editor in a tap, and is
            // published through the same checks and confirmation (Gemini 279 #208).
            val current = profiles?.firstOrNull { it.id == selected }
            if (current != null) TextButton(enabled = !loading && !publishing, modifier = Modifier.testTag("admin-profile-previous"), onClick = {
                guarded {
                    scope.launch {
                        AdminRepository.previousProfile(current.id, current.version).fold(
                            onSuccess = { draft ->
                                if (draft == null) notice = info(app.sabbaq.admin.AdminText.get(R.string.ad_profile_no_previous))
                                else { body = draft.first; enabled = draft.second; notice = info(app.sabbaq.admin.AdminText.get(R.string.ad_profile_previous_loaded)) }
                            },
                            onFailure = { notice = session.failureOf(it, app.sabbaq.admin.AdminText.get(R.string.adm_t_prof_4)) },
                        )
                    }
                }
            }) { Text(stringResource(R.string.ad_profile_previous)) }
        }
    }
}
