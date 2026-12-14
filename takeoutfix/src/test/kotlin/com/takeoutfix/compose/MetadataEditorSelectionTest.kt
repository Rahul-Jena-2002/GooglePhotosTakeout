package com.takeoutfix.compose

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.MetadataEditorWorkspace
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetadataEditorSelectionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun switchingTargetsClearsOldFieldsAndDisablesWritesUntilRescanned() {
        val first = temporary.newFolder("first")
        first.resolve("sample.jpg").writeText("fixture")
        val second = temporary.newFolder("second")
        val appState = TakeoutAppState().apply { reduceMotion = true }
        compose.setContent {
            TakeoutTheme(darkTheme = false, reduceMotion = appState.reduceMotion) { MetadataEditorWorkspace(appState) }
        }
        compose.onNodeWithText("Apply metadata").assertIsNotEnabled()
        compose.onNodeWithContentDescription("GPS Latitude").performTextInput("12.345")
        compose.onNodeWithText("Batch folder").performClick()
        compose.onNodeWithText("12.345").assertDoesNotExist()
        val path = compose.onNodeWithContentDescription("Batch folder")
        path.performTextReplacement(first.absolutePath)
        compose.onNodeWithText("Scan folder").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("sample.jpg").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { appState.activeTaskCount = 1 }
        compose.onNodeWithText("Apply to one file").assertIsNotEnabled()
        compose.runOnIdle { appState.activeTaskCount = 0 }
        compose.onNodeWithText("Apply to one file").assertIsEnabled()
        compose.onNodeWithText("sample.jpg").assertIsOn().performClick()
        compose.onNodeWithText("Apply to 0 files").assertIsNotEnabled()
        compose.onNodeWithText("sample.jpg").assertIsOff().performClick()
        compose.onNodeWithContentDescription("Shift (Minutes)").performTextReplacement("60")
        compose.onNodeWithText("Apply to one file").performClick()
        compose.onNodeWithText("Enter whole hours", substring = true).assertExists()
        compose.onNodeWithText("Clear fields").performClick()
        compose.onNodeWithText("60").assertDoesNotExist()
        path.performTextReplacement(second.absolutePath)
        compose.onNodeWithText("sample.jpg").assertDoesNotExist()
        compose.onNodeWithText("Apply to 0 files").assertIsNotEnabled()
    }

    @Test
    fun unreadableInputCannotBeSavedAsAnEmptyRecord() {
        val appState = TakeoutAppState().apply { reduceMotion = false }
        val unsupported = temporary.newFile("profile.json")
        compose.setContent {
            TakeoutTheme(darkTheme = true, reduceMotion = appState.reduceMotion) { MetadataEditorWorkspace(appState) }
        }
        compose.onNodeWithContentDescription("Media file").performTextReplacement(unsupported.absolutePath)
        compose.onNodeWithText("Load details").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Couldn’t read this file", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Apply metadata").assertIsNotEnabled()
        compose.onNodeWithText("Load details").assertIsEnabled()
    }
}
