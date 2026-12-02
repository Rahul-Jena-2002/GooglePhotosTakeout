package com.takeoutfix.compose

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.takeoutfix.compose.theme.DarkTakeoutColors
import com.takeoutfix.compose.theme.LightTakeoutColors
import com.takeoutfix.compose.ui.shell.AppShell
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TakeoutComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun designTokensMatchSpecification() {
        assertEquals(0xFF0F1117, DarkTakeoutColors.background.value.shr(32).toLong())
        assertEquals(0xFFB4A5FF, DarkTakeoutColors.accent.value.shr(32).toLong())
        assertEquals(0xFFFAFAFB, LightTakeoutColors.background.value.shr(32).toLong())
        assertEquals(0xFF6D50CF, LightTakeoutColors.accent.value.shr(32).toLong())
    }

    @Test
    fun shellNavigationSwitchesAllWorkspaces() {
        val state = TakeoutAppState().apply {
            showDiagnostics = false
            reduceMotion = true
        }
        composeRule.setContent {
            AppShell(appState = state, springContext = null)
        }

        composeRule.onAllNodesWithText("Overview").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Your photo restoration workspace").assertIsDisplayed()

        composeRule.onAllNodesWithText("Restore metadata").onFirst().performClick()
        assertEquals(WorkspaceRoute.Restore, state.currentRoute)
        composeRule.onNodeWithText("1 · Add your Takeout").assertIsDisplayed()

        composeRule.onAllNodesWithText("Operations").onFirst().performClick()
        assertEquals(WorkspaceRoute.Operations, state.currentRoute)
        composeRule.onNodeWithText("Runs").assertIsDisplayed()

        composeRule.onAllNodesWithText("Extensions").onFirst().performClick()
        assertEquals(WorkspaceRoute.Extensions, state.currentRoute)
        composeRule.onNodeWithText("Plugins").assertIsDisplayed()
        composeRule.onNodeWithText("Installed (0)").assertIsDisplayed()
        composeRule.onNodeWithText("No optional plugins installed.").assertIsDisplayed()
        composeRule.onNodeWithText("Marketplace").assertIsDisplayed()

        composeRule.onAllNodesWithText("Settings").onFirst().performClick()
        assertEquals(WorkspaceRoute.Settings, state.currentRoute)
        composeRule.onAllNodesWithText("Appearance").onFirst().assertIsDisplayed()
    }
}
