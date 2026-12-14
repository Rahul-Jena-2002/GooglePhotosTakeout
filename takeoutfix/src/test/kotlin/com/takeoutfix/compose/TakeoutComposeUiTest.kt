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
import androidx.compose.runtime.mutableStateOf
import com.takeoutfix.compose.ui.workspaces.OtaUpdateDialog
import com.takeoutfix.compose.ui.workspaces.VerifiedUpdate
import com.takeoutfix.updates.UpdateCheckerService
import com.takeoutfix.updates.UpdateVerifier
import java.nio.file.Files
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun restartRequiresAnIntactVerifiedDownloadForTheCurrentRelease() {
        val file = Files.createTempFile("takeoutfix-test", ".jar").toFile()
        val checker = UpdateCheckerService()
        try {
            file.writeText("fixture")
            val offer = UpdateCheckerService.UpdateInfo("v99", "", "", "", "https://example.test/app.jar",
                true, UpdateVerifier.computeSha256(file), file.length(), null)
            val current = mutableStateOf(offer)
            val staged = mutableStateOf<VerifiedUpdate?>(null)
            composeRule.setContent {
                OtaUpdateDialog(current.value, { current.value = it }, staged.value, { staged.value = it }, checker, autoDownload = false) {}
            }
            val restart = composeRule.onNodeWithText("Restart to update")
            restart.assertDoesNotExist()
            val timestamp = Files.getLastModifiedTime(file.toPath())
            val verified = VerifiedUpdate.verify(offer, file)
            assertNotNull(verified)
            composeRule.runOnIdle { staged.value = verified }
            restart.assertIsDisplayed()
            composeRule.runOnIdle {
                current.value = UpdateCheckerService.UpdateInfo("v100", "", "", "", offer.downloadUrl, true,
                    offer.sha256, offer.sizeBytes, null)
            }
            restart.assertDoesNotExist()
            composeRule.runOnIdle {
                current.value = offer
                file.writeText("changed")
                Files.setLastModifiedTime(file.toPath(), timestamp)
            }
            assertNull(VerifiedUpdate.verify(offer, file))
            restart.performClick()
            composeRule.waitUntil(5000) { staged.value == null }
            restart.assertDoesNotExist()
            composeRule.onNodeWithText("Installer verification failed. Download the update again.").assertIsDisplayed()
        } finally {
            checker.shutdown()
            file.delete()
        }
    }

    @Test
    fun appearanceSwitchChangesNavigationSpacing() {
        val state = TakeoutAppState().apply {
            currentRoute = WorkspaceRoute.Settings
            showDiagnostics = false
            reduceMotion = true
        }
        val original = state.compactDensity
        try {
            composeRule.setContent { AppShell(appState = state, springContext = null) }
            val row = composeRule.onNodeWithText("Compact layout", substring = true)
            val nav = composeRule.onNodeWithText("Restore metadata")
            val initialHeight = nav.fetchSemanticsNode().boundsInRoot.height
            row.performClick()
            composeRule.waitForIdle()
            assertEquals(!original, state.compactDensity)
            val newHeight = nav.fetchSemanticsNode().boundsInRoot.height
            org.junit.Assert.assertTrue(if (state.compactDensity) newHeight < initialHeight else newHeight > initialHeight)
            row.performClick()
            assertEquals(original, state.compactDensity)
        } finally {
            state.updateCompactDensity(original)
        }
    }

    @Test
    fun switchingAgainDuringNavigationSettlesOnTheLastWorkspace() {
        val state = TakeoutAppState().apply {
            reduceMotion = false
            showDiagnostics = false
        }
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent { AppShell(state, null) }
            composeRule.mainClock.advanceTimeByFrame()
            for (route in listOf(WorkspaceRoute.Restore, WorkspaceRoute.Operations, WorkspaceRoute.Settings)) {
                composeRule.runOnUiThread { state.currentRoute = route }
                composeRule.mainClock.advanceTimeBy(64)
            }
            composeRule.mainClock.advanceTimeBy(600)
            composeRule.onNodeWithText("Performance").assertIsDisplayed()
            composeRule.onNodeWithText("1 · Add your Takeout").assertDoesNotExist()
            composeRule.onNodeWithText("Resume a restore or browse its results.").assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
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
        composeRule.onNodeWithText("Restore your photos").assertIsDisplayed()

        composeRule.onNodeWithText("Start a restore").assertIsDisplayed().performClick()
        assertEquals(WorkspaceRoute.Restore, state.currentRoute)
        composeRule.onNodeWithText("1 Â· Add your Takeout").assertIsDisplayed()

        composeRule.onAllNodesWithText("Runs").onFirst().performClick()
        assertEquals(WorkspaceRoute.Operations, state.currentRoute)
        composeRule.onNodeWithText("Resume a restore or browse its results.").assertIsDisplayed()

        composeRule.onAllNodesWithText("Extensions").onFirst().performClick()
        assertEquals(WorkspaceRoute.Extensions, state.currentRoute)
        composeRule.onNodeWithText("Plugins").assertIsDisplayed()
        composeRule.onNodeWithText("Installed (0)").assertIsDisplayed()
        composeRule.onNodeWithText("No optional plugins installed.").assertIsDisplayed()
        composeRule.onNodeWithText("Marketplace").assertIsDisplayed()

        composeRule.onAllNodesWithText("Settings").onFirst().performClick()
        assertEquals(WorkspaceRoute.Settings, state.currentRoute)
        composeRule.onAllNodesWithText("Appearance").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Performance").performClick()
        val hardware = composeRule.onNodeWithText("CPU")
        hardware.assertDoesNotExist()
        composeRule.onNodeWithText("Show technical details").performClick()
        hardware.assertIsDisplayed()
        composeRule.onNodeWithText("GPU").assertIsDisplayed()
        composeRule.onNodeWithText("RAM").assertIsDisplayed()
        composeRule.onNodeWithText("Hide technical details").performClick()
        hardware.assertDoesNotExist()

        composeRule.onNodeWithText("Account & Privacy").performClick()
        composeRule.onNodeWithText("Privacy Policy").assertIsDisplayed()
        composeRule.onNodeWithText("Terms of Service").assertIsDisplayed()
    }
}
