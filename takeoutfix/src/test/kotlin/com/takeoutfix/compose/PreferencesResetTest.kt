package com.takeoutfix.compose

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.ThemeMode
import com.takeoutfix.compose.ui.workspaces.SettingsWorkspace
import com.takeoutfix.shared.theme.ThemeManager
import com.takeoutfix.updates.UpdateCheckerService
import java.util.UUID
import java.util.prefs.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PreferencesResetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun displayScaleIsSafeOnStartupAndAfterSaving() {
        val prefs = Preferences.userRoot().node("takeoutfix-test-${UUID.randomUUID()}")
        try {
            for ((raw, expected) in listOf(
                Float.NaN to 1f, Float.POSITIVE_INFINITY to 1f, Float.NEGATIVE_INFINITY to 1f,
                0f to 0.8f, 2f to 1.5f, 1.25f to 1.25f
            )) {
                prefs.putFloat("uiScale", raw)
                val state = TakeoutAppState(prefs)
                assertEquals(expected, state.uiScale)
                state.updateUiScale(raw)
                assertEquals(expected, prefs.getFloat("uiScale", -1f))
            }
        } finally {
            prefs.removeNode()
        }
    }

    @Test
    fun cancellingKeepsPreferencesAndConfirmingPersistsDefaults() {
        val prefs = Preferences.userRoot().node("takeoutfix-test-${UUID.randomUUID()}")
        val originalTheme = ThemeManager.getCurrentTheme()
        val checker = UpdateCheckerService()
        try {
            prefs.put("themeMode", ThemeMode.DARK.name)
            prefs.putFloat("uiScale", 1.25f)
            prefs.putBoolean("reduceMotion", true)
            prefs.putBoolean("compactDensity", true)
            prefs.putBoolean("showDiagnostics", true)
            assertFalse(TakeoutAppState(prefs).shareRestoreCounts)
            TakeoutAppState(prefs).updateShareRestoreCounts(true)
            prefs.put("unrelated", "keep")
            val state = TakeoutAppState(prefs).apply { sidebarCollapsed = true }
            compose.setContent {
                TakeoutTheme(reduceMotion = true) { SettingsWorkspace(state, null, checker) {} }
            }

            val reset = compose.onNodeWithText("Reset preferences…")
            reset.performClick()
            compose.onNodeWithText("Reset desktop preferences?").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle {
                assertEquals(1.25f, state.uiScale)
                assertTrue(state.showDiagnostics)
                assertTrue(state.shareRestoreCounts)
            }

            reset.performClick()
            compose.onNodeWithText("Reset preferences").performClick()
            compose.runOnIdle {
                assertFalse(state.sidebarCollapsed)
                val reloaded = TakeoutAppState(prefs)
                assertEquals(ThemeMode.SYSTEM, reloaded.themeMode)
                assertEquals(1.0f, reloaded.uiScale)
                assertFalse(reloaded.reduceMotion)
                assertFalse(reloaded.compactDensity)
                assertFalse(reloaded.showDiagnostics)
                assertFalse(reloaded.shareRestoreCounts)
                assertEquals("keep", prefs.get("unrelated", ""))
            }
        } finally {
            checker.shutdown()
            ThemeManager.setTheme(originalTheme)
            prefs.removeNode()
        }
    }
}
