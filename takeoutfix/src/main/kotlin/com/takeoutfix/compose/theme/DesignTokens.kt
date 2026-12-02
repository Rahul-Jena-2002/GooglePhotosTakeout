package com.takeoutfix.compose.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class TakeoutColors(
    val isDark: Boolean,
    val background: Color,
    val sidebar: Color,
    val card: Color,
    val elevated: Color,
    val border: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val info: Color
)

val DarkTakeoutColors = TakeoutColors(
    isDark = true,
    background = Color(0xFF0F1117),
    sidebar = Color(0xFF14171F),
    card = Color(0xFF181C26),
    elevated = Color(0xFF202533),
    border = Color(0xFF282E3E),
    accent = Color(0xFFB4A5FF),
    accentSoft = Color(0x20B4A5FF),
    onAccent = Color(0xFF0F1117),
    textPrimary = Color(0xFFF3F4F8),
    textSecondary = Color(0xFF9AA3B2),
    success = Color(0xFF3CC495),
    warning = Color(0xFFE7B254),
    error = Color(0xFFEF6D7A),
    info = Color(0xFF6BA3FF)
)

val LightTakeoutColors = TakeoutColors(
    isDark = false,
    background = Color(0xFFFAFAFB),
    sidebar = Color(0xFFF4F5F7),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFF7F8FA),
    border = Color(0xFFE5E7EB),
    accent = Color(0xFF6D50CF),
    accentSoft = Color(0x146D50CF),
    onAccent = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF111827),
    textSecondary = Color(0xFF6B7280),
    success = Color(0xFF16A34A),
    warning = Color(0xFFD97706),
    error = Color(0xFFDC2626),
    info = Color(0xFF2563EB)
)

object TakeoutSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object TakeoutDimens {
    val sidebarExpanded = 220.dp
    val sidebarCollapsed = 64.dp
    val buttonHeight = 36.dp
    val buttonHeightCompact = 30.dp
    val inputHeight = 36.dp
    val cardRadius = 10.dp
    val buttonRadius = 7.dp
    val iconSm = 15.dp
    val iconMd = 17.dp
    val pagePadding = 32.dp
    val statusBarHeight = 28.dp
}

object TakeoutTextStyles {
    val pageHeading = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, lineHeight = 32.sp, letterSpacing = (-0.4).sp)
    val sectionHeading = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 23.sp, letterSpacing = (-0.2).sp)
    val cardHeading = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
    val body = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
    val bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 19.sp)
    val secondary = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal, lineHeight = 16.sp)
    val secondaryMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp)
    val mono = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
}

val LocalTakeoutColors = staticCompositionLocalOf { DarkTakeoutColors }

@Composable
fun TakeoutTheme(
    darkTheme: Boolean = true,
    reduceMotion: Boolean = false,
    uiScale: Float = 1.0f,
    content: @Composable () -> Unit
) {
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(baseDensity.density * uiScale, baseDensity.fontScale * uiScale)
    val target = if (darkTheme) DarkTakeoutColors else LightTakeoutColors
    val animDuration = if (reduceMotion) 0 else 150

    val colors = target.copy(
        background = animateColorAsState(target.background, tween(animDuration)).value,
        sidebar = animateColorAsState(target.sidebar, tween(animDuration)).value,
        card = animateColorAsState(target.card, tween(animDuration)).value,
        elevated = animateColorAsState(target.elevated, tween(animDuration)).value,
        border = animateColorAsState(target.border, tween(animDuration)).value,
        textPrimary = animateColorAsState(target.textPrimary, tween(animDuration)).value,
        textSecondary = animateColorAsState(target.textSecondary, tween(animDuration)).value
    )

    val m3Scheme = if (darkTheme) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            background = colors.background,
            surface = colors.card,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            outline = colors.border,
            error = colors.error
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            background = colors.background,
            surface = colors.card,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary,
            outline = colors.border,
            error = colors.error
        )
    }

    CompositionLocalProvider(
        LocalTakeoutColors provides colors,
        LocalDensity provides scaledDensity
    ) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = Typography(
                headlineLarge = TakeoutTextStyles.pageHeading,
                titleLarge = TakeoutTextStyles.sectionHeading,
                titleMedium = TakeoutTextStyles.cardHeading,
                bodyMedium = TakeoutTextStyles.body,
                labelMedium = TakeoutTextStyles.secondary
            ),
            content = content
        )
    }
}
