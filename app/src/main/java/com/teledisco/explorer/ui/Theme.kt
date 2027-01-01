package com.teledisco.explorer.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.teledisco.explorer.AccentPreset

/** Paleta principal azul-ardósia do TeleDrive. */
object TdPalette {
    val BgDark = Color(0xFF121D27)
    val SurfaceDark = Color(0xFF1A2936)
    val SurfaceElevatedDark = Color(0xFF203242)
    val SurfaceHighDark = Color(0xFF24384A)
    val SelectionDark = Color(0xFF294866)
    val AccentBlue = Color(0xFF5CA4E6)
    val TextPrimaryDark = Color(0xFFEAEFF4)
    val TextSecondaryDark = Color(0xFF8FA1B2)
    val OutlineDark = Color(0xFF2A3E52)
    val OutlineVariantDark = Color(0xFF203142)

    val BadgeRed = Color(0xFFD94A4A)
    val SuccessGreen = Color(0xFF34A853)
    val WarningAmber = Color(0xFFE89B3C)

    val AccentBlueLight = Color(0xFF2A85D6)
    val BgLight = Color(0xFFF4F7FA)
    val SurfaceLight = Color(0xFFFFFFFF)
    val SurfaceVariantLight = Color(0xFFE9EFF5)
    val SelectionLight = Color(0xFFD3E6F8)
    val TextPrimaryLight = Color(0xFF121D27)
    val TextSecondaryLight = Color(0xFF5C6F82)
}

private val LightTd = lightColorScheme(
    primary = TdPalette.AccentBlueLight,
    onPrimary = Color.White,
    primaryContainer = TdPalette.SelectionLight,
    onPrimaryContainer = TdPalette.TextPrimaryLight,
    secondary = Color(0xFF4A6B8A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1ECF6),
    onSecondaryContainer = TdPalette.TextPrimaryLight,
    background = TdPalette.BgLight,
    onBackground = TdPalette.TextPrimaryLight,
    surface = TdPalette.SurfaceLight,
    onSurface = TdPalette.TextPrimaryLight,
    surfaceVariant = TdPalette.SurfaceVariantLight,
    onSurfaceVariant = TdPalette.TextSecondaryLight,
    outline = Color(0xFFC2CFD9),
    outlineVariant = Color(0xFFDCE4EC),
    error = TdPalette.BadgeRed,
    onError = Color.White,
    errorContainer = Color(0xFFFCE4E4),
    onErrorContainer = Color(0xFF7A1C1C),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = TdPalette.SurfaceLight,
    surfaceContainerHigh = Color(0xFFEEF3F7),
    surfaceContainerHighest = Color(0xFFE5ECF2),
)

private val DarkTd = darkColorScheme(
    primary = TdPalette.AccentBlue,
    onPrimary = Color(0xFF0A141E),
    primaryContainer = TdPalette.SelectionDark,
    onPrimaryContainer = TdPalette.TextPrimaryDark,
    secondary = Color(0xFF7CB4E8),
    onSecondary = Color(0xFF0A141E),
    secondaryContainer = TdPalette.SelectionDark,
    onSecondaryContainer = TdPalette.TextPrimaryDark,
    background = TdPalette.BgDark,
    onBackground = TdPalette.TextPrimaryDark,
    surface = TdPalette.SurfaceDark,
    onSurface = TdPalette.TextPrimaryDark,
    surfaceVariant = TdPalette.SurfaceElevatedDark,
    onSurfaceVariant = TdPalette.TextSecondaryDark,
    outline = TdPalette.OutlineDark,
    outlineVariant = TdPalette.OutlineVariantDark,
    error = TdPalette.BadgeRed,
    onError = Color.White,
    errorContainer = Color(0xFF4B1E24),
    onErrorContainer = Color(0xFFFFDADA),
    surfaceContainerLowest = Color(0xFF0E1820),
    surfaceContainerLow = TdPalette.BgDark,
    surfaceContainer = TdPalette.SurfaceDark,
    surfaceContainerHigh = TdPalette.SurfaceElevatedDark,
    surfaceContainerHighest = TdPalette.SurfaceHighDark,
)

private val TdShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

private val TdTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

/** mode: 0 = automático, 1 = claro, 2 = escuro (azul-ardósia padrão) */
@Composable
fun TeleDiscoTheme(
    mode: Int,
    accent: AccentPreset = AccentPreset.TELEGRAM_BLUE,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val dynamicScheme = if (dark) {
        DarkTd.copy(
            primary = Color(accent.darkHex),
            secondary = Color(accent.darkHex).copy(alpha = 0.85f),
        )
    } else {
        LightTd.copy(
            primary = Color(accent.lightHex),
            secondary = Color(accent.lightHex).copy(alpha = 0.85f),
        )
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val w = (view.context as Activity).window
            val barColor = (if (dark) TdPalette.SurfaceDark else Color(accent.lightHex)).toArgb()
            val navColor = (if (dark) TdPalette.SurfaceDark else TdPalette.SurfaceLight).toArgb()
            @Suppress("DEPRECATION")
            w.statusBarColor = barColor
            @Suppress("DEPRECATION")
            w.navigationBarColor = navColor
            val ctrl = WindowCompat.getInsetsController(w, view)
            ctrl.isAppearanceLightStatusBars = false
            ctrl.isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(
        colorScheme = dynamicScheme,
        shapes = TdShapes,
        typography = TdTypography,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun tgBarColors(): TopAppBarColors {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return TopAppBarDefaults.topAppBarColors(
        containerColor = if (dark) TdPalette.SurfaceDark else TdPalette.AccentBlueLight,
        titleContentColor = Color.White,
        navigationIconContentColor = Color.White,
        actionIconContentColor = Color.White,
    )
}
