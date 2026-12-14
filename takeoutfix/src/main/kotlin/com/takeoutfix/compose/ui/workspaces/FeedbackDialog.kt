package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.CompactTextField
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.updates.FeedbackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
fun FeedbackDialog(
    feedbackService: FeedbackService,
    defaultEmail: String = "",
    owner: java.nio.file.Path,
    onDismiss: () -> Unit
) = key(owner, defaultEmail) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    var category by remember { mutableStateOf("general") }
    var message by remember { mutableStateOf("") }
    var email by remember { mutableStateOf(defaultEmail) }
    var sending by remember { mutableStateOf(false) }
    var sentNotice by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        SurfaceCard(modifier = Modifier.width(460.dp), padding = TakeoutSpacing.xl) {
            Text("Send feedback", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
            Spacer(Modifier.height(TakeoutSpacing.xs))
            Text("Share suggestions, bug reports, or feature ideas directly with the TakeoutFix team.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            Spacer(Modifier.height(TakeoutSpacing.md))

            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                listOf("general" to "General", "feature" to "Feature idea", "bug" to "Bug report").forEach { (id, label) ->
                    if (category == id) {
                        PrimaryButton(label, onClick = { category = id }, compact = true)
                    } else {
                        SecondaryButton(label, onClick = { category = id }, compact = true)
                    }
                }
            }
            Spacer(Modifier.height(TakeoutSpacing.md))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(TakeoutDimens.buttonRadius))
                    .background(colors.elevated)
                    .border(1.dp, colors.border, RoundedCornerShape(TakeoutDimens.buttonRadius))
                    .padding(12.dp)
            ) {
                if (message.isEmpty()) {
                    Text("Tell us what worked well or what we should improve...", style = TakeoutTextStyles.body, color = colors.textSecondary)
                }
                BasicTextField(
                    value = message,
                    onValueChange = { message = it; errorText = null },
                    textStyle = TakeoutTextStyles.body.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxSize().semantics { contentDescription = "Feedback message" }
                )
            }
            Spacer(Modifier.height(TakeoutSpacing.sm))

            CompactTextField(
                value = email,
                onValueChange = { email = it; errorText = null },
                placeholder = "Reply email (optional)",
                leadingIcon = Icons.Outlined.Email,
                modifier = Modifier.fillMaxWidth(),
                accessibleName = "Reply email (optional)"
            )

            sentNotice?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.success)
            }
            errorText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }

            Spacer(Modifier.height(TakeoutSpacing.lg))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SecondaryButton("Close", onClick = onDismiss)
                Spacer(Modifier.width(TakeoutSpacing.sm))
                PrimaryButton(
                    text = if (sending) "Sending..." else "Send feedback",
                    enabled = !sending && message.isNotBlank() && sentNotice == null,
                    onClick = {
                        val text = message.trim()
                        val reply = email.trim()
                        val topic = category
                        if (text.length > 4000) {
                            errorText = "Use 4,000 characters or fewer."
                            return@PrimaryButton
                        }
                        if (reply.isNotEmpty() && (reply.length > 320 || !reply.matches(Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")))) {
                            errorText = "Enter a valid reply email address or leave it blank."
                            return@PrimaryButton
                        }
                        sending = true
                        errorText = null
                        scope.launch {
                            try {
                                runInterruptible(Dispatchers.IO) {
                                    feedbackService.submitFeedback(topic, text, reply)
                                }
                                sentNotice = "Thank you! Your feedback has been received."
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                errorText = "Couldn’t send your feedback. Please try again."
                            } finally {
                                sending = false
                            }
                        }
                    }
                )
            }
        }
    }
}
