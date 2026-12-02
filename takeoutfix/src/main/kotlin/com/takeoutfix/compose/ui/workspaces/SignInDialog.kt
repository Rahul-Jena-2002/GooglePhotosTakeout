package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.ui.shell.CANONICAL_WEBSITE
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.CompactTextField
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.SurfaceCard

@Composable
fun SignInDialog(
    userSync: UserSyncBridgeService?,
    onDismiss: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        SurfaceCard(modifier = Modifier.width(420.dp), padding = TakeoutSpacing.xl) {
            Text("Sign in to TakeoutFix", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
            Spacer(Modifier.height(TakeoutSpacing.xs))
            Text(
                "Connect your account to sync entitlements across devices.",
                style = TakeoutTextStyles.secondary,
                color = colors.textSecondary
            )
            Spacer(Modifier.height(TakeoutSpacing.lg))

            CompactTextField(
                value = email,
                onValueChange = { email = it; error = null },
                placeholder = "Email address",
                leadingIcon = Icons.Outlined.Email,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(TakeoutSpacing.sm))
            CompactTextField(
                value = password,
                onValueChange = { password = it; error = null },
                placeholder = "Password",
                leadingIcon = Icons.Outlined.Key,
                modifier = Modifier.fillMaxWidth()
            )

            error?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }

            Spacer(Modifier.height(TakeoutSpacing.xl))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SecondaryButton("Web sign in", onClick = { openExternalUrl("$CANONICAL_WEBSITE/login") })
                Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    SecondaryButton("Cancel", onClick = onDismiss)
                    PrimaryButton(
                        text = if (busy) "Signing in..." else "Sign in",
                        enabled = !busy && email.isNotBlank() && password.isNotBlank() && userSync != null,
                        onClick = {
                            busy = true
                            error = null
                            userSync?.signInWithEmail(
                                email.trim(),
                                password,
                                null,
                                { _ ->
                                    busy = false
                                    onDismiss()
                                },
                                { msg ->
                                    busy = false
                                    error = msg ?: "Sign-in failed."
                                }
                            )
                        }
                    )
                }
            }
        }
    }
}
