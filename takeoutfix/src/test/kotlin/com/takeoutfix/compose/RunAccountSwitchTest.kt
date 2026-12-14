package com.takeoutfix.compose

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.takeoutfix.auth.UserController
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.ui.shell.AppShell
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.shared.history.OperationHistoryService
import java.time.Instant
import java.util.function.Consumer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.springframework.context.support.GenericApplicationContext

class RunAccountSwitchTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val home = TemporaryFolder()

    @Test fun openRunsFollowsAccountAndSignOut() = checkAccountSwitch(WorkspaceRoute.Operations)
    @Test fun overviewTotalsFollowAccountAndSignOut() = checkAccountSwitch(WorkspaceRoute.Overview)

    private fun checkAccountSwitch(route: WorkspaceRoute) {
        val originalHome = System.getProperty("user.home")
        System.setProperty("user.home", home.root.absolutePath)
        try {
            val listeners = mutableSetOf<Consumer<Map<String, Any>>>()
            val bridge = object : UserSyncBridgeService() {
                override fun verifyStartupSession(onComplete: Consumer<Boolean>?) = Unit
                override fun checkRestoreSettings() = RestoreSettingsStatus.READY
                override fun addListener(listener: Consumer<Map<String, Any>>) { listeners.add(listener) }
                override fun removeListener(listener: Consumer<Map<String, Any>>) { listeners.remove(listener) }
            }
            // Deliver profile events without persisting fixture credentials to the OS keyring.
            UserController.setProfileUpdateListener { profile -> listeners.toList().forEach { it.accept(profile) } }
            fun signIn(uid: String) = UserController.syncUser(mapOf(
                "uid" to uid, "email" to "$uid@example.test", "idToken" to "fixture"
            ))
            fun expectRun(label: String, hidden: String) {
                compose.waitUntil(5_000) {
                    compose.mainClock.advanceTimeBy(64)
                    compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(hidden).assertDoesNotExist()
                if (route == WorkspaceRoute.Overview) {
                    for ((name, totals) in mapOf(
                        "first restore" to listOf("12,345", "2.0 MB"),
                        "second restore" to listOf("6,789", "3.0 MB"),
                        "No runs yet." to listOf("0 B")
                    )) {
                        for (value in totals) {
                            val metric = compose.onNodeWithText(value)
                            if (name == label) metric.assertExists() else metric.assertDoesNotExist()
                        }
                    }
                }
            }
            try {
                for (uid in listOf("second", "first")) {
                    signIn(uid)
                    val directory = UserController.activityDirectory()
                    val file = directory.resolve("operations_history.json").toFile()
                    val stats = SessionStatsService.forActivityDirectory(directory)
                    if (uid == "first") stats.record(12345L, 2L shl 20)
                    else stats.record(6789L, 3L shl 20)
                    val now = Instant.now()
                    OperationHistoryService(file).recordOperation("$uid restore", "SUCCESS", now, now, 1, 30, "Fixture", "")
                }
                GenericApplicationContext().use { context ->
                    context.beanFactory.registerSingleton("userSync", bridge)
                    context.refresh()
                    val state = TakeoutAppState().apply {
                        currentRoute = route
                        reduceMotion = true
                    }
                    compose.mainClock.autoAdvance = false
                    compose.setContent { AppShell(state, context) }
                    expectRun("first restore", "second restore")
                    compose.runOnUiThread { signIn("second") }
                    expectRun("second restore", "first restore")
                    compose.runOnUiThread { UserController.logout() }
                    expectRun(if (route == WorkspaceRoute.Overview) "No runs yet." else "No completed runs yet.", "second restore")
                    compose.onNodeWithText("first restore").assertDoesNotExist()
                    compose.runOnUiThread { signIn("first") }
                    expectRun("first restore", "second restore")
                }
            } finally {
                UserController.setProfileUpdateListener(null)
                UserController.logout()
                bridge.shutdown()
            }
        } finally {
            System.setProperty("user.home", originalHome)
        }
    }
}
