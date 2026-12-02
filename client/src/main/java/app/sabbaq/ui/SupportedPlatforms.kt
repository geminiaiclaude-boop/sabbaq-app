package app.sabbaq.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.sabbaq.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import app.sabbaq.core.Profiles
import app.sabbaq.service.ProfileRepository
import app.sabbaq.service.RideAppScanner
import app.sabbaq.ui.theme.sabbaqEntrance
import app.sabbaq.ui.theme.tilt3D

/**
 * The ride-hailing apps Sabbaq works with, read from the same bundled profiles the
 * acceptance engine uses, so what the driver sees is exactly what is supported. Names only:
 * no third-party logos are used.
 */
internal data class SupportedPlatform(val id: String, val brand: String, val packages: List<String>, val tint: Color)

internal object SupportedPlatforms {
    private val tints = mapOf("bolt" to Color(0xFF34D186), "jeeny" to Color(0xFF7B61FF), "petra" to Color(0xFFE0A33A))

    val all: List<SupportedPlatform> by lazy {
        runCatching { Profiles.bundled() }.getOrDefault(emptyList()).map { profile ->
            SupportedPlatform(
                id = profile.id,
                brand = brandOf(profile.name),
                packages = profile.packages,
                tint = tints[profile.id] ?: Color(0xFF22C55E),
            )
        }
    }

    /** "Bolt Driver" → "Bolt", "PetraRide Captain" → "PetraRide": the brand drivers know. */
    fun brandOf(profileName: String): String =
        profileName.replace(Regex("\\s+(Driver|Captain|Partner)$", RegexOption.IGNORE_CASE), "").trim()

    /** Where a platform is on this phone, as far as Sabbaq's accessibility service is concerned. */
    enum class Presence { READABLE, OTHER_PROFILE, UNKNOWN_PACKAGE, MISSING }

    fun presence(context: Context): Map<String, Presence> {
        val scan = RideAppScanner.scan(context, ProfileRepository.current())
        return all.associate { platform ->
            platform.id to when {
                scan.readable(platform.id) -> Presence.READABLE
                scan.otherProfile.any { it.provider == platform.id } -> Presence.OTHER_PROFILE
                scan.unknownPackage.any { it.provider == platform.id } -> Presence.UNKNOWN_PACKAGE
                else -> Presence.MISSING
            }
        }
    }
}

/**
 * «يعمل مع»: one raised tile per platform with its initial on a coloured coin. With
 * [detectInstalled] each tile also says whether that app is on this phone; a caller that has already read it passes
 * [known] (audit 04 7.2: the dashboard card scanned the installed apps twice on every return).
 */
@Composable
internal fun SupportedPlatformsRow(
    modifier: Modifier = Modifier,
    detectInstalled: Boolean = false,
    onHero: Boolean = false,
    known: Map<String, SupportedPlatforms.Presence>? = null,
) {
    val platforms = SupportedPlatforms.all
    if (platforms.isEmpty()) return
    val presence = known ?: rememberPresence(detectInstalled)
    val colors = MaterialTheme.colorScheme
        val worksWithDesc = stringResource(R.string.platforms_works_with_desc, platforms.joinToString(stringResource(R.string.list_separator)) { it.brand })
    Row(
        modifier
            .fillMaxWidth()
            .semantics { contentDescription = worksWithDesc },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        platforms.forEachIndexed { index, platform ->
            val state = presence[platform.id] ?: SupportedPlatforms.Presence.MISSING
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (onHero) Color.White.copy(alpha = 0.12f) else colors.surface,
                contentColor = if (onHero) Color.White else colors.onSurface,
                shadowElevation = if (onHero) 0.dp else 8.dp,
                modifier = Modifier
                    .weight(1f)
                    .sabbaqEntrance(index)
                    .tilt3D(maxDegrees = 10f, idle = false, restX = 6f),
            ) {
                Column(Modifier.padding(vertical = 14.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .shadow(8.dp, CircleShape, spotColor = platform.tint)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(listOf(platform.tint, platform.tint.copy(alpha = 0.7f)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(platform.brand.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = Color.White)
                    }
                    Text(platform.brand, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 1)
                    if (detectInstalled) when (state) {
                        SupportedPlatforms.Presence.READABLE -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = colors.primary, modifier = Modifier.size(14.dp))
                            Text(stringResource(R.string.platform_installed), style = MaterialTheme.typography.labelSmall, color = colors.primary)
                        }
                        SupportedPlatforms.Presence.OTHER_PROFILE ->
                            Text(stringResource(R.string.platform_other_profile), style = MaterialTheme.typography.labelSmall, color = colors.error, textAlign = TextAlign.Center)
                        SupportedPlatforms.Presence.UNKNOWN_PACKAGE ->
                            Text(stringResource(R.string.platform_unsupported_version), style = MaterialTheme.typography.labelSmall, color = colors.error, textAlign = TextAlign.Center)
                        SupportedPlatforms.Presence.MISSING -> {
                            Text(stringResource(R.string.platform_not_installed), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                            // Its store page in one tap (audit 32-09): the store app, else the web page.
                            val context = androidx.compose.ui.platform.LocalContext.current
                            platform.packages.firstOrNull()?.let { pkg ->
                                androidx.compose.material3.TextButton(onClick = {
                                    val market = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    val web = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { context.startActivity(market) }.recoverCatching { context.startActivity(web) }
                                        .onFailure { android.widget.Toast.makeText(context, context.getString(R.string.link_open_failed), android.widget.Toast.LENGTH_SHORT).show() }
                                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.platform_get_app), style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Which ride apps are installed, read again each time the screen comes back: read once, a driver who installed or
 * updated Jeeny from this card still saw «غير مثبت» on return.
 */
@Composable
private fun rememberPresence(detect: Boolean): Map<String, SupportedPlatforms.Presence> {
    val context = LocalContext.current
    // Package lookups on the IO threads, on start and on every return (audit 04 7.2: on the main thread while composing).
    suspend fun read() = if (!detect) emptyMap() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { SupportedPlatforms.presence(context) }.getOrDefault(emptyMap())
    }
    var resumes by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { resumes++ }
    val presence by androidx.compose.runtime.produceState(emptyMap(), detect, resumes) { value = read() }
    return presence
}

/** A card for the dashboard: what is supported, what is installed, and what to do if none is. */
@Composable
internal fun SupportedPlatformsCard(modifier: Modifier = Modifier) {
    val presence = rememberPresence(true)
    val conj = stringResource(R.string.list_conjunction)
    fun brands(state: SupportedPlatforms.Presence) =
        SupportedPlatforms.all.filter { presence[it.id] == state }.joinToString(conj) { it.brand }
    val otherProfile = brands(SupportedPlatforms.Presence.OTHER_PROFILE)
    val unknownPackage = brands(SupportedPlatforms.Presence.UNKNOWN_PACKAGE)
    val anyReadable = presence.values.any { it == SupportedPlatforms.Presence.READABLE }
    SabbaqCard(
        title = stringResource(R.string.platforms_card_title),
        subtitle = if (anyReadable) stringResource(R.string.platforms_card_readable)
            else stringResource(R.string.platforms_card_none),
        modifier = modifier,
    ) {
        SupportedPlatformsRow(detectInstalled = true, known = presence)
        if (otherProfile.isNotEmpty()) SabbaqMessage(
            stringResource(R.string.platforms_other_profile, otherProfile),

            isError = true,
        )
        if (unknownPackage.isNotEmpty()) SabbaqMessage(
            stringResource(R.string.platforms_unknown_package, unknownPackage),
            isError = true,
        )
    }
}
