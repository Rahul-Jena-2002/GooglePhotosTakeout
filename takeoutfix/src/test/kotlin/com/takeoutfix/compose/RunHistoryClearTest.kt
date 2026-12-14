package com.takeoutfix.compose

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.workspaces.OperationsWorkspace
import com.takeoutfix.compose.ui.workspaces.loadInspectorBitmap
import com.takeoutfix.compose.ui.workspaces.restoreReportPath
import com.takeoutfix.shared.history.OperationHistoryService
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunHistoryClearTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun mixedHistoryShowsEachOutcomeWithoutCountingFailuresAsCompleted() {
        val history = OperationHistoryService(temporary.root.resolve("history.json"))
        val time = Instant.now()
        for (status in listOf("SUCCESS", "NEEDS_REVIEW", "FAILED")) {
            history.recordOperation("Restore", status, time, time, 1, 30, "Test", "")
        }
        val dark = mutableStateOf(false)
        compose.setContent { TakeoutTheme(darkTheme = dark.value, reduceMotion = true) { OperationsWorkspace(history) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Run history (3)").fetchSemanticsNodes().isNotEmpty() }
        for (theme in listOf(false, true)) {
            compose.runOnIdle { dark.value = theme }
            compose.onNodeWithText("Completed (3)").assertDoesNotExist()
            for (label in listOf("Completed", "Needs review", "Failed")) {
                compose.onNodeWithText(label).assertIsDisplayed()
            }
        }
    }

    @Test
    fun unreadableHistoryShowsAnErrorAndRefreshCanRecover() {
        val path = temporary.root.toPath().resolve("history.json")
        Files.writeString(path, "invalid history")
        val history = OperationHistoryService(path.toFile())
        val dark = mutableStateOf(false)
        compose.setContent { TakeoutTheme(darkTheme = dark.value, reduceMotion = true) { OperationsWorkspace(history) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Could not read run history.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No completed runs yet.").assertDoesNotExist()
        compose.runOnIdle { dark.value = true }
        compose.onNodeWithText("Could not read run history.", substring = true).assertIsDisplayed()
        Files.writeString(path, "[]")
        compose.onNodeWithText("Refresh").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No completed runs yet.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun historyShowsLoadingInBothThemesUntilTheReadCompletes() {
        val allowRead = CountDownLatch(1)
        val history = object : OperationHistoryService(temporary.newFile()) {
            override fun loadRecordsChecked(): List<OperationRecord> {
                check(allowRead.await(15, TimeUnit.SECONDS))
                return emptyList()
            }
        }
        val dark = mutableStateOf(false)
        try {
            compose.setContent { TakeoutTheme(darkTheme = dark.value, reduceMotion = true) { OperationsWorkspace(history) } }
            compose.onNodeWithText("Loading runs").assertIsDisplayed()
            compose.onNodeWithText("No completed runs yet.").assertDoesNotExist()
            compose.runOnIdle { dark.value = true }
            compose.onNodeWithText("Loading runs").assertIsDisplayed()
            allowRead.countDown()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("No completed runs yet.").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Loading runs").assertDoesNotExist()
        } finally {
            allowRead.countDown()
        }
    }

    @Test
    fun inspectorPreservesPortraitAndPanoramaProportionsWithinTheDecodeLimit() {
        val file = temporary.newFile("preview.png")
        for ((width, height) in listOf(240 to 600, 1920 to 320)) {
            ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", file)
            val preview = requireNotNull(loadInspectorBitmap(file))
            assertEquals(width * preview.height, height * preview.width)
            assertTrue(maxOf(preview.width, preview.height) <= 960)
        }
        file.writeText("incomplete image")
        assertEquals(null, loadInspectorBitmap(file))
    }

    @Test
    fun onlyExistingRestoreReportsCanBeOpenedFromHistory() {
        val root = temporary.root.toPath()
        val legacy = Files.createFile(root.resolve("restoration_log.log"))
        assertEquals(legacy, restoreReportPath(legacy.toString()))
        assertEquals(null, restoreReportPath(legacy.fileName.toString()))
        assertEquals(null, restoreReportPath(Files.createFile(root.resolve("other.log")).toString()))
        assertEquals(null, restoreReportPath(Files.createFile(root.resolve("restoration_log.log.txt")).toString()))
        assertEquals(null, restoreReportPath("bad\u0000path"))
        Files.delete(legacy)
        assertEquals(null, restoreReportPath(legacy.toString()))
        Files.createDirectory(legacy)
        assertEquals(null, restoreReportPath(legacy.toString()))
    }

    @Test
    fun missingLogShowsGuidanceAndRefreshReadsReplacementAtSamePath() {
        val report = temporary.root.toPath().resolve("restoration_log.log")
        Files.writeString(report, "[SUCCESS] Restored first.jpg\n")
        val history = OperationHistoryService(temporary.root.resolve("operations_history.json"))
        val time = Instant.now()
        history.recordOperation("Test restore", "SUCCESS", time, time, 1, 30, "Finished", report.toString())
        val id = history.loadRecordsChecked().single().id()
        compose.setContent {
            TakeoutTheme(reduceMotion = true) { OperationsWorkspace(history, initialSelectedId = id) }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("first.jpg").fetchSemanticsNodes().isNotEmpty() }
        Files.delete(report)
        compose.onNodeWithText("Open log").performClick()
        val error = "Couldn’t open the log. Check the output folder and select Refresh."
        compose.waitUntil(5_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(error).assertIsDisplayed()
        Files.writeString(report, "[SUCCESS] Restored second.jpg\n")
        compose.onNodeWithText("Refresh").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("second.jpg").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(error).assertDoesNotExist()
        compose.onNodeWithText("first.jpg").assertDoesNotExist()
    }

    @Test
    fun refreshLoadsTheNewReportForTheSameRun() {
        val root = temporary.root.toPath()
        val first = Files.writeString(root.resolve("restoration_log-${java.util.UUID.randomUUID()}.log"), "[SUCCESS] Restored first.jpg\n")
        val second = Files.writeString(root.resolve("restoration_log-${java.util.UUID.randomUUID()}.log"), "[SUCCESS] Restored second.jpg\n")
        val report = AtomicReference(first)
        val allowRefresh = CountDownLatch(1)
        val time = Instant.now()
        val history = object : OperationHistoryService(temporary.newFile()) {
            override fun loadRecordsChecked(): List<OperationRecord> {
                val path = report.get()
                if (path == second) check(allowRefresh.await(15, TimeUnit.SECONDS))
                return listOf(OperationRecord("same-run", "Test restore", "SUCCESS", time, time, 1, 30, "Finished", path.toString()))
            }
        }
        val dark = mutableStateOf(false)
        compose.setContent {
            TakeoutTheme(darkTheme = dark.value, reduceMotion = true) { OperationsWorkspace(history, initialSelectedId = "same-run") }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("first.jpg").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("first.jpg").assertIsDisplayed()
        report.set(second)
        try {
            compose.onNodeWithText("Refresh").performClick()
            for (theme in listOf(false, true)) {
                compose.runOnIdle { dark.value = theme }
                compose.onNodeWithText("Loading runs").assertIsDisplayed()
                compose.onNodeWithText("first.jpg").assertDoesNotExist()
                compose.onNodeWithText("Open log").assertDoesNotExist()
                compose.onNodeWithText("Clear history").assertDoesNotExist()
            }
        } finally {
            allowRefresh.countDown()
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("second.jpg").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("first.jpg").assertDoesNotExist()
    }

    @Test
    fun unsuccessfulClearKeepsResultsAndCanBeRetried() {
        val historyFile = temporary.root.toPath().resolve("operations_history.json")
        val report = Files.writeString(temporary.root.toPath().resolve("restore.log"), "saved report")
        val history = OperationHistoryService(historyFile.toFile())
        val time = Instant.now()
        history.recordOperation("Test restore", "SUCCESS", time, time, 1, 30, "Finished", report.toString())
        val original = Files.readString(historyFile)

        compose.setContent { TakeoutTheme(reduceMotion = true) { OperationsWorkspace(history) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Clear history").fetchSemanticsNodes().isNotEmpty() }
        Files.delete(historyFile)
        Files.createDirectory(historyFile)

        openAndConfirm()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Could not clear run history.", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Test restore").assertIsDisplayed()
        assertTrue(Files.isDirectory(historyFile))

        Files.delete(historyFile)
        Files.writeString(historyFile, original)
        openAndConfirm()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Test restore").fetchSemanticsNodes().isEmpty() }
        assertFalse(Files.exists(historyFile))
        assertEquals("saved report", Files.readString(report))
    }

    private fun openAndConfirm() {
        compose.onNodeWithText("Clear history").performClick()
        compose.onNodeWithText("Clear run history?").assertIsDisplayed()
        compose.onNodeWithText("This removes saved run summaries. Activity totals and preferences are not reset. A restore in progress may add a new run. Your photos and log files are not deleted.").assertIsDisplayed()
        compose.onAllNodesWithText("Clear history").onLast().performClick()
    }
}
