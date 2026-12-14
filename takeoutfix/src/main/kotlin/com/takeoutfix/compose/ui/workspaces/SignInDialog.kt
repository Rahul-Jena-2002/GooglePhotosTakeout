package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.auth.AuthSession
import com.takeoutfix.network.DirectAuthHttpsService
import com.takeoutfix.compose.ui.shell.CANONICAL_WEBSITE
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.SurfaceCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch

@Composable
fun SignInDialog(
    userSync: UserSyncBridgeService?,
    onDismiss: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    var signInJob by remember { mutableStateOf<Job?>(null) }
    val dismiss = {
        signInJob?.cancel()
        onDismiss()
    }

    fun signIn(authenticate: suspend (UserSyncBridgeService) -> AuthSession?) {
        val bridge = userSync ?: return
        val manager = bridge.sessionManager
        val previous = manager.currentSession
        busy = true
        error = null
        signInJob = scope.launch {
            try {
                val session = authenticate(bridge)
                currentCoroutineContext().ensureActive()
                if (session?.isAuthenticated != true) {
                    error = "Couldn’t verify your sign-in. Please try again."
                    return@launch
                }
                if (!bridge.commitIfCurrent(previous, session)) {
                    error = "Your account changed. Please sign in again."
                    return@launch
                }
                onDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = DirectAuthHttpsService.displayMessage(failure, "Couldn’t sign in. Please try again.")
            } finally {
                busy = false
            }
        }
    }

    Dialog(onDismissRequest = dismiss) {
        SurfaceCard(modifier = Modifier.width(420.dp), padding = TakeoutSpacing.xl) {
            Text("Sign in to TakeoutFix", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
            Spacer(Modifier.height(TakeoutSpacing.xs))
            Text(
                "Continue in your browser, then confirm the connection to TakeoutFix. You can restore files without signing in.",
                style = TakeoutTextStyles.secondary,
                color = colors.textSecondary
            )
            Spacer(Modifier.height(TakeoutSpacing.lg))

            error?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }

            Spacer(Modifier.height(TakeoutSpacing.md))
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                SecondaryButton("Privacy Policy", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/privacy") })
                SecondaryButton("Terms of Service", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/terms") })
            }

            Spacer(Modifier.height(TakeoutSpacing.xl))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SecondaryButton("Cancel", onClick = dismiss)
                PrimaryButton(
                    text = if (busy) "Waiting for browser…" else "Continue with Google",
                    enabled = !busy && userSync != null,
                    onClick = { signIn { it.googleAuthService.authenticateOnWebsite().await() } }
                )
            }
        }
    }
}
