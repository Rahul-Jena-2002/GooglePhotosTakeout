package com.takeoutfix.compose

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.CompareWorkspace
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FolderCompareTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test fun lightComparison() = compare(false)
    @Test fun darkComparison() = compare(true)

    private fun compare(dark: Boolean) {
        val source = temporary.newFolder("original")
        val backup = temporary.newFolder("backup")
        val state = TakeoutAppState().apply { activeTaskCount = 1 }
        compose.setContent {
            TakeoutTheme(darkTheme = dark, reduceMotion = true) { CompareWorkspace(state) }
        }
        compose.onNodeWithContentDescription("Original folder").performTextReplacement(source.invariantSeparatorsPath + "/")
        val destination = compose.onNodeWithContentDescription("Backup / Restored folder")
        destination.performTextReplacement(backup.invariantSeparatorsPath + "/")
        val start = compose.onNode(hasText("Compare folders") and hasClickAction())
        start.assertIsNotEnabled()
        compose.runOnIdle { state.activeTaskCount = 0 }
        fun expectResult(label: String) {
            start.assertIsEnabled().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        expectResult("No supported photos or videos were found in either folder.")
        source.resolve("photo.jpg").writeText("original")
        expectResult("photo.jpg")
        compose.onNode(hasText("Only in backup") and hasClickAction()).performClick().assertIsSelected()
        compose.onNodeWithText("No files match this filter.").assertExists()
        backup.resolve("photo.jpg").writeText("original")
        expectResult("All compared files match.")
        destination.performTextReplacement(backup.resolve("missing").absolutePath)
        compose.onNodeWithText("All compared files match.").assertDoesNotExist()
        expectResult("Select two valid folders to compare.")
        destination.performTextReplacement(backup.absolutePath)
        compose.onNodeWithText("Select two valid folders to compare.").assertDoesNotExist()
    }
}
