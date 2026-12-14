package com.takeoutfix.compose

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import com.sun.net.httpserver.HttpServer
import com.takeoutfix.compose.ui.workspaces.OtaUpdateDialog
import com.takeoutfix.compose.ui.workspaces.VerifiedUpdate
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.updates.UpdateCheckerService
import com.takeoutfix.updates.UpdateVerifier
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AutomaticUpdateTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun closingDialogKeepsDownloadRunning() {
        val bytes = "update fixture".toByteArray()
        val source = Files.createTempFile("update-source", ".jar").toFile()
        source.writeBytes(bytes)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/update.jar") { exchange ->
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val checker = UpdateCheckerService()
        val verified = mutableStateOf<VerifiedUpdate?>(null)
        val visible = mutableStateOf(true)
        val info = UpdateCheckerService.UpdateInfo("v99", "", "", "", "http://127.0.0.1:${server.address.port}/update.jar", true, UpdateVerifier.computeSha256(source), bytes.size.toLong(), null)
        try {
            composeRule.setContent {
                OtaUpdateDialog(info, {}, verified.value, { verified.value = it }, checker, visible = visible.value) { visible.value = false }
            }
            composeRule.waitUntil(10_000) { started.count == 0L }
            composeRule.onNodeWithText("Restart to update").assertDoesNotExist()
            composeRule.onNodeWithText("Close").performClick()
            org.junit.Assert.assertFalse(visible.value)
            release.countDown()
            composeRule.waitUntil(10_000) { verified.value != null }
            assertNotNull(verified.value)
            composeRule.runOnIdle { visible.value = true }
            composeRule.onNodeWithText("Verified and ready to install.").assertExists()
            composeRule.onNodeWithText("Restart to update").assertIsEnabled()
            composeRule.onNodeWithText("Close").performClick()
            composeRule.waitForIdle()
            org.junit.Assert.assertTrue(verified.value!!.file.delete())
            composeRule.waitUntil(5_000) { verified.value == null }
            composeRule.runOnIdle { visible.value = true }
            composeRule.onNodeWithText("Verified and ready to install.").assertDoesNotExist()
            composeRule.onNodeWithText("Restart to update").assertDoesNotExist()
            composeRule.onNodeWithText("Download update").assertIsEnabled()
        } finally {
            release.countDown()
            verified.value?.file?.delete()
            source.delete()
            checker.shutdown()
            server.stop(0)
        }
    }

    @Test fun failedAutomaticDownloadCanBeRetried() {
        val bytes = "update fixture".toByteArray()
        val source = Files.createTempFile("update-source", ".jar").toFile().apply { writeBytes(bytes) }
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/update.jar") { exchange ->
            val attempt = requests.incrementAndGet()
            if (attempt == 1) {
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
                return@createContext
            }
            val response = if (attempt == 2) ByteArray(bytes.size) else bytes
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        val checker = UpdateCheckerService()
        val verified = mutableStateOf<VerifiedUpdate?>(null)
        val info = UpdateCheckerService.UpdateInfo("v99", "", "", "", "http://127.0.0.1:${server.address.port}/update.jar", true, UpdateVerifier.computeSha256(source), bytes.size.toLong(), null)
        try {
            val handoffs = java.util.concurrent.CopyOnWriteArrayList<VerifiedUpdate>()
            composeRule.setContent {
                OtaUpdateDialog(info, {}, verified.value, { verified.value = it }, checker, restart = {
                    handoffs.add(it)
                    if (handoffs.size == 1) throw java.io.IOException("Installer unavailable")
                }) {}
            }
            composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("Couldn’t download the update. Check your connection and try again.").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText("Downloading", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("Restart to update").assertDoesNotExist()
            composeRule.onNodeWithText("Download update").performClick()
            composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("Installer verification failed. Please download directly from GitHub Releases.").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText("Downloading", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("Restart to update").assertDoesNotExist()
            composeRule.onNodeWithText("Download update").performClick()
            composeRule.waitUntil(10_000) { verified.value != null }
            composeRule.onNodeWithText("Restart to update").assertIsEnabled()
            assertNotNull(verified.value)
            org.junit.Assert.assertEquals(3, requests.get())
            val restart = composeRule.onNodeWithText("Restart to update")
            restart.performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithText("Couldn’t open the installer", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            restart.assertIsEnabled().performClick()
            composeRule.waitUntil(5_000) { handoffs.size == 2 }
            handoffs.forEach { org.junit.Assert.assertSame(verified.value, it) }
            org.junit.Assert.assertEquals(3, requests.get())
        } finally {
            verified.value?.file?.delete()
            source.delete()
            checker.shutdown()
            server.stop(0)
        }
    }

    @Test fun newerOfferReplacesInFlightDownload() {
        val bytes = "update fixture".toByteArray()
        val source = Files.createTempFile("update-source", ".jar").toFile().apply { writeBytes(bytes) }
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/first.jar") { exchange ->
            firstStarted.countDown()
            releaseFirst.await(10, TimeUnit.SECONDS)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/second.jar") { exchange ->
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val checker = UpdateCheckerService()
        val verified = mutableStateOf<VerifiedUpdate?>(null)
        val base = "http://127.0.0.1:${server.address.port}"
        val hash = UpdateVerifier.computeSha256(source)
        val first = UpdateCheckerService.UpdateInfo("v99", "", "", "", "$base/first.jar", true, hash, bytes.size.toLong(), null)
        val second = UpdateCheckerService.UpdateInfo("v100", "", "", "", "$base/second.jar", true, hash, bytes.size.toLong(), null)
        val current = mutableStateOf(first)
        val acceptedVersions = mutableListOf<String>()
        try {
            composeRule.setContent { OtaUpdateDialog(current.value, { current.value = it }, verified.value, { acceptedVersions.add(it!!.info.versionTag()); verified.value = it }, checker, visible = false) {} }
            composeRule.waitUntil(10_000) { firstStarted.count == 0L }
            composeRule.runOnIdle { current.value = second }
            releaseFirst.countDown()
            composeRule.waitUntil(10_000) { verified.value != null }
            org.junit.Assert.assertEquals("v100", verified.value?.info?.versionTag())
            org.junit.Assert.assertEquals(listOf("v100"), acceptedVersions)
        } finally {
            releaseFirst.countDown()
            verified.value?.file?.delete()
            source.delete()
            checker.shutdown()
            server.stop(0)
        }
    }

    @Test fun changedInstallerLosesRestartActionWithoutReopeningDialog() {
        val file = Files.createTempFile("update-source", ".jar").toFile().apply { writeText("fixture") }
        val info = UpdateCheckerService.UpdateInfo("v99", "", "", "", "https://example.test/app.jar", true, UpdateVerifier.computeSha256(file), file.length(), null)
        val verified = mutableStateOf(VerifiedUpdate.verify(info, file))
        val checker = UpdateCheckerService()
        try {
            composeRule.setContent {
                OtaUpdateDialog(info, {}, verified.value, { verified.value = it }, checker, autoDownload = false) {}
            }
            composeRule.onNodeWithText("Restart to update").assertIsEnabled()
            file.appendText("changed")
            composeRule.waitUntil(5_000) { verified.value == null }
            composeRule.onNodeWithText("Restart to update").assertDoesNotExist()
            composeRule.onNodeWithText("Download update").assertIsEnabled()
        } finally {
            file.delete()
            checker.shutdown()
        }
    }

    @Test fun restartWaitsForActiveRestore() {
        val file = Files.createTempFile("update-source", ".jar").toFile().apply { writeText("fixture") }
        val info = UpdateCheckerService.UpdateInfo("v99", "", "", "", "https://example.test/app.jar", true, UpdateVerifier.computeSha256(file), file.length(), null)
        val verified = VerifiedUpdate.verify(info, file)
        val state = TakeoutAppState().apply { activePreparationCount = 1 }
        val checker = UpdateCheckerService()
        try {
            composeRule.setContent {
                OtaUpdateDialog(info, {}, verified, {}, checker, autoDownload = false, canRestart = { state.canRestartForUpdate }) {}
            }
            composeRule.onNodeWithText("Restart to update").assertIsNotEnabled()
            composeRule.onNodeWithText("TakeoutFix will close and open the installer. The installed Windows app will reopen after a successful update.").assertIsDisplayed()
            composeRule.runOnIdle { state.activePreparationCount = 0; state.activeTaskCount = 1 }
            composeRule.onNodeWithText("Restart to update").assertIsNotEnabled()
            composeRule.runOnIdle { state.activeTaskCount = 0 }
            composeRule.onNodeWithText("Restart to update").assertIsEnabled()
        } finally {
            file.delete()
            checker.shutdown()
        }
    }
}
