package app.farhop.ui.theme

import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Farhop's palette (see docs/ui-direction.md): void-black surfaces, one electric
 * accent (ion cyan = live / direct / now), one warm accent (solar amber = waiting,
 * carried by a relay, needs you). Violet is reserved for "verified in person",
 * rose for danger. Nothing else gets colour, so colour always carries meaning.
 */
object FarhopColors {
    val Void = Color(0xFF05080F)
    val Ink = Color(0xFF0A0F1A)
    val Ink2 = Color(0xFF0F1626)
    val Ink3 = Color(0xFF16203A)
    val Ink4 = Color(0xFF1E2A48)
    val Line = Color(0x24FFFFFF)
    val LineBright = Color(0x40FFFFFF)
    val Signal = Color(0xFF2EF2FF)
    val SignalDeep = Color(0xFF0A8FA3)
    val SignalInk = Color(0xFF02191D)
    val Amber = Color(0xFFFFB547)
    val AmberInk = Color(0xFF2B1A02)
    val Violet = Color(0xFFA78BFF)
    val Rose = Color(0xFFFF6B7A)
    val Text = Color(0xFFF2F6FF)
    val TextMuted = Color(0xFF9AA8C4)
    val TextFaint = Color(0xFF5F6C8A)

    // Light counterpart (kept calm; most people will run the dark theme).
    val Paper = Color(0xFFF3F6FB)
    val Paper2 = Color(0xFFFFFFFF)
    val Paper3 = Color(0xFFE9EEF6)
    val Paper4 = Color(0xFFDDE4EF)
    val LineLight = Color(0x16000000)
    val SignalLight = Color(0xFF0B8FA0)
    val TextLight = Color(0xFF0F1626)
    val TextMutedLight = Color(0xFF5B6B86)
    val TextFaintLight = Color(0xFF98A4B8)
}

/** Extra semantic tokens Material 3 does not have. */
data class FarhopExtras(
    val signal: Color,
    val signalDeep: Color,
    val onSignal: Color,
    val queued: Color,
    val onQueued: Color,
    val verified: Color,
    val danger: Color,
    val void: Color,
    val surface2: Color,
    val surface3: Color,
    val surface4: Color,
    val line: Color,
    val lineBright: Color,
    val textMuted: Color,
    val textFaint: Color,
    val bubbleOut: Color,
    val bubbleOutDeep: Color,
    val bubbleIn: Color,
    val isDark: Boolean,
)

val LocalFarhopExtras = staticCompositionLocalOf<FarhopExtras> { error("No FarhopExtras") }

/** True when the person turned animations off in Android's accessibility settings. */
val LocalReducedMotion = staticCompositionLocalOf { false }

val MaterialTheme.farhop: FarhopExtras
    @Composable get() = LocalFarhopExtras.current

/** Motion budget: nothing in the UI takes longer than [slow]. Ambient loops pause under reduced motion. */
object FarhopMotion {
    const val fast = 120
    const val normal = 200
    const val slow = 250
}

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = FarhopColors.Signal,
    onPrimary = FarhopColors.SignalInk,
    primaryContainer = FarhopColors.SignalDeep,
    onPrimaryContainer = FarhopColors.Text,
    secondary = FarhopColors.Amber,
    onSecondary = FarhopColors.AmberInk,
    tertiary = FarhopColors.Violet,
    onTertiary = FarhopColors.Ink,
    background = FarhopColors.Void,
    onBackground = FarhopColors.Text,
    surface = FarhopColors.Ink,
    onSurface = FarhopColors.Text,
    surfaceVariant = FarhopColors.Ink3,
    onSurfaceVariant = FarhopColors.TextMuted,
    surfaceContainer = FarhopColors.Ink2,
    surfaceContainerHigh = FarhopColors.Ink3,
    surfaceContainerHighest = FarhopColors.Ink4,
    surfaceContainerLow = FarhopColors.Ink,
    surfaceContainerLowest = FarhopColors.Void,
    outline = FarhopColors.Line,
    outlineVariant = FarhopColors.Line,
    error = FarhopColors.Rose,
    onError = FarhopColors.Ink,
)

private val LightScheme: ColorScheme = lightColorScheme(
    primary = FarhopColors.SignalLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDF2F7),
    onPrimaryContainer = Color(0xFF053B42),
    secondary = Color(0xFFB7780A),
    onSecondary = Color.White,
    tertiary = Color(0xFF5B4BD6),
    onTertiary = Color.White,
    background = FarhopColors.Paper,
    onBackground = FarhopColors.TextLight,
    surface = FarhopColors.Paper,
    onSurface = FarhopColors.TextLight,
    surfaceVariant = FarhopColors.Paper3,
    onSurfaceVariant = FarhopColors.TextMutedLight,
    surfaceContainer = FarhopColors.Paper2,
    surfaceContainerHigh = FarhopColors.Paper3,
    surfaceContainerHighest = FarhopColors.Paper4,
    surfaceContainerLow = FarhopColors.Paper2,
    surfaceContainerLowest = Color.White,
    outline = FarhopColors.LineLight,
    outlineVariant = FarhopColors.LineLight,
    error = Color(0xFFD5323F),
    onError = Color.White,
)

private val DarkExtras = FarhopExtras(
    signal = FarhopColors.Signal,
    signalDeep = FarhopColors.SignalDeep,
    onSignal = FarhopColors.SignalInk,
    queued = FarhopColors.Amber,
    onQueued = FarhopColors.AmberInk,
    verified = FarhopColors.Violet,
    danger = FarhopColors.Rose,
    void = FarhopColors.Void,
    surface2 = FarhopColors.Ink2,
    surface3 = FarhopColors.Ink3,
    surface4 = FarhopColors.Ink4,
    line = FarhopColors.Line,
    lineBright = FarhopColors.LineBright,
    textMuted = FarhopColors.TextMuted,
    textFaint = FarhopColors.TextFaint,
    bubbleOut = Color(0xFF0F4A55),
    bubbleOutDeep = Color(0xFF0B3540),
    bubbleIn = FarhopColors.Ink3,
    isDark = true,
)

private val LightExtras = FarhopExtras(
    signal = FarhopColors.SignalLight,
    signalDeep = Color(0xFF0A7383),
    onSignal = Color.White,
    queued = Color(0xFFB7780A),
    onQueued = Color.White,
    verified = Color(0xFF5B4BD6),
    danger = Color(0xFFD5323F),
    void = FarhopColors.Paper,
    surface2 = FarhopColors.Paper2,
    surface3 = FarhopColors.Paper3,
    surface4 = FarhopColors.Paper4,
    line = FarhopColors.LineLight,
    lineBright = Color(0x28000000),
    textMuted = FarhopColors.TextMutedLight,
    textFaint = FarhopColors.TextFaintLight,
    bubbleOut = Color(0xFFCDF2F7),
    bubbleOutDeep = Color(0xFFB8E8F0),
    bubbleIn = Color.White,
    isDark = false,
)

val FarhopTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 44.sp, lineHeight = 50.sp, letterSpacing = (-1.2).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.6).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 24.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.4.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.6.sp),
)

val FarhopShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

/** Android's "Remove animations" sets the global animator scale to 0; that is our reduced-motion signal. */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
            .getOrDefault(1f) == 0f
    }
}

@Composable
fun FarhopTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    val extras = if (darkTheme) DarkExtras else LightExtras
    val reduced = rememberReducedMotion()
    CompositionLocalProvider(LocalFarhopExtras provides extras, LocalReducedMotion provides reduced) {
        MaterialTheme(colorScheme = scheme, typography = FarhopTypography, shapes = FarhopShapes) {
            // Screens draw on the raw background, not a Surface, so set the
            // default text/icon colour explicitly.
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}
