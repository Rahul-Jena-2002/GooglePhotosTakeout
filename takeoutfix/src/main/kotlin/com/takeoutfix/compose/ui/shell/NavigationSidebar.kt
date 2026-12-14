package com.takeoutfix.compose.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuOpen
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.takeoutfix.auth.UserController
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.workspaces.openExternalUrl

internal val takeoutLogo by lazy {
    val stream = requireNotNull(TakeoutAppState::class.java.getResourceAsStream("/icons/icon.png"))
    BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(stream.use { it.readBytes() }).toComposeImageBitmap())
}

@Composable
fun NavigationSidebar(
    state: TakeoutAppState,
    userSync: UserSyncBridgeService?,
    onOpenCommandPalette: () -> Unit,
    onOpenSignIn: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    val width = if (state.sidebarCollapsed) TakeoutDimens.sidebarCollapsed else TakeoutDimens.sidebarExpanded

    Column(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .padding(vertical = TakeoutSpacing.md, horizontal = TakeoutSpacing.sm)
    ) {
        // Minimalist Brand Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TakeoutSpacing.xs, vertical = TakeoutSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (state.sidebarCollapsed) Arrangement.Center else Arrangement.SpaceBetween
        ) {
            if (!state.sidebarCollapsed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(takeoutLogo, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(TakeoutSpacing.sm))
                    Column {
                        Text("TakeoutFix", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Text("for Google Photos", fontSize = 10.sp, color = colors.textSecondary)
                    }
                }
            }
            IconButton(
                onClick = { state.sidebarCollapsed = !state.sidebarCollapsed },
                modifier = Modifier.size(26.dp)
            ) {
                Icon(
                    if (state.sidebarCollapsed) Icons.Outlined.ChevronRight else Icons.AutoMirrored.Outlined.MenuOpen,
                    contentDescription = "Toggle sidebar",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(Modifier.height(TakeoutSpacing.md))

        // Search tools (Ctrl+K)
        val searchShape = RoundedCornerShape(TakeoutDimens.buttonRadius)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(searchShape)
                .background(colors.card)
                .border(1.dp, colors.border, searchShape)
                .clickable(onClick = onOpenCommandPalette)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (state.sidebarCollapsed) Arrangement.Center else Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Search, contentDescription = "Search tools", tint = colors.textSecondary, modifier = Modifier.size(15.dp))
                if (!state.sidebarCollapsed) {
                    Spacer(Modifier.width(TakeoutSpacing.sm))
                    Text("Search tools", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
            }
            if (!state.sidebarCollapsed) {
                Text("Ctrl+K", fontSize = 10.sp, color = colors.textSecondary)
            }
        }

        Spacer(Modifier.height(TakeoutSpacing.lg))

        // Navigation groups
        val groups = listOf("WORKSPACE", "MANAGEMENT")
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            groups.forEach { groupName ->
                WorkspaceRoute.entries.filter { it.group == groupName && state.isRouteAvailable(it) }.forEach { route ->
                    val selected = state.currentRoute == route
                    val highlight by animateColorAsState(
                        if (selected) colors.accentSoft else colors.accentSoft.copy(alpha = 0f),
                        animationSpec = tween(if (state.reduceMotion) 0 else 120)
                    )
                    val itemShape = RoundedCornerShape(TakeoutDimens.buttonRadius)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (state.compactDensity) 30.dp else 38.dp)
                            .clip(itemShape)
                            .drawBehind { drawRect(highlight) }
                            .clickable { state.currentRoute = route }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (state.sidebarCollapsed) Arrangement.Center else Arrangement.Start
                    ) {
                        Icon(
                            route.icon,
                            contentDescription = route.label,
                            tint = if (selected) colors.accent else colors.textSecondary,
                            modifier = Modifier.size(TakeoutDimens.iconMd)
                        )
                        if (!state.sidebarCollapsed) {
                            Spacer(Modifier.width(10.dp))
                            Text(
                                route.label,
                                style = if (selected) TakeoutTextStyles.bodyMedium else TakeoutTextStyles.body,
                                color = if (selected) colors.textPrimary else colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Account card
        @Suppress("UNUSED_VARIABLE") val rev = state.profileRevision
        val signedIn = userSync?.isSignedIn == true
        val planLabel = when {
            !state.restoreSettingsAvailable -> if (signedIn) "Signed in" else "Guest account"
            signedIn -> userSync?.currentEmail?.substringBefore("@") ?: "Signed in"
            else -> "Guest account"
        }
        val accountSubtext = when {
            !state.restoreSettingsAvailable -> "Restore settings unavailable"
            signedIn -> userSync?.currentEmail ?: "Signed in"
            else -> "Sign in to sync activity"
        }

        if (!state.sidebarCollapsed) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(TakeoutDimens.cardRadius))
                    .background(colors.card)
                    .border(1.dp, colors.border, RoundedCornerShape(TakeoutDimens.cardRadius))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(planLabel, style = TakeoutTextStyles.secondaryMedium, color = colors.textPrimary)
                    IconButton(onClick = { state.toggleTheme() }, modifier = Modifier.size(22.dp)) {
                        Icon(
                            if (state.darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            contentDescription = "Toggle theme",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Text(accountSubtext, fontSize = 11.sp, color = if (state.restoreSettingsAvailable) colors.textSecondary else colors.warning, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = when {
                        signedIn -> "Manage account"
                        else -> "Sign in"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.accent,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .clickable(onClick = onOpenSignIn)
                        .padding(top = 2.dp)
                )
            }
            Spacer(Modifier.height(TakeoutSpacing.xs))
            Text(
                "Not affiliated with Google",
                fontSize = 10.sp,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        } else {
            HorizontalDivider(color = colors.border)
            Spacer(Modifier.height(TakeoutSpacing.xs))
            IconButton(onClick = onOpenSignIn, modifier = Modifier.align(Alignment.CenterHorizontally).size(32.dp)) {
                Icon(
                    if (signedIn) Icons.Outlined.VerifiedUser else Icons.Outlined.AccountCircle,
                    contentDescription = "Account",
                    tint = if (signedIn) colors.success else colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
