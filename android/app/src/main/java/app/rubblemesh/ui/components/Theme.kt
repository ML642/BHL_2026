package app.rubblemesh.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * Red-and-white palette. Key screens are solid red, content screens white.
 * Green and yellow are status markers only (thin stripes and dots), never large fills.
 */
object Palette {
    val Red = Color(0xFFE23240)
    val RedDeep = Color(0xFFB91D2C)
    val RedTint = Color(0xFFFDECEE)
    val White = Color(0xFFFFFFFF)
    val Surface = Color(0xFFF7F8FA)
    val Ink = Color(0xFF1C1C1E)
    val Muted = Color(0xFF8E8E93)
    val Hairline = Color(0xFFE5E5EA)
    val OnRedMuted = Color.White.copy(alpha = 0.84f)
    val OnRedGlass = Color.White.copy(alpha = 0.18f)
    val Scrim = Color.Black.copy(alpha = 0.4f)
    val Green = Color(0xFF30B05A)
    val Yellow = Color(0xFFF5B400)
    /** Rescuers in the mesh graph, the same blue as on the HQ dashboard. */
    val Blue = Color(0xFF1E88E5)
    /** Finder background when the signal is weakest (SPEC §10); blends into [Red] as it gets hotter. */
    val Cold = Color(0xFF3A3A3C)
}

/** Near-flat vertical gradient that gives red surfaces a little depth. */
val AccentGradient = Brush.verticalGradient(listOf(Palette.Red, Palette.RedDeep))

object AppShapes {
    val Card = RoundedCornerShape(24.dp)
    val Field = RoundedCornerShape(16.dp)
    val Sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val Pill = RoundedCornerShape(percent = 50)
}

/** Red key screens (home, role choice) vs white content screens (lists, forms, details). */
enum class Tone(val background: Brush, val content: Color, val glass: Color) {
    Accent(AccentGradient, Palette.White, Palette.OnRedGlass),
    Plain(SolidColor(Palette.White), Palette.Ink, Palette.Surface),
}

/** The tone of the screen being drawn, so components can pick matching colours. */
val LocalTone = staticCompositionLocalOf { Tone.Plain }

/** Tabular figures keep counters and short ids from jumping as digits change. */
val Numeric = TextStyle(fontFeatureSettings = "tnum")

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Normal, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp),
    labelLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
)

private val AppColors = lightColorScheme(
    primary = Palette.Red,
    onPrimary = Palette.White,
    primaryContainer = Palette.RedTint,
    onPrimaryContainer = Palette.RedDeep,
    background = Palette.White,
    onBackground = Palette.Ink,
    surface = Palette.White,
    onSurface = Palette.Ink,
    surfaceVariant = Palette.Surface,
    onSurfaceVariant = Palette.Muted,
    outline = Palette.Hairline,
    error = Palette.RedDeep,
)

@Composable
fun RubbleMeshTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, typography = AppTypography) {
        CompositionLocalProvider(LocalContentColor provides Palette.Ink) {
            Box(Modifier.fillMaxSize().background(Palette.White)) { content() }
        }
    }
}

/** Dark status/navigation bar icons on white screens, light ones on red or dark screens. */
@Composable
fun SystemBarIcons(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
