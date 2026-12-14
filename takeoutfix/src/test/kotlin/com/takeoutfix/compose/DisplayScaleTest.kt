package com.takeoutfix.compose

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.components.AnnouncementBanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DisplayScaleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bannerControlsRemainSeparateAndTextScalesOnce() {
        val scale = mutableStateOf(1f)
        val dark = mutableStateOf(false)
        val message = "TakeoutFix 3.0.1 is ready to install. Review the release notes before restarting."
        val action = "Restart to update…"
        var actions = 0
        var dismissals = 0
        var textPixels = 0f
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.2f)) {
                TakeoutTheme(darkTheme = dark.value, reduceMotion = true, uiScale = scale.value) {
                    textPixels = with(LocalDensity.current) { 12.sp.toPx() }
                    AnnouncementBanner(message, action, { actions++ }, { dismissals++ }, Modifier.width(360.dp))
                }
            }
        }
        for (theme in listOf(false, true)) {
            for (factor in listOf(0.8f, 1f, 1.5f)) {
                compose.runOnIdle { dark.value = theme; scale.value = factor }
                val label = compose.onNodeWithText(message).assertIsDisplayed()
                val restart = compose.onNodeWithText(action).assertIsDisplayed()
                val close = compose.onNodeWithContentDescription("Dismiss banner").assertIsDisplayed()
                assertEquals(12f * 1.2f * factor, textPixels, 0.01f)
                assertTrue(label.fetchSemanticsNode().boundsInRoot.right <= restart.fetchSemanticsNode().boundsInRoot.left)
                assertTrue(restart.fetchSemanticsNode().boundsInRoot.right <= close.fetchSemanticsNode().boundsInRoot.left)
                restart.performClick()
                close.performClick()
            }
        }
        assertEquals(6, actions)
        assertEquals(6, dismissals)
    }
}
