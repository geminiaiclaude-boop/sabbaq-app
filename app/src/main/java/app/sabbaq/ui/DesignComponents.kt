package app.sabbaq.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.sabbaq.R
import app.sabbaq.ui.theme.LocalSabbaqBrand
import app.sabbaq.ui.theme.LocalReducedMotion
import app.sabbaq.ui.theme.SabbaqMotion
import androidx.compose.ui.res.stringResource
import app.sabbaq.ui.theme.pressDepth
import app.sabbaq.ui.theme.tilt3D

/** Message tone; drives colour, icon and the screen-reader announcement together. */
enum class SabbaqTone { Info, Success, Error }

/** The brand mark of the design lab: a white tile with the navy radar, beside the name. */
@Composable
internal fun SabbaqBrand(compact: Boolean = false, onHero: Boolean = false) {
    val brand = LocalSabbaqBrand.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val tile = RoundedCornerShape(if (compact) 10.dp else 14.dp)
        Box(
            Modifier
                .size(if (compact) 40.dp else 56.dp)
                .shadow(if (onHero) 6.dp else 3.dp, tile, spotColor = Color.Black.copy(alpha = 0.28f))
                .clip(tile)
                .background(Color.White)
                .then(if (onHero) Modifier else Modifier.border(1.dp, brand.cardRim, tile)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Radar, contentDescription = null, tint = brand.cardHeader, modifier = Modifier.size(if (compact) 22.dp else 30.dp))
        }
        Column {
            Text(stringResource(R.string.app_name), style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                color = if (onHero) brand.onHero else MaterialTheme.colorScheme.onBackground,
                // The name is one word: never broken into a column of letters when space is short.
                maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible)
            if (!compact) Text(stringResource(R.string.app_tagline), style = MaterialTheme.typography.bodyMedium,
                color = if (onHero) brand.onHeroMuted else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * A page's title and its explanation, the same on every page (owner, 2026-10-31): the title bold
 * beside the signature bar, and the explanation in a soft grey panel with an info mark, so the
 * page's rule reads as guidance instead of faint grey text. [extra] sits under the panel.
 */
@Composable
internal fun SabbaqPageHeader(title: String, intro: String? = null, modifier: Modifier = Modifier, extra: @Composable (() -> Unit)? = null) {
    val brand = LocalSabbaqBrand.current
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(width = 6.dp, height = 28.dp).clip(RoundedCornerShape(50)).background(brand.signature))
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() })
        }
        intro?.let {
            androidx.compose.material3.Surface(
                shape = MaterialTheme.shapes.medium,
                color = colors.surfaceVariant,
                border = BorderStroke(1.dp, brand.cardRim),
                modifier = Modifier.fillMaxWidth().testTag("page-intro"),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Info, contentDescription = null, tint = colors.primary,
                        modifier = Modifier.size(20.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                }
            }
        }
        extra?.invoke()
    }
}

@Composable
internal fun SabbaqSectionTitle(title: String, subtitle: String? = null) {
    val brand = LocalSabbaqBrand.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(width = 5.dp, height = 22.dp).clip(RoundedCornerShape(50)).background(brand.signature))
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/**
 * The three approved cards of the app (owner, 2026-11-10: «البطاقات الثلاثة فقط معتمدة»):
 * - [Header]: the main card, a navy title strip glued inside its top edge;
 * - [Plain]: the separate card with no strip and a firmer grey rim, for a short status or a lone action;
 * - [Muted]: the supporting card, the same strip in dark grey, for help, diagnosis and advanced options.
 */
enum class SabbaqCardStyle { Header, Plain, Muted }

/**
 * Every card in the app. With no [style] a card with a title is [SabbaqCardStyle.Header] and one
 * without is [SabbaqCardStyle.Plain]. [destructive] turns the strip and rim red. [onClick] makes
 * the whole card one button.
 */
@Composable
internal fun SabbaqCard(
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    style: SabbaqCardStyle? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    val resolved = style ?: if (title != null) SabbaqCardStyle.Header else SabbaqCardStyle.Plain
    val shape = MaterialTheme.shapes.large
    val plain = resolved == SabbaqCardStyle.Plain
    val rim = when {
        destructive -> colors.error.copy(alpha = 0.45f)
        plain -> brand.plainRim
        else -> brand.cardRim
    }
    val rimBottom = when {
        destructive -> colors.error.copy(alpha = 0.65f)
        plain -> brand.plainRimBottom
        else -> brand.cardRimBottom
    }
    // The rim is heavier at the bottom: the card sits on a strip of the darker rim colour.
    Box(
        modifier
            .fillMaxWidth()
            .shadow(8.dp, shape, ambientColor = Color.Black.copy(alpha = 0.05f), spotColor = Color.Black.copy(alpha = 0.10f))
            .clip(shape)
            .background(rimBottom)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick) else Modifier)
            .padding(bottom = if (plain) 2.dp else 1.dp),
    ) {
        Surface(shape = shape, color = colors.surface, border = BorderStroke(if (plain) 2.5.dp else 1.5.dp, rim)) {
            Column(Modifier.fillMaxWidth()) {
                if (title != null && !plain) {
                    val strip = when {
                        destructive -> colors.error
                        resolved == SabbaqCardStyle.Muted -> brand.cardHeaderMuted
                        else -> brand.cardHeader
                    }
                    val ink = if (destructive) colors.onError else brand.onCardHeader
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp))
                            .background(strip)
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (icon != null && subtitle == null) Icon(icon, null, tint = ink, modifier = Modifier.size(20.dp))
                        Text(title, style = MaterialTheme.typography.titleMedium, color = ink, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f).semantics { heading() })
                    }
                }
                Column(
                    Modifier.padding(start = 18.dp, end = 18.dp, top = if (plain) 20.dp else 16.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (plain && title != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (icon != null) SabbaqIconBadge(icon, destructive = destructive)
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
                        }
                    } else if (subtitle != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (icon != null) SabbaqIconBadge(icon, destructive = destructive)
                        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                    }
                    content()
                }
            }
        }
    }
}

/** The card's icon coin: a light grey disc with a soft rim and the navy glyph. */
@Composable
internal fun SabbaqIconBadge(icon: ImageVector, modifier: Modifier = Modifier, destructive: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    val fill = if (destructive) colors.errorContainer else brand.badgeFill
    val rim = if (destructive) colors.error.copy(alpha = 0.4f) else brand.badgeRim
    Box(modifier.size(46.dp).shadow(2.dp, CircleShape, spotColor = Color.Black.copy(alpha = 0.10f)).clip(CircleShape)
        .background(fill).border(1.5.dp, rim, CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (destructive) colors.onErrorContainer else colors.primary, modifier = Modifier.size(22.dp))
    }
}

/**
 * The deep navy surface for the one most important area of a screen (status hero, sign-in
 * welcome), the colour of the top and bottom bars. Use at most once per screen so it keeps its
 * weight. It leans slightly toward the finger, and can carry the live radar [scene] behind its
 * content ([sceneActive] speeds it up while monitoring runs).
 */
@Composable
internal fun SabbaqHeroSurface(
    modifier: Modifier = Modifier,
    scene: Boolean = true,
    sceneActive: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val brand = LocalSabbaqBrand.current
    val shape = MaterialTheme.shapes.extraLarge
    Surface(
        modifier
            .fillMaxWidth()
            .tilt3D(maxDegrees = 3f, idle = false)
            .shadow(16.dp, shape, ambientColor = brand.heroStart.copy(alpha = 0.4f), spotColor = brand.heroStart.copy(alpha = 0.5f)),
        shape = shape, color = brand.heroStart, contentColor = brand.onHero,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
    ) {
        Box(Modifier.background(Brush.verticalGradient(listOf(brand.heroEnd, brand.heroStart)))) {
            if (scene) SabbaqRadarScene(active = sceneActive, pins = false, modifier = Modifier.matchParentSize().graphicsLayer { alpha = 0.4f })
            Column(
                Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

/**
 * Status message whose appearance is tied to a real outcome. A success or error
 * icon "settles" with a short spring so the result reads at a glance.
 */
@Composable
internal fun SabbaqMessage(message: String, isError: Boolean = false, modifier: Modifier = Modifier, tone: SabbaqTone? = null) {
    val resolved = tone ?: if (isError) SabbaqTone.Error else SabbaqTone.Info
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    val (container, content) = when (resolved) {
        SabbaqTone.Error -> colors.errorContainer to colors.onErrorContainer
        SabbaqTone.Success -> brand.successContainer to brand.onSuccessContainer
        SabbaqTone.Info -> colors.primaryContainer to colors.onPrimaryContainer
    }
    val reduced = LocalReducedMotion.current
    val iconScale = remember(message, resolved) { Animatable(if (reduced || resolved == SabbaqTone.Info) 1f else 0.4f) }
    LaunchedEffect(message, resolved) {
        if (iconScale.value < 1f) iconScale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium))
    }
    Surface(modifier.fillMaxWidth().semantics { liveRegion = if (resolved == SabbaqTone.Error) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium, color = container, contentColor = content) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(
                when (resolved) {
                    SabbaqTone.Error -> Icons.Outlined.ErrorOutline
                    SabbaqTone.Success -> Icons.Outlined.CheckCircle
                    SabbaqTone.Info -> Icons.Outlined.Info
                },
                null,
                Modifier.size(20.dp).graphicsLayer { scaleX = iconScale.value; scaleY = iconScale.value },
            )
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}

/** Shows/hides a [SabbaqMessage] with a height-and-fade change instead of a layout jump. */
@Composable
internal fun SabbaqAnimatedMessage(message: String?, tone: SabbaqTone, modifier: Modifier = Modifier) {
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        visible = message != null,
        modifier = modifier,
        enter = if (reduced) fadeIn(tween(0)) else expandVertically(tween(SabbaqMotion.MEDIUM, easing = SabbaqMotion.Emphasized)) + fadeIn(tween(SabbaqMotion.MEDIUM)),
        exit = if (reduced) fadeOut(tween(0)) else shrinkVertically(tween(SabbaqMotion.SHORT)) + fadeOut(tween(SabbaqMotion.SHORT)),
    ) {
        // Keep the last text while collapsing so the exit animation is not empty.
        val shown = remember { mutableLastNonNull<String>() }
        message?.let { shown.value = it }
        shown.value?.let { SabbaqMessage(it, tone = tone) }
    }
}

private class LastNonNull<T>(var value: T?)
private fun <T> mutableLastNonNull() = LastNonNull<T>(null)

/**
 * The running/stopped state as the design lab's single state button: navy with a live green dot
 * when [ready], soft grey with a grey dot otherwise.
 */
@Composable
internal fun SabbaqStatusPill(text: String, ready: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    val shape = MaterialTheme.shapes.medium
    Surface(modifier.shadow(if (ready) 6.dp else 2.dp, shape, spotColor = brand.cardHeader.copy(alpha = 0.3f)), shape = shape,
        color = if (ready) brand.cardHeader else colors.surfaceVariant,
        contentColor = if (ready) brand.onCardHeader else colors.onSurfaceVariant,
        border = BorderStroke(if (ready) 1.dp else 1.5.dp, if (ready) Color.White.copy(alpha = 0.18f) else colors.outlineVariant)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SabbaqStatusDot(ready)
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** The state dot: glowing green while running, flat grey when stopped. */
@Composable
internal fun SabbaqStatusDot(on: Boolean, modifier: Modifier = Modifier) {
    val brand = LocalSabbaqBrand.current
    Box(modifier.size(11.dp)
        .then(if (on) Modifier.shadow(6.dp, CircleShape, ambientColor = brand.liveDot, spotColor = brand.liveDot) else Modifier)
        .clip(CircleShape).background(if (on) brand.liveDot else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)))
}

/**
 * The tab and filter chip of the design lab: navy with white text when chosen, soft grey with
 * dark text otherwise, 16dp corners. Every choice chip in the app is this one.
 */
@Composable
internal fun SabbaqChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalSabbaqBrand.current
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier.then(if (selected) Modifier.shadow(5.dp, MaterialTheme.shapes.medium, spotColor = brand.cardHeader.copy(alpha = 0.35f)) else Modifier),
        enabled = enabled,
        leadingIcon = leadingIcon,
        shape = MaterialTheme.shapes.medium,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = colors.surfaceVariant,
            labelColor = colors.onSurface,
            iconColor = colors.onSurface,
            selectedContainerColor = colors.primary,
            selectedLabelColor = colors.onPrimary,
            selectedLeadingIconColor = colors.onPrimary,
            selectedTrailingIconColor = colors.onPrimary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled, selected = selected,
            borderColor = colors.surface, selectedBorderColor = Color.White.copy(alpha = 0.12f),
            borderWidth = 1.dp, selectedBorderWidth = 1.dp,
        ),
    )
}

enum class SabbaqButtonStyle { Primary, Secondary, Text, Destructive }

/**
 * The one button used across the app: consistent height, 16dp corners, press depth, and an inline
 * busy state that swaps label and spinner in place so the layout never jumps. Primary is the navy
 * action; Secondary the soft grey one with a grey rim.
 */
@Composable
internal fun SabbaqButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: SabbaqButtonStyle = SabbaqButtonStyle.Primary,
    enabled: Boolean = true,
    busy: Boolean = false,
    busyText: String? = null,
    icon: ImageVector? = null,
    fillWidth: Boolean = true,
    colors: ButtonColors? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.medium
    val sized = modifier
        .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
        .heightIn(min = 52.dp)
        .pressDepth(interaction)
    val label: @Composable RowScope.() -> Unit = {
        AnimatedContent(
            targetState = busy,
            transitionSpec = { fadeIn(tween(SabbaqMotion.SHORT)) togetherWith fadeOut(tween(SabbaqMotion.SHORT)) },
            label = "button-busy",
        ) { isBusy ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                if (isBusy) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(busyText ?: text)
                } else {
                    icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
                    Text(text)
                }
            }
        }
    }
    val active = enabled && !busy
    val scheme = MaterialTheme.colorScheme
    val lift = ButtonDefaults.buttonElevation(defaultElevation = 3.dp, pressedElevation = 1.dp, disabledElevation = 0.dp)
    when (style) {
        SabbaqButtonStyle.Primary -> Button(onClick, sized, active, shape = shape, interactionSource = interaction, elevation = lift,
            colors = colors ?: ButtonDefaults.buttonColors(), content = label)
        SabbaqButtonStyle.Destructive -> Button(onClick, sized, active, shape = shape, interactionSource = interaction, elevation = lift,
            colors = colors ?: ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError), content = label)
        SabbaqButtonStyle.Secondary -> {
            val resolved = colors ?: ButtonDefaults.outlinedButtonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface)
            OutlinedButton(onClick, sized, active, shape = shape, interactionSource = interaction, colors = resolved,
                border = BorderStroke(1.5.dp, if (active) scheme.outlineVariant.copy(alpha = 1f) else scheme.outlineVariant.copy(alpha = 0.5f)),
                content = label)
        }
        SabbaqButtonStyle.Text -> TextButton(onClick, sized, active, shape = shape, interactionSource = interaction,
            colors = colors ?: ButtonDefaults.textButtonColors(), content = label)
    }
}
