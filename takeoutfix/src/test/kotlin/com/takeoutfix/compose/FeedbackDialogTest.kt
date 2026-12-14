package com.takeoutfix.compose

import androidx.compose.ui.test.*
import androidx.compose.runtime.mutableStateOf
import java.nio.file.Path
import androidx.compose.ui.test.junit4.createComposeRule
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.ui.workspaces.FeedbackDialog
import com.takeoutfix.updates.FeedbackService
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FeedbackDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchingOwnersClearsPrivateDraftEvenWithTheSameReplyAddress() {
        val owner = mutableStateOf(Path.of("first"))
        val service = FeedbackService()
        compose.setContent { TakeoutTheme { FeedbackDialog(service, "shared@example.test", owner.value) {} } }
        compose.onNodeWithContentDescription("Feedback message").performTextInput("Private draft")
        compose.onNodeWithContentDescription("Reply email (optional)").performTextReplacement("private@example.test")
        compose.onNodeWithText("Private draft").assertExists()
        compose.runOnIdle { owner.value = Path.of("second") }
        compose.onNodeWithText("Private draft").assertDoesNotExist()
        compose.onNodeWithText("private@example.test").assertDoesNotExist()
        compose.onNodeWithText("shared@example.test").assertExists()
    }

    @Test fun validatesBeforeSendingAndKeepsTransportErrorsPrivate() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val service = object : FeedbackService() {
            override fun submitFeedback(category: String, message: String, email: String) {
                assertEquals("general", category)
                assertEquals("Sample", message)
                assertEquals("", email)
                if (calls.incrementAndGet() == 1) throw java.io.IOException("private-fixture")
            }
        }
        compose.setContent { TakeoutTheme { FeedbackDialog(service, "invalid", Path.of("guest")) {} } }
        val send = compose.onNode(hasText("Send feedback") and hasClickAction())
        val message = compose.onNodeWithContentDescription("Feedback message")
        message.performTextInput("Sample")
        send.performClick()
        compose.onNodeWithText("Enter a valid reply email address or leave it blank.").assertExists()
        compose.onNodeWithContentDescription("Reply email (optional)").performTextClearance()
        message.performTextReplacement("a".repeat(4001))
        send.performClick()
        compose.onNodeWithText("Use 4,000 characters or fewer.").assertExists()
        assertEquals(0, calls.get())
        message.performTextReplacement("Sample")
        send.performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Couldn’t send your feedback. Please try again.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("private-fixture", substring = true).assertDoesNotExist()
        send.performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Thank you! Your feedback has been received.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, calls.get())
    }
}
