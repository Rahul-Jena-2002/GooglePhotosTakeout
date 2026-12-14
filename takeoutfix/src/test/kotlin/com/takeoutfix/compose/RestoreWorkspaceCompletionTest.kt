package com.takeoutfix.compose

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.auth.FailingUsageBridge
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.RestoreWorkspace
import com.takeoutfix.restore.PowerManager
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.restore.infrastructure.ExtractionService
import com.takeoutfix.shared.history.OperationHistoryService
import com.takeoutfix.shared.history.RunResultsParser
import java.nio.file.Files
import java.time.Instant
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RestoreWorkspaceCompletionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun leavingPreparedArchiveRemovesItsTemporaryCopy() {
        val source = temporary.newFolder("zip-source").toPath()
        val output = temporary.newFolder("zip-output").toPath()
        val owner = temporary.newFolder("zip-owner").toPath()
        val photoName = "test-${java.util.UUID.randomUUID()}.jpg"
        java.util.zip.ZipOutputStream(Files.newOutputStream(source.resolve("takeout.zip"))).use {
            it.putNextEntry(java.util.zip.ZipEntry(photoName))
            it.write("fixture".toByteArray())
            it.closeEntry()
        }
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val visible = mutableStateOf(true)
        val extractor = HeldExtraction()
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                if (visible.value) RestoreWorkspace(state, extractor, SessionStatsService.forActivityDirectory(owner),
                    OperationHistoryService(owner.resolve("operations_history.json").toFile()), null, completionScope)
                else Text("Other workspace")
            }
        }
        clickWhenReady("Scan archive")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Continue").fetchSemanticsNodes().isNotEmpty() }
        val tempRoot = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"))
        val extracted = Files.list(tempRoot).use { paths ->
            paths.filter { it.fileName.toString().startsWith("takeoutfix-unzip-") && Files.exists(it.resolve(photoName)) }
                .findFirst().orElseThrow()
        }
        compose.runOnIdle { visible.value = false }
        compose.waitUntil(10_000) { !Files.exists(extracted) }
        assertTrue(Files.exists(source.resolve("takeout.zip")))
    }

    @Test
    fun damagedArchiveShowsRecoveryGuidanceWithoutRawException() {
        val source = temporary.newFolder("damaged").toPath()
        val output = temporary.newFolder("output").toPath()
        val owner = temporary.newFolder("owner").toPath()
        Files.writeString(source.resolve("private-fixture.zip"), "invalid zip")
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                RestoreWorkspace(state, extractor, SessionStatsService.forActivityDirectory(owner),
                    OperationHistoryService(owner.resolve("operations_history.json").toFile()), null, completionScope)
            }
        }
        clickWhenReady("Scan archive")
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Couldn’t read the ZIP. Download a fresh copy and try again.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("private-fixture.zip", substring = true).assertDoesNotExist()
    }

    @Test
    fun rejectedStartShowsFailureAndReleasesTask() {
        val source = temporary.newFolder("input-start-error").toPath()
        val output = temporary.newFolder("output-start-error").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val owner = temporary.newFolder("owner-start-error").toPath()
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction().apply { rejectStart = true }
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                RestoreWorkspace(state, extractor, SessionStatsService.forActivityDirectory(owner),
                    OperationHistoryService(owner.resolve("operations_history.json").toFile()), null, completionScope)
            }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Restoration failed").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { state.activeTaskCount == 0 }
        compose.onNodeWithText("New restoration").assertIsDisplayed()
        compose.runOnIdle { assertTrue(state.canRestartForUpdate) }
        assertNull(extractor.listener)
    }

    @Test
    fun failedUsageCheckpointDoesNotPreventRunHistory() {
        val source = temporary.newFolder("input-sync-error").toPath()
        val output = temporary.newFolder("output-sync-error").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val owner = temporary.newFolder("owner-sync-error").toPath()
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        val history = OperationHistoryService(owner.resolve("operations_history.json").toFile())
        val bridge = FailingUsageBridge(temporary.newFolder("bridge-sync-error"))
        try {
            compose.setContent {
                val completionScope = rememberCoroutineScope()
                TakeoutTheme(reduceMotion = true) {
                    RestoreWorkspace(state, extractor, SessionStatsService.forActivityDirectory(owner), history, bridge, completionScope)
                }
            }
            clickWhenReady("Scan archive")
            clickWhenReady("Continue")
            clickWhenReady("Start restoration")
            compose.waitUntil(5_000) { extractor.listener != null }
            requireNotNull(extractor.listener).onComplete()
            compose.waitUntil(5_000) { state.activeTaskCount == 0 }
            assertEquals(1, history.loadRecords().size)
            compose.onAllNodesWithText("Restoration finished").onFirst().assertIsDisplayed()
        } finally {
            bridge.allowShutdown()
            bridge.shutdown()
        }
    }

    @Test
    fun pausedRestoreSurvivesWorkspaceRecreation() {
        val source = temporary.newFolder("input-guest").toPath()
        val output = temporary.newFolder("output-guest").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val owner = temporary.newFolder("owner-guest").toPath()
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        val stats = SessionStatsService.forActivityDirectory(owner)
        val history = OperationHistoryService(owner.resolve("operations_history.json").toFile())
        val profile = mutableStateOf("guest")
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                key(profile.value) { RestoreWorkspace(state, extractor, stats, history, null, completionScope) }
            }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        val listener = requireNotNull(extractor.listener)
        clickWhenReady("Pause")
        compose.onNodeWithText("Paused").assertIsDisplayed()
        compose.onNodeWithText("Pause").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(extractor.isPaused)
            state.profileRevision++
            profile.value = "signed-in"
        }
        compose.onNodeWithText("Live activity").assertDoesNotExist()
        clickWhenReady("Resume")
        compose.runOnIdle {
            assertTrue(!extractor.isPaused)
            assertTrue(!state.canRestartForUpdate)
        }
        clickWhenReady("Pause")
        compose.runOnIdle { assertTrue(extractor.isPaused) }
        clickWhenReady("Cancel restore")
        assertTrue(extractor.isCancelled)
        listener.onStopped()
        compose.waitUntil(5_000) { state.canRestartForUpdate }
        compose.onNodeWithText("Cancel restore").assertDoesNotExist()
        compose.onNodeWithText("Choose ZIP files").assertIsDisplayed()
        assertNull(state.restoreControls)
    }

    @Test
    fun guestRunFinishingAfterSignInKeepsItsOriginalActivity() {
        val source = temporary.newFolder("guest-owner-input").toPath()
        val output = temporary.newFolder("guest-owner-output").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val guest = temporary.newFolder("guest-owner").toPath()
        val account = temporary.newFolder("signed-in-owner").toPath()
        val guestStats = SessionStatsService.forActivityDirectory(guest)
        val accountStats = SessionStatsService.forActivityDirectory(account)
        val guestHistory = OperationHistoryService(guest.resolve("operations_history.json").toFile())
        val accountHistory = OperationHistoryService(account.resolve("operations_history.json").toFile())
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val signedIn = mutableStateOf(false)
        val extractor = HeldExtraction().apply { resultBytes = 3L }
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                key(signedIn.value) {
                    RestoreWorkspace(state, extractor, if (signedIn.value) accountStats else guestStats,
                        if (signedIn.value) accountHistory else guestHistory, null, completionScope)
                }
            }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        val listener = requireNotNull(extractor.listener)
        compose.runOnIdle { extractor.guest = false; signedIn.value = true }
        compose.waitForIdle()
        listener.onStats(1, 1, 1, 0, 0)
        listener.onComplete()
        compose.waitUntil(5_000) { guestHistory.loadRecords().isNotEmpty() }
        assertEquals(1L, guestStats.totalFiles)
        assertEquals(3L, guestStats.totalBytes)
        assertEquals(0L, accountStats.totalFiles)
        assertTrue(accountHistory.loadRecords().isEmpty())
        assertEquals(1L, guestHistory.loadRecords().single().itemsProcessed())
    }

    @Test
    fun stoppedRestoreIsNotShownAsCompleted() {
        checkOutcome("stopped", "Restoration stopped", "Stopped") { it.onStopped() }
    }

    @Test
    fun failedRestoreIsNotShownAsCompleted() {
        checkOutcome("failed", "Restoration failed", "Failed") { it.onError(IllegalStateException("fixture error")) }
    }

    @Test
    fun completedRestoreWithErrorsNeedsReview() {
        checkOutcome("review", "Restoration needs review", "Needs review") {
            it.onStats(2, 2, 1, 0, 1)
            it.onComplete()
        }
    }

    private fun checkOutcome(
        name: String,
        heading: String,
        badge: String,
        finish: (ExtractionService.RestorationListener) -> Unit
    ) {
        val source = temporary.newFolder("input-$name").toPath()
        val output = temporary.newFolder("output-$name").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val owner = temporary.newFolder("owner-$name").toPath()
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        val stats = SessionStatsService.forActivityDirectory(owner)
        val history = OperationHistoryService(owner.resolve("operations_history.json").toFile())
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                RestoreWorkspace(state, extractor, stats, history, null, completionScope)
            }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        assertEquals(false, extractor.groupedByDate)
        finish(requireNotNull(extractor.listener))
        compose.waitUntil(5_000) { compose.onAllNodesWithText(heading).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(heading).onFirst().assertIsDisplayed()
        compose.onAllNodesWithText(badge).onFirst().assertIsDisplayed()
        compose.onNodeWithText("Completed").assertDoesNotExist()
    }

    @Test
    fun totalsFailureShowsWarningAndStillSavesHistory() {
        val source = temporary.newFolder("source-totals-warning").toPath()
        val output = temporary.newFolder("output-totals-warning").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val owner = temporary.newFolder("owner-totals-warning").toPath()
        val damaged = Files.writeString(owner.resolve("totals.json"), "invalid")
        val history = OperationHistoryService(owner.resolve("operations_history.json").toFile())
        val stats = SessionStatsService(owner.resolve("totals.json").toFile(), history)
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) { RestoreWorkspace(state, extractor, stats, history, null, completionScope) }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        requireNotNull(extractor.listener).onComplete()
        val warning = "Activity totals could not be saved. They may be lost when you close the app."
        compose.waitUntil(5_000) { compose.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(warning).onFirst().assertIsDisplayed()
        compose.runOnIdle { assertEquals("Activity totals could not be saved", state.statusMessage) }
        assertEquals("invalid", Files.readString(damaged))
        assertEquals(1, history.loadRecords().size)
    }

    @Test
    fun historyFailureKeepsTheRestoredFilesAndShowsAWarning() {
        val source = temporary.newFolder("source-warning").toPath()
        val output = temporary.newFolder("output-warning").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val restored = Files.writeString(output.resolve("photo.jpg"), "restored")
        val owner = temporary.newFolder("owner-warning").toPath()
        val historyFile = Files.writeString(owner.resolve("operations_history.json"), "invalid")
        val history = OperationHistoryService(historyFile.toFile())
        val stats = SessionStatsService.forActivityDirectory(owner)
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) { RestoreWorkspace(state, extractor, stats, history, null, completionScope) }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        val listener = requireNotNull(extractor.listener)
        listener.onStats(1, 1, 1, 0, 0)
        listener.onComplete()
        val warning = "Your photos were restored, but this run could not be saved in history."
        compose.waitUntil(5_000) { compose.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(warning).onFirst().assertIsDisplayed()
        compose.runOnIdle { assertEquals("Run history could not be saved", state.statusMessage) }
        assertEquals("invalid", Files.readString(historyFile))
        assertEquals("restored", Files.readString(restored))
    }

    @Test
    fun switchingAccountsAfterScanPreventsStartingTheOldSelection() {
        val source = temporary.newFolder("input").toPath()
        val output = temporary.newFolder("output").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val owner = temporary.newFolder("previous-account").toPath()
        val history = OperationHistoryService(owner.resolve("operations_history.json").toFile())
        val stats = SessionStatsService.forActivityDirectory(owner)
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val extractor = HeldExtraction()
        compose.setContent {
            TakeoutTheme(reduceMotion = true) {
                RestoreWorkspace(state, extractor, stats, history, null, rememberCoroutineScope(),
                    workspaceOwner = owner)
            }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        clickWhenReady("Start restoration")
        compose.onNodeWithText("Your account changed. Choose your files again.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, state.activeTaskCount)
            assertEquals(null, extractor.listener)
        }
    }

    @Test
    fun closingTheWorkspaceStillRecordsTheRunForItsStartingOwner() {
        val source = temporary.newFolder("input").toPath()
        val output = temporary.newFolder("output").toPath()
        Files.writeString(source.resolve("photo.jpg"), "fixture")
        val report = Files.writeString(output.resolve("restore.log"), "saved report")
        val owner = temporary.newFolder("starting-account")
        val saving = CountDownLatch(1)
        val release = CountDownLatch(1)
        val history = object : OperationHistoryService(owner.resolve("operations_history.json")) {
            override fun recordOperation(type: String, status: String, startedAt: Instant, completedAt: Instant,
                                         items: Long, bytes: Long, summary: String, log: String) {
                saving.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                super.recordOperation(type, status, startedAt, completedAt, items, bytes, summary, log)
            }
        }
        val stats = SessionStatsService.forActivityDirectory(owner.toPath())
        val state = TakeoutAppState().apply {
            pendingResumeRun = RunResultsParser.ResumableRun(source.toString(), output.toString(), 0)
        }
        val onRestore = mutableStateOf(true)
        val extractor = HeldExtraction().apply { resultBytes = 3L }

        compose.setContent {
            val completionScope = rememberCoroutineScope()
            TakeoutTheme(reduceMotion = true) {
                if (onRestore.value) RestoreWorkspace(state, extractor, stats, history, null, completionScope)
                else Text("Other account workspace")
            }
        }
        clickWhenReady("Scan archive")
        clickWhenReady("Continue")
        compose.runOnIdle { assertEquals(0, state.activePreparationCount) }
        clickWhenReady("Start restoration")
        compose.runOnIdle { onRestore.value = false }
        compose.waitForIdle()

        val listener = requireNotNull(extractor.listener)
        listener.onRestoreLogCreated(report)
        listener.onStats(1, 1, 1, 0, 0)
        listener.onComplete()

        try {
            compose.waitUntil(5_000) { saving.count == 0L }
            compose.runOnIdle { assertEquals(1, state.activeTaskCount) }
        } finally {
            release.countDown()
        }
        compose.waitUntil(5_000) { state.activeTaskCount == 0 }
        compose.waitUntil(5_000) { history.loadRecords().isNotEmpty() }
        val completed = history.loadRecords().single()
        assertEquals(1L, completed.itemsProcessed())
        assertEquals(3L, completed.bytesProcessed())
        assertEquals("Restoration finished. Review the results and restored files.", completed.summary())
        assertEquals(report.toString(), completed.restoreLogPath())
        assertEquals(1L, stats.totalFiles)
        assertEquals(3L, stats.totalBytes)
        assertNull(extractor.listener)
        compose.runOnIdle { assertTrue(state.activeTaskCount == 0) }
    }

    private fun clickWhenReady(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(label).performClick()
    }

    private class HeldExtraction : ExtractionService() {
        var groupedByDate: Boolean? = null
        var listener: RestorationListener? = null
        var guest = true
        var rejectStart = false
        var resultBytes = 0L
        override fun getProcessedBytes() = resultBytes

        override fun addRestorationListener(listener: RestorationListener) {
            this.listener = listener
        }

        override fun removeRestorationListener(listener: RestorationListener) {
            if (this.listener === listener) this.listener = null
        }

        override fun startExtraction(
            inputPath: String, outputPath: String, postAction: PowerManager.PostAction,
            takeoutDate: Optional<Instant>, cleanupInput: Boolean, outputZip: Boolean,
            limitFiles: Int, offsetFiles: Int, interpolateMissing: Boolean, organizeYearMonth: Boolean
        ): Future<*> {
            groupedByDate = organizeYearMonth
            if (rejectStart) throw IllegalStateException("fixture start failure")
            return CompletableFuture.completedFuture(Unit)
        }
    }
}
