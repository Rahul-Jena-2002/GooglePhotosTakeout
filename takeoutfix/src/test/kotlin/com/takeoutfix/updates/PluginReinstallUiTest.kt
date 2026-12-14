package com.takeoutfix.updates

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.sun.net.httpserver.HttpServer
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.workspaces.ExtensionsWorkspace
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.prefs.Preferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginReinstallUiTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun guestCanReinstallWithoutSignInAndBadChecksumPreservesOriginal() {
        val folder = temporary.root.toPath()
        val prefs = Preferences.userRoot().node("takeoutfix-tests/plugin-ui/${UUID.randomUUID()}")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:${server.address.port}"
        val endpoint = "takeoutfix.plugins.url"
        val previousEndpoint = System.getProperty(endpoint)
        val releaseCatalog = CountDownLatch(1)
        val catalogJson = """{"plugins":[{"id":"video-encoder","name":"Video Encoder","version":"3.2.1",
            "downloadUrl":"$origin/plugins/video-encoder.jar","sha256":"${"a".repeat(64)}"}]}""".toByteArray()
        server.createContext("/plugins.json") { request ->
            releaseCatalog.await(10, TimeUnit.SECONDS)
            request.sendResponseHeaders(200, catalogJson.size.toLong())
            request.responseBody.use { it.write(catalogJson) }
        }
        server.createContext("/plugins/video-encoder.jar") { request ->
            request.sendResponseHeaders(200, 3)
            request.responseBody.use { it.write(byteArrayOf(1, 2, 3)) }
        }
        try {
            server.start()
            System.setProperty(endpoint, "$origin/plugins.json")
            val catalog = PluginCatalogService(folder, prefs)
            Files.createFile(folder.resolve("video-encoder.jar"))
            catalog.setInstalled("video-encoder", true)
            val state = TakeoutAppState()
            val dark = mutableStateOf(false)
            compose.setContent {
                TakeoutTheme(darkTheme = dark.value, reduceMotion = true) { ExtensionsWorkspace(state, catalog) {} }
            }

            compose.onNodeWithText("Loading available plugins").assertIsDisplayed()
            compose.onNodeWithText("No additional plugins are available.").assertDoesNotExist()
            compose.runOnIdle { dark.value = true }
            compose.onNodeWithText("Loading available plugins").assertIsDisplayed()
            releaseCatalog.countDown()

            val action = compose.onAllNodesWithText("Install version 3.2.1")
            compose.waitUntil(timeoutMillis = 5_000) { action.fetchSemanticsNodes().isNotEmpty() }
            action.onFirst().assertIsDisplayed().performClick()
            val failure = compose.onAllNodesWithText("Couldn’t install this extension. Please try again.")
            compose.waitUntil(timeoutMillis = 5_000) { failure.fetchSemanticsNodes().isNotEmpty() }
            assertFalse(state.signInDialogOpen)
            assertEquals(0L, Files.size(folder.resolve("video-encoder.jar")))
            compose.onNodeWithText("Installed (1)").assertIsDisplayed()
            compose.onNodeWithText("Loading available plugins").assertDoesNotExist()
            compose.onNodeWithText("No additional plugins are available.").assertIsDisplayed()
        } finally {
            releaseCatalog.countDown()
            server.stop(0)
            if (previousEndpoint == null) System.clearProperty(endpoint)
            else System.setProperty(endpoint, previousEndpoint)
            prefs.removeNode()
        }
    }
}
