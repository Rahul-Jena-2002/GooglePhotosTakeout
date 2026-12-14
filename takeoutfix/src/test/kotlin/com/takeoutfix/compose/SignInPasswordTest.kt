package com.takeoutfix.compose

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.takeoutfix.auth.AuthSession
import com.takeoutfix.auth.CredentialStore
import com.takeoutfix.auth.GoogleAuthService
import com.takeoutfix.auth.SessionManager
import com.takeoutfix.auth.UserSyncBridgeService
import java.util.concurrent.CompletableFuture
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.workspaces.SignInDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SignInPasswordTest {
    @get:Rule val compose = createComposeRule()

    @Test fun websiteSignInCancelsPendingCallback() = exerciseSignIn(cancel = true)
    @Test fun websiteSignInCommitsVerifiedSession() = exerciseSignIn()
    @Test fun websiteSignInRejectsLateCallback() = exerciseSignIn(changed = true)

    private fun exerciseSignIn(cancel: Boolean = false, changed: Boolean = false) {
        val pending = CompletableFuture<AuthSession>()
        val manager = object : SessionManager() {
            var active = AuthSession.unauthenticated()
            override fun getCurrentSession() = active
        }
        val auth = object : GoogleAuthService() {
            override fun getSessionManager() = manager
            override fun authenticateOnWebsite() = pending
        }
        val bridge = object : UserSyncBridgeService(auth, CredentialStore()) {
            var saved: AuthSession? = null
            override fun commitAuthenticatedSession(session: AuthSession) { saved = session }
        }
        var dismissed = false
        val session = AuthSession("fixture", "test@example.test", "", "", "dummy", "", Long.MAX_VALUE)
        try {
            compose.setContent { TakeoutTheme { SignInDialog(bridge) { dismissed = true } } }
            compose.onNodeWithText("Continue with Google").performClick()
            compose.waitUntil { pending.numberOfDependents > 0 }
            if (changed) {
                manager.active = AuthSession("new", "new@example.test", "", "", "dummy", "", Long.MAX_VALUE)
                pending.complete(session)
                compose.waitUntil { compose.onAllNodes(androidx.compose.ui.test.hasText("Your account changed. Please sign in again.")).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Your account changed. Please sign in again.").assertExists()
                assertEquals(false, dismissed)
                assertEquals(null, bridge.saved)
                return
            } else if (cancel) {
                compose.onNodeWithText("Cancel").performClick()
                compose.waitUntil { pending.isCancelled }
            } else {
                pending.complete(session)
            }
            compose.waitUntil { dismissed }
            compose.runOnIdle { assertEquals(if (cancel) null else session, bridge.saved) }
        } finally {
            pending.cancel(false)
            bridge.shutdown()
        }
    }

    @Test fun credentialsStayInTheBrowser() {
        compose.setContent { TakeoutTheme { SignInDialog(null) {} } }
        compose.onNodeWithContentDescription("Email address").assertDoesNotExist()
        compose.onNodeWithContentDescription("Password").assertDoesNotExist()
        compose.onNodeWithText("Continue with Google").assertExists()
    }
}
