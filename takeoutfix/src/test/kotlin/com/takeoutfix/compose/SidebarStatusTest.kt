package com.takeoutfix.compose

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.takeoutfix.compose.ui.shell.NavigationSidebar
import com.takeoutfix.compose.ui.shell.StatusBar
import com.takeoutfix.compose.ui.shell.SystemTelemetry
import org.junit.Assert.assertEquals
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import org.junit.Rule
import org.junit.Test

class SidebarStatusTest {
    @get:Rule val ui = createComposeRule()

    @Test fun telemetryOmitsUnknownReadingsButKeepsMeasuredZero() {
        assertEquals("Java heap 42 MiB", SystemTelemetry(appUsedMb = 42).summary())
        assertEquals("CPU 0% · Java heap 42 MiB · RAM 1.5/4.0 GiB", SystemTelemetry(0, 42, 1.5, 4.0).summary())
    }

    @Test fun statusBarRecoversAndKeepsActiveRestoreVisible() {
        val state = TakeoutAppState().apply {
            showDiagnostics = false
            restoreSettingsAvailable = false
        }
        ui.setContent { StatusBar(state, {}) }
        ui.onNodeWithText("Restore settings unavailable").assertIsDisplayed()
        ui.runOnIdle { state.restoreSettingsAvailable = true }
        ui.onNodeWithText("Ready").assertIsDisplayed()
        ui.runOnIdle {
            state.activeTaskCount = 1
            state.statusMessage = "Restoring metadata..."
            state.restoreSettingsAvailable = false
        }
        ui.onNodeWithText("Restoring metadata...").assertIsDisplayed()
        ui.onNodeWithText("Restore settings unavailable").assertDoesNotExist()
    }

    @Test fun unavailableSettingsKeepGuestIdentityAndRecoverWithoutRestart() {
        val state = TakeoutAppState().apply {
            sidebarCollapsed = false
            restoreSettingsAvailable = false
        }
        ui.setContent { NavigationSidebar(state, null, {}, {}) }
        ui.onNodeWithText("Guest account").assertIsDisplayed()
        ui.onNodeWithText("Restore settings unavailable").assertIsDisplayed()
        ui.onNodeWithText("Offline").assertDoesNotExist()
        ui.onNodeWithText("View plans").assertDoesNotExist()
        ui.runOnIdle {
            state.restoreSettingsAvailable = true
        }
        ui.onNodeWithText("Restore settings unavailable").assertDoesNotExist()
        ui.onNodeWithText("Sign in to sync activity").assertIsDisplayed()
    }
}
