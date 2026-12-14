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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.LayoutDirection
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

// Repeated corner control points give each curve zero curvature where it meets a straight edge.
object ContinuousCardShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        return Outline.Generic(Path().apply {
            val w = size.width
            val h = size.height
            val r = minOf(with(density) { TakeoutDimens.cardRadius.toPx() } * 2, w / 2, h / 2)
            moveTo(r, 0f)
            lineTo(w - r, 0f)
            cubicTo(w, 0f, w, 0f, w, r)
            lineTo(w, h - r)
            cubicTo(w, h, w, h, w - r, h)
            lineTo(r, h)
            cubicTo(0f, h, 0f, h, 0f, h - r)
            lineTo(0f, r)
            cubicTo(0f, 0f, 0f, 0f, r, 0f)
            close()
        })
    }
}

val DarkTakeoutColors = TakeoutColors(
    isDark = true,
    background = Color(0xFF101114),
    sidebar = Color(0xFF191A1E),
    card = Color(0xFF1C1D22),
    elevated = Color(0xFF26272D),
    border = Color(0xFF34353C),
    accent = Color(0xFFB4A5FF),
    accentSoft = Color(0x20B4A5FF),
    onAccent = Color(0xFF0F1117),
    textPrimary = Color(0xFFF3F4F8),
    textSecondary = Color(0xFFB1B3BE),
    success = Color(0xFF3CC495),
    warning = Color(0xFFE7B254),
    error = Color(0xFFF47D88),
    info = Color(0xFF6BA3FF)
)

val LightTakeoutColors = TakeoutColors(
    isDark = false,
    background = Color(0xFFFFFFFF),
    sidebar = Color(0xFFF4F5F7),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFF7F8FA),
    border = Color(0xFFE5E7EB),
    accent = Color(0xFF6D50CF),
    accentSoft = Color(0x146D50CF),
    onAccent = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF111827),
    textSecondary = Color(0xFF596170),
    success = Color(0xFF116B38),
    warning = Color(0xFF914A06),
    error = Color(0xFFB91C1C),
    info = Color(0xFF1D4ED8)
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
    val cardRadius = 16.dp
    val buttonRadius = 9.dp
    val iconSm = 15.dp
    val iconMd = 17.dp
    val pagePadding = 32.dp
    val statusBarHeight = 28.dp
}

object TakeoutTextStyles {
    val pageHeading = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.SemiBold, lineHeight = 36.sp, letterSpacing = (-0.8).sp)
    val sectionHeading = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 23.sp, letterSpacing = (-0.2).sp)
    val cardHeading = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
    val body = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp)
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
    // Text already follows density. Preserve any separate system font preference.
    val scaledDensity = Density(baseDensity.density * uiScale, baseDensity.fontScale)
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
