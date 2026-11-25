package app.sabbaq.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sabbaq.LocaleManager
import app.sabbaq.R

val TajawalFontFamily = FontFamily(
    Font(R.font.tajawal_regular, FontWeight.Normal),
    Font(R.font.tajawal_medium, FontWeight.Medium),
    Font(R.font.tajawal_bold, FontWeight.Bold),
    Font(R.font.tajawal_extrabold, FontWeight.ExtraBold)
)

// The design lab identity (owner, 2026-11-10): deep navy carries the bars, headers and actions on a
// cool grey page, soft grey carries the quiet controls, and green is kept for highlights and success.
internal val SabbaqLightColors = lightColorScheme(
    primary = Color(0xFF1F2A37), onPrimary = Color.White,
    primaryContainer = Color(0xFFE9ECEF), onPrimaryContainer = Color(0xFF1F2A37),
    secondary = Color(0xFF495057), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF1F3F5), onSecondaryContainer = Color(0xFF1F2A37),
    tertiary = Color(0xFF1B8354), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE7F5EE), onTertiaryContainer = Color(0xFF0B5A38),
    background = Color(0xFFF8F9FA), onBackground = Color(0xFF1F2A37),
    surface = Color.White, onSurface = Color(0xFF1F2A37),
    surfaceVariant = Color(0xFFF4F4F4), onSurfaceVariant = Color(0xFF384250),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF8F9FA),
    surfaceContainer = Color(0xFFF3F4F6), surfaceContainerHigh = Color(0xFFE9ECEF), surfaceContainerHighest = Color(0xFFDEE2E6),
    outline = Color(0xFF6C757D), outlineVariant = Color(0xFFD8DDE3),
    error = Color(0xFFB42318), onError = Color.White,
    errorContainer = Color(0xFFFEF2F2), onErrorContainer = Color(0xFF991B1B)
)
internal val SabbaqDarkColors = darkColorScheme(
    primary = Color(0xFFC9D3E0), onPrimary = Color(0xFF1F2A37),
    primaryContainer = Color(0xFF283548), onPrimaryContainer = Color(0xFFE5E7EB),
    secondary = Color(0xFFADB5BD), onSecondary = Color(0xFF1F2A37),
    secondaryContainer = Color(0xFF2B3444), onSecondaryContainer = Color(0xFFF1F3F5),
    tertiary = Color(0xFF4ADE80), onTertiary = Color(0xFF052E16),
    tertiaryContainer = Color(0xFF14532D), onTertiaryContainer = Color(0xFFDCFCE7),
    background = Color(0xFF0B1220), onBackground = Color(0xFFE5E7EB),
    surface = Color(0xFF151E2D), onSurface = Color(0xFFE5E7EB),
    surfaceVariant = Color(0xFF222D40), onSurfaceVariant = Color(0xFFC3CAD4),
    surfaceContainerLowest = Color(0xFF0B1220), surfaceContainerLow = Color(0xFF111A2B),
    surfaceContainer = Color(0xFF1A2436), surfaceContainerHigh = Color(0xFF222D40), surfaceContainerHighest = Color(0xFF2B374B),
    outline = Color(0xFF8A94A3), outlineVariant = Color(0xFF334155),
    error = Color(0xFFFCA5A5), onError = Color(0xFF7F1D1D),
    errorContainer = Color(0xFF7F1D1D), onErrorContainer = Color(0xFFFEE2E2)
)
private fun type(family: FontFamily, size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = family, fontWeight = weight,
    fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.sp
)

/**
 * Arabic: Tajawal, with the taller lines Arabic marks need. English: the phone's own sans-serif
 * (Roboto on most devices, built for Latin text and UI), a slightly smaller scale with Latin line
 * heights, because English labels run longer than the Arabic ones the cards were laid out for.
 */
private fun sabbaqTypography(arabic: Boolean): Typography = if (arabic) TajawalFontFamily.let { f ->
    Typography(
        displayLarge = type(f, 48, 60, FontWeight.ExtraBold), displayMedium = type(f, 40, 52, FontWeight.ExtraBold),
        displaySmall = type(f, 36, 46, FontWeight.Bold), headlineLarge = type(f, 32, 42, FontWeight.Bold),
        headlineMedium = type(f, 28, 38, FontWeight.Bold), headlineSmall = type(f, 24, 34, FontWeight.Bold),
        titleLarge = type(f, 22, 30, FontWeight.Bold), titleMedium = type(f, 18, 26, FontWeight.Bold),
        titleSmall = type(f, 15, 22, FontWeight.Bold), bodyLarge = type(f, 16, 26), bodyMedium = type(f, 15, 24, FontWeight.Medium),
        bodySmall = type(f, 12, 20), labelLarge = type(f, 16, 22, FontWeight.Bold),
        labelMedium = type(f, 12, 18, FontWeight.Medium), labelSmall = type(f, 11, 16, FontWeight.Medium)
    )
} else FontFamily.SansSerif.let { f ->
    Typography(
        displayLarge = type(f, 44, 52, FontWeight.Bold), displayMedium = type(f, 36, 44, FontWeight.Bold),
        displaySmall = type(f, 32, 40, FontWeight.Bold), headlineLarge = type(f, 28, 36, FontWeight.Bold),
        headlineMedium = type(f, 24, 32, FontWeight.Bold), headlineSmall = type(f, 22, 28, FontWeight.Bold),
        titleLarge = type(f, 20, 26, FontWeight.Bold), titleMedium = type(f, 16, 22, FontWeight.Bold),
        titleSmall = type(f, 14, 20, FontWeight.Bold), bodyLarge = type(f, 15, 22), bodyMedium = type(f, 14, 20),
        bodySmall = type(f, 12, 16), labelLarge = type(f, 14, 20, FontWeight.Bold),
        labelMedium = type(f, 12, 16, FontWeight.Medium), labelSmall = type(f, 11, 16, FontWeight.Medium)
    )
}

/**
 * Brand roles Material3 has no slot for: the navy "command" surface of the bars and hero areas,
 * a success role distinct from primary so confirmations never look like actions, and the parts of
 * the three approved cards (header strips, rims, icon coin).
 */
@Immutable
data class SabbaqBrandColors(
    val heroStart: Color,
    val heroEnd: Color,
    val onHero: Color,
    val onHeroMuted: Color,
    val heroAccent: Color,
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    /** Highlight fill for badges, accent bars and emphasised words, with its ink. */
    val signature: Color,
    val onSignature: Color,
    /** The navy header strip of the main card, and the dark grey one of the supporting card. */
    val cardHeader: Color,
    val cardHeaderMuted: Color,
    val onCardHeader: Color,
    /** The soft rim of a headed card (side and heavier bottom), and the firmer rim of the plain card. */
    val cardRim: Color,
    val cardRimBottom: Color,
    val plainRim: Color,
    val plainRimBottom: Color,
    val badgeFill: Color,
    val badgeRim: Color,
    /** The live dot of the running state. */
    val liveDot: Color,
)

internal val SabbaqLightBrand = SabbaqBrandColors(
    heroStart = Color(0xFF1F2A37), heroEnd = Color(0xFF283548),
    onHero = Color.White, onHeroMuted = Color(0xFFC7CBD1), heroAccent = Color(0xFF22C55E),
    success = Color(0xFF1B8354), successContainer = Color(0xFFF0FDF4), onSuccessContainer = Color(0xFF166534),
    signature = Color(0xFF1B8354), onSignature = Color.White,
    cardHeader = Color(0xFF1F2A37), cardHeaderMuted = Color(0xFF495057), onCardHeader = Color(0xFFF4F4F4),
    cardRim = Color(0xFFD8DDE3), cardRimBottom = Color(0xFFC4CBD4),
    plainRim = Color(0xFFADB5BD), plainRimBottom = Color(0xFF868E96),
    badgeFill = Color(0xFFF1F3F5), badgeRim = Color(0xFFCED4DA),
    liveDot = Color(0xFF22C55E),
)
internal val SabbaqDarkBrand = SabbaqBrandColors(
    heroStart = Color(0xFF1F2A37), heroEnd = Color(0xFF283548),
    onHero = Color(0xFFF4F4F4), onHeroMuted = Color(0xFFC7CBD1), heroAccent = Color(0xFF4ADE80),
    success = Color(0xFF4ADE80), successContainer = Color(0xFF14532D), onSuccessContainer = Color(0xFFDCFCE7),
    signature = Color(0xFF4ADE80), onSignature = Color(0xFF052E16),
    cardHeader = Color(0xFF283548), cardHeaderMuted = Color(0xFF3A4149), onCardHeader = Color(0xFFF4F4F4),
    cardRim = Color(0xFF334155), cardRimBottom = Color(0xFF3F4C61),
    plainRim = Color(0xFF4B5563), plainRimBottom = Color(0xFF6B7280),
    badgeFill = Color(0xFF222D40), badgeRim = Color(0xFF3F4C61),
    liveDot = Color(0xFF4ADE80),
)

val LocalSabbaqBrand = staticCompositionLocalOf { SabbaqLightBrand }

/**
 * Brand colors stay stable; theme follows the system unless the user explicitly chooses. Layout
 * direction and type follow the app language from the same source as every label
 * ([LocaleManager.isArabic]): right-to-left with Tajawal in Arabic, left-to-right with the
 * system sans-serif in English.
 */
private val SabbaqTypographyAr by lazy { sabbaqTypography(true) }
private val SabbaqTypographyEn by lazy { sabbaqTypography(false) }

/** Cards 18, buttons and tabs 16, bars and dialogs 28: the design lab's corners. */
private val SabbaqShapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(18.dp), extraLarge = RoundedCornerShape(28.dp))

@Composable
fun SabbaqTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val arabic = LocaleManager.isArabic()
    CompositionLocalProvider(
        LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
        LocalSabbaqBrand provides if (darkTheme) SabbaqDarkBrand else SabbaqLightBrand,
        LocalReducedMotion provides rememberSystemReducedMotion(),
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) SabbaqDarkColors else SabbaqLightColors,
            // Built once per language, not on every recomposition of the app root (audit 04 7.3).
            typography = if (arabic) SabbaqTypographyAr else SabbaqTypographyEn,
            shapes = SabbaqShapes,
            content = content
        )
    }
}
