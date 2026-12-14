package com.takeoutfix.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.takeoutfix.compose.theme.DarkTakeoutColors
import com.takeoutfix.compose.theme.LightTakeoutColors
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    @Test
    fun statusBadgesSecondaryTextAndDestructiveButtonsMeetTextContrast() {
        for (theme in listOf(LightTakeoutColors, DarkTakeoutColors)) {
            val label = if (theme.isDark) "Dark" else "Light"
            val statuses = listOf(theme.success, theme.warning, theme.error, theme.info)
            for (surface in listOf(theme.background, theme.card, theme.sidebar, theme.elevated)) {
                assertTrue("$label secondary text on $surface", contrast(theme.textSecondary, surface) >= 4.5f)
                for (color in statuses) {
                    val badge = color.copy(alpha = 0.14f).compositeOver(surface)
                    assertTrue("$label badge $color on $surface", contrast(color, badge) >= 4.5f)
                }
            }
            assertTrue("$label destructive action", contrast(theme.onAccent, theme.error) >= 4.5f)
        }
    }

    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance() + 0.05f
        val b = second.luminance() + 0.05f
        return maxOf(a, b) / minOf(a, b)
    }
}
