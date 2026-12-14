package com.takeoutfix.compose

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.DuplicatesWorkspace
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DuplicateSelectionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun quarantineRescansThenReleasesTheUpdateGuard() {
        val folder = temporary.newFolder("copies")
        repeat(2) { folder.resolve("clip-$it.mp4").writeText("same contents") }
        val state = TakeoutAppState()
        compose.setContent {
            TakeoutTheme(darkTheme = true, reduceMotion = true) { DuplicatesWorkspace(state) }
        }
        compose.onNodeWithContentDescription("Folder to scan").performTextReplacement(folder.absolutePath)
        compose.onNodeWithText("Scan folder").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("1 file selected", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Move selected to quarantine").performClick()
        compose.onNodeWithText("Move to quarantine").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Manage Quarantine (1)").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Moved one file to quarantine.").assertExists()
        compose.runOnIdle {
            org.junit.Assert.assertTrue(state.canRestartForUpdate)
            org.junit.Assert.assertEquals("same contents", folder.listFiles()!!.single { it.extension == "mp4" }.readText())
        }
    }

    @Test
    fun selectionTracksVisibleGroupsAndClearsOnModeChange() {
        val folder = temporary.newFolder("library")
        for (name in listOf("mountain", "river")) {
            repeat(2) { folder.resolve("$name-$it.mp4").writeText(name) }
        }
        val state = TakeoutAppState()
        compose.setContent {
            TakeoutTheme(darkTheme = false, reduceMotion = true) { DuplicatesWorkspace(state) }
        }
        compose.onNodeWithContentDescription("Folder to scan").performTextReplacement(folder.absolutePath)
        compose.runOnIdle { state.activeTaskCount = 1 }
        compose.onNodeWithText("Scan folder").assertIsNotEnabled()
        compose.runOnIdle { state.activeTaskCount = 0 }
        compose.onNodeWithText("Scan folder").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("2 files selected", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Search duplicate groups").performTextReplacement("mountain")
        compose.onNodeWithText("1 file selected", substring = true).assertExists()
        compose.runOnIdle { state.activePreparationCount = 1 }
        compose.onNodeWithText("Move selected to quarantine").assertIsNotEnabled()
        compose.runOnIdle { state.activePreparationCount = 0 }
        compose.onNodeWithText("Move selected to quarantine").assertIsEnabled()
        compose.onNodeWithText("Keep").assertIsOff().assertIsNotEnabled()
        compose.onNodeWithText("Move").assertIsOn().performClick()
        compose.onNodeWithText("Move selected to quarantine").assertIsNotEnabled()
        compose.onNodeWithText("Visually similar").performClick()
        compose.onNodeWithText("Visually similar").assertIsSelected()
        compose.onNodeWithText("0 files selected", substring = true).assertExists()
        compose.onNodeWithText("Move selected to quarantine").assertIsNotEnabled()
    }
}
