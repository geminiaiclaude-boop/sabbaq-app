package app.sabbaq.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.sabbaq.LocaleManager
import app.sabbaq.R
import app.sabbaq.celebrate.CelebrationCenter
import app.sabbaq.celebrate.CelebrationMoment
import app.sabbaq.celebrate.Occasion
import app.sabbaq.network.SubscriptionSnapshot
import app.sabbaq.ui.theme.LocalReducedMotion
import app.sabbaq.ui.theme.LocalSabbaqBrand
import app.sabbaq.voice.VoiceAnnouncer
import app.sabbaq.voice.VoiceKind
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay

/** The screens that grant access call this; the celebration layer decides what, where and when. */
internal object Celebrations {
    fun accessGranted(snapshot: SubscriptionSnapshot?) = CelebrationCenter.accessGranted(snapshot)
}

/** Each occasion's look: its accent colour and emblem, so no two moments feel the same. */
internal object CelebrationTheme {
    fun accent(o: Occasion): Color = when (o) {
        Occasion.TRIAL_STARTED -> Color(0xFF64B5F6)
        Occasion.SUBSCRIBED, Occasion.UPGRADED -> Color(0xFFF2C14E)
        Occasion.EXTENDED -> Color(0xFF66BB6A)
        Occasion.REACTIVATED -> Color(0xFFB39DDB)
        Occasion.FIRST_ACCEPT -> Color(0xFFFFB74D)
        Occasion.ACCEPT_MILESTONE -> Color(0xFFFF8A65)
    }

    fun icon(o: Occasion): ImageVector = when (o) {
        Occasion.TRIAL_STARTED -> Icons.Outlined.RocketLaunch
        Occasion.SUBSCRIBED -> Icons.Outlined.WorkspacePremium
        Occasion.UPGRADED -> Icons.Outlined.Verified
        Occasion.EXTENDED -> Icons.Outlined.EventAvailable
        Occasion.REACTIVATED -> Icons.Outlined.Celebration
        Occasion.FIRST_ACCEPT, Occasion.ACCEPT_MILESTONE -> Icons.Outlined.EmojiEvents
    }
}

/** Wording and numbers, kept pure for tests; Arabic and English for every occasion. */
internal object CelebrationCopy {
    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

    fun headline(m: CelebrationMoment): String = when (m.occasion) {
        Occasion.TRIAL_STARTED -> t("انطلقت تجربتك في سبّاق", "Your Sabbaq trial has started")
        Occasion.SUBSCRIBED -> t("مبروك! أنت الآن من سائقي سبّاق", "Congratulations! You are now a Sabbaq driver")
        Occasion.UPGRADED -> t("رقّيت إلى عضوية سبّاق الكاملة", "You upgraded to the full Sabbaq membership")
        Occasion.EXTENDED -> t("أُضيف إلى اشتراكك ${ArabicCount.days(m.addedDays ?: 0)}", "${ArabicCount.days(m.addedDays ?: 0)} added to your subscription")
        Occasion.REACTIVATED -> t("أهلًا بعودتك! سبّاق معك من جديد", "Welcome back! Sabbaq is with you again")
        Occasion.FIRST_ACCEPT -> t("أول طلب قبله سبّاق لك!", "The first order Sabbaq accepted for you!")
        Occasion.ACCEPT_MILESTONE -> t("${ArabicCount.orders(m.count ?: 0)} قبلها سبّاق لك", "${ArabicCount.orders(m.count ?: 0)} Sabbaq accepted for you")
    }

    fun badge(m: CelebrationMoment): String = when (m.occasion) {
        Occasion.TRIAL_STARTED -> t("تجربة كاملة المزايا", "Full-featured trial")
        Occasion.SUBSCRIBED -> t("عضوية سبّاق المميّزة", "Sabbaq premium membership")
        Occasion.UPGRADED -> t("من التجربة إلى العضوية", "From trial to membership")
        Occasion.EXTENDED -> t("تمديد", "Extension")
        Occasion.REACTIVATED -> t("عودة العضوية", "Membership back")
        Occasion.FIRST_ACCEPT -> t("البداية", "The start")
        Occasion.ACCEPT_MILESTONE -> t("إنجاز", "Milestone")
    }

    /** What the gain means for the driver, one line under the headline. */
    fun message(m: CelebrationMoment): String = when (m.occasion) {
        Occasion.TRIAL_STARTED -> t("كل مزايا سبّاق مفتوحة لك طوال التجربة. اضبط شروطك ودع سبّاق يلتقط الطلبات المناسبة.",
            "Every Sabbaq feature is open for the whole trial. Set your conditions and let Sabbaq grab the right orders.")
        Occasion.SUBSCRIBED, Occasion.UPGRADED -> t("سبّاق يعمل الآن من أجلك دون انقطاع: يقرأ كل طلب ويقبل ما يناسب شروطك.",
            "Sabbaq now works for you without a break: it reads every order and accepts what fits your conditions.")
        Occasion.EXTENDED -> t("أيام جديدة من القبول التلقائي، دون أي توقف.", "New days of automatic accepting, without any stop.")
        Occasion.REACTIVATED -> t("كل إعداداتك وشروطك كما تركتها. شغّل المتابعة وعد إلى الطلبات.",
            "Your settings and conditions are as you left them. Start monitoring and get back to the orders.")
        Occasion.FIRST_ACCEPT -> t("قرأ سبّاق الطلب، وطابق شروطك، وقبله لك. هذه بداية الطريق.",
            "Sabbaq read the order, matched your conditions and accepted it for you. This is the start.") + winProof(m)
        Occasion.ACCEPT_MILESTONE -> t("كل طلب منها قبله سبّاق لك في لحظته. استمر!", "Each one accepted for you the moment it came. Keep going!")
    }

    /** The first accept's proof: the time from the offer on screen to Sabbaq's tap, when it was measured. */
    fun winProof(m: CelebrationMoment): String = m.tapMs?.let { ms ->
        val s = String.format(java.util.Locale.US, "%.2f", ms / 1000.0)
        t(" قبله في $s ثانية من ظهوره على شاشتك.", " It was accepted $s seconds after it appeared on your screen.")
    }.orEmpty()

    fun spoken(m: CelebrationMoment): String = headline(m) + ". " + message(m)

    fun notificationTitle(m: CelebrationMoment): String = "🎉 " + headline(m)

    fun notificationText(m: CelebrationMoment): String = (validity(m.until, Instant.now())?.let { "$it. " } ?: "") +
        t("افتح سبّاق لتحتفل معنا.", "Open Sabbaq to celebrate with us.")

    /** The main button: what to do next for this occasion. */
    fun primary(m: CelebrationMoment): String = when (m.occasion) {
        Occasion.TRIAL_STARTED, Occasion.SUBSCRIBED, Occasion.UPGRADED, Occasion.REACTIVATED -> t("لنبدأ", "Let's go")
        else -> t("رائع", "Great")
    }

    /** Whole days left, rounded up, so "29 days and 3 hours" reads as 30. */
    fun daysLeft(until: Instant, now: Instant): Long {
        val millis = Duration.between(now, until).toMillis()
        if (millis <= 0) return 0
        val day = 24 * 60 * 60 * 1000L
        return (millis + day - 1) / day
    }

    fun validity(until: Instant?, now: Instant): String? {
        until ?: return null
        val days = daysLeft(until, now)
        if (days <= 0) return null
        val date = DateTimeFormatter.ofPattern("d MMMM yyyy", sabbaqDateLocale())
            .withZone(ZoneId.of("Asia/Riyadh"))
            .format(until)
        return if (LocaleManager.isArabic()) "فعّال حتى $date · ${ArabicCount.days(days.toInt())}"
        else "Active until $date · ${ArabicCount.days(days.toInt())}"
    }
}

private data class Confetto(val x: Float, val delay: Float, val speed: Float, val sway: Float, val spin: Float, val color: Color, val wide: Boolean)

/** The celebration on screen: the full ceremony for the big moments, a banner for the small ones. */
@Composable
internal fun CelebrationHost(moment: CelebrationMoment, onDone: () -> Unit, onSubscribe: () -> Unit) {
    if (moment.major) ActivationCelebration(moment, onDone, onSubscribe.takeIf { moment.occasion == Occasion.TRIAL_STARTED })
    else CelebrationBanner(moment, onDone)
}

/**
 * Full-screen ceremony: the occasion's emblem turns into view in 3D with a glow in its own colour,
 * confetti falls, and the driver sees what they gained and until when. A short vibration and the
 * spoken line (subject to the driver's voice settings) mark the moment. With reduced motion the
 * same content appears without movement.
 */
@Composable
internal fun ActivationCelebration(moment: CelebrationMoment, onDone: () -> Unit, onSubscribe: (() -> Unit)? = null) {
    val brand = LocalSabbaqBrand.current
    val reduced = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val accent = CelebrationTheme.accent(moment.occasion)
    val gold = Color(0xFFF2C14E)
    BackHandler(onBack = onDone)

    // One pair per celebration: the next one in a row plays from the start (audit A5-29).
    val reveal = remember(moment) { Animatable(if (reduced) 1f else 0f) }
    val medalTurn = remember(moment) { Animatable(if (reduced) 0f else 180f) }
    LaunchedEffect(moment) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        VoiceAnnouncer.announce(VoiceKind.Status, CelebrationCopy.spoken(moment))
        if (!reduced) medalTurn.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessVeryLow))
    }
    LaunchedEffect(moment) { if (!reduced) reveal.animateTo(1f, tween(900)) }
    // «Reduce motion»: no endless motion at all, the confetti still and the glow full (audit A5-04).
    // Read only where they are drawn (audit 04 4/5.2): read here, the whole ceremony was composed again 60 times a second.
    val fallState: androidx.compose.runtime.State<Float>?
    val glowState: androidx.compose.runtime.State<Float>?
    if (reduced) { fallState = null; glowState = null } else {
        val loop = rememberInfiniteTransition(label = "celebration")
        fallState = loop.animateFloat(0f, 1f, infiniteRepeatable(tween(4_200, easing = LinearEasing)), label = "confetti")
        glowState = loop.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1_400), RepeatMode.Reverse), label = "glow")
    }
    val confetti = remember(moment.occasion) {
        val random = Random(moment.occasion.ordinal + 7)
        val palette = listOf(accent, gold, brand.heroAccent, Color.White, Color(0xFFFF8A65))
        List(70) {
            Confetto(random.nextFloat(), random.nextFloat(), 0.7f + random.nextFloat() * 0.6f, random.nextFloat() * 2f - 1f,
                random.nextFloat() * 720f - 360f, palette[it % palette.size], random.nextBoolean())
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(brand.heroStart, brand.heroEnd)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .semantics { liveRegion = LiveRegionMode.Assertive }
            .testTag("celebration-${moment.occasion.name.lowercase()}"),
    ) {
        if (!reduced) {
            Canvas(Modifier.fillMaxSize()) {
                val fall = fallState?.value ?: 0f
                confetti.forEach { c ->
                    val t = ((fall * c.speed + c.delay) % 1f)
                    val y = -20f * density + t * (size.height + 40f * density)
                    val x = c.x * size.width + sin((t * 2f * PI + c.delay * 6f).toFloat()) * 18f * density * c.sway
                    val w = (if (c.wide) 10f else 6f) * density
                    val h = (if (c.wide) 5f else 9f) * density
                    rotate(degrees = c.spin * t, pivot = Offset(x, y)) {
                        drawRect(c.color.copy(alpha = 0.9f), topLeft = Offset(x - w / 2, y - h / 2), size = Size(w, h))
                    }
                }
            }
        }

        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(196.dp)) {
                Canvas(Modifier.size(196.dp)) {
                    val glow = glowState?.value ?: 1f
                    drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.45f * glow), Color.Transparent)), radius = size.minDimension / 2f)
                }
                Box(
                    Modifier.size(132.dp)
                        .graphicsLayer { rotationY = medalTurn.value; cameraDistance = 12f * density }
                        .shadow(24.dp, CircleShape, spotColor = accent)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.75f), accent, accent.copy(red = accent.red * 0.7f, green = accent.green * 0.7f, blue = accent.blue * 0.7f)))),
                    contentAlignment = Alignment.Center,
                ) {
                    if (moment.occasion == Occasion.SUBSCRIBED || moment.occasion == Occasion.UPGRADED) {
                        Image(painterResource(R.drawable.ic_launcher), contentDescription = null, modifier = Modifier.size(104.dp).clip(CircleShape))
                    } else {
                        Icon(CelebrationTheme.icon(moment.occasion), contentDescription = null, tint = Color.White, modifier = Modifier.size(72.dp))
                    }
                }
            }

            Surface(shape = RoundedCornerShape(50), color = accent.copy(alpha = 0.18f), contentColor = accent) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(CelebrationTheme.icon(moment.occasion), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(CelebrationCopy.badge(moment), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
            }

            Text(
                CelebrationCopy.headline(moment),
                style = MaterialTheme.typography.headlineMedium, color = brand.onHero, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }.graphicsLayer {
                    alpha = reveal.value
                    translationY = (1f - reveal.value) * 24f * density
                },
            )
            CelebrationCopy.validity(moment.until, Instant.now())?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, color = accent, textAlign = TextAlign.Center)
            }
            Text(CelebrationCopy.message(moment), style = MaterialTheme.typography.bodyLarge, color = brand.onHeroMuted,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp))

            // What the access unlocks, for the moments that grant it.
            if (moment.occasion in setOf(Occasion.TRIAL_STARTED, Occasion.SUBSCRIBED, Occasion.UPGRADED, Occasion.REACTIVATED)) {
                Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Perk(Icons.Outlined.Bolt, stringResource(R.string.cel_perk_auto), accent, brand.onHero)
                    Perk(Icons.Outlined.Autorenew, stringResource(R.string.cel_perk_background), accent, brand.onHero)
                    Perk(Icons.Outlined.RecordVoiceOver, stringResource(R.string.cel_perk_voice), accent, brand.onHero)
                }
            }

            Spacer(Modifier.height(6.dp))
            SabbaqButton(CelebrationCopy.primary(moment), onClick = onDone, modifier = Modifier.widthIn(max = 420.dp).testTag("celebration-done"),
                icon = Icons.Outlined.Bolt)
            // The trial's card offers the subscription right away, like the subscription's card.
            if (onSubscribe != null) SabbaqButton(stringResource(R.string.cel_subscribe), onClick = onSubscribe,
                style = SabbaqButtonStyle.Secondary, modifier = Modifier.widthIn(max = 420.dp))
        }
    }
}

/**
 * A small gain (a referral's week, an accept milestone): a card that slides in at the top in the
 * occasion's colour, with a vibration, and leaves by itself after six seconds or on a tap.
 */
@Composable
private fun CelebrationBanner(moment: CelebrationMoment, onDone: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val reduced = LocalReducedMotion.current
    val accent = CelebrationTheme.accent(moment.occasion)
    // A new moment slides in again (audit 04 7.10: the second of two banners in a row appeared already in place).
    val slide = remember(moment) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(moment) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (!reduced) slide.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
        delay(6_000)
        onDone()
    }
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
        Surface(
            shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp,
            modifier = Modifier.fillMaxWidth().graphicsLayer { translationY = (1f - slide.value) * -160f; alpha = slide.value }
                .clickable(onClick = onDone).semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("celebration-banner-${moment.occasion.name.lowercase()}"),
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Icon(CelebrationTheme.icon(moment.occasion), contentDescription = null, tint = accent, modifier = Modifier.size(26.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(CelebrationCopy.headline(moment), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(CelebrationCopy.validity(moment.until, Instant.now()) ?: CelebrationCopy.message(moment),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Perk(icon: ImageVector, text: String, accent: Color, content: Color) {
    Surface(shape = RoundedCornerShape(16.dp), color = Color.White.copy(alpha = 0.08f), contentColor = content) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        }
    }
}
