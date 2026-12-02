package com.takeoutfix.compose.ui.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.takeoutfix.auth.GuestQuotaStore
import com.takeoutfix.auth.UserController
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.workspaces.openExternalUrl

@Composable
fun NavigationSidebar(
    state: TakeoutAppState,
    userSync: UserSyncBridgeService?,
    onOpenCommandPalette: () -> Unit,
    onOpenSignIn: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    val width by animateDpAsState(
        targetValue = if (state.sidebarCollapsed) TakeoutDimens.sidebarCollapsed else TakeoutDimens.sidebarExpanded,
        animationSpec = tween(if (state.reduceMotion) 0 else 150)
    )

    Column(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .background(colors.sidebar)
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
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.accentSoft)
                            .border(1.dp, colors.accent.copy(alpha = 0.35f), RoundedCornerShape(6.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = colors.accent, modifier = Modifier.size(15.dp))
                    }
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
            groups.forEachIndexed { gIdx, groupName ->
                if (gIdx > 0) Spacer(Modifier.height(TakeoutSpacing.md))
                if (!state.sidebarCollapsed) {
                    Text(
                        groupName,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                WorkspaceRoute.entries.filter { it.group == groupName && state.isRouteAvailable(it) }.forEach { route ->
                    val selected = state.currentRoute == route
                    val itemShape = RoundedCornerShape(TakeoutDimens.buttonRadius)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .clip(itemShape)
                            .background(if (selected) colors.accentSoft else Color.Transparent)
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

        // Account & Optional Plan Card (hides all pricing/plan UI cleanly when pricingEnabled == false)
        @Suppress("UNUSED_VARIABLE") val rev = state.profileRevision
        val signedIn = userSync?.isSignedIn == true
        val profile = UserController.getCurrentUserProfile()
        val pricingOn = state.pricingEnabled
        val isFreeUnlimited = pricingOn && profile["isFreeUnlimited"] == true
        val planLabel = when {
            !state.isOnline -> "Offline"
            !pricingOn -> if (signedIn) (userSync?.currentEmail?.substringBefore("@") ?: "Signed in") else "Guest account"
            isFreeUnlimited -> "Unlimited Access"
            signedIn -> (userSync?.currentPlan ?: "Pro").replaceFirstChar { it.uppercase() }
            else -> "Free trial"
        }
        val quotaSubtext = when {
            !state.isOnline -> "Internet connection required"
            !pricingOn -> if (signedIn) (userSync?.currentEmail ?: "Synced") else "Sign in to install plugins"
            isFreeUnlimited -> "All tools unlocked"
            signedIn -> userSync?.currentEmail ?: "Signed in"
            else -> "${GuestQuotaStore.getRemainingFiles()} / ${GuestQuotaStore.MAX_GUEST_FILES} files left"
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
                    Text(planLabel, style = TakeoutTextStyles.secondaryMedium, color = if (state.isOnline) colors.textPrimary else colors.warning)
                    IconButton(onClick = { state.toggleTheme() }, modifier = Modifier.size(22.dp)) {
                        Icon(
                            if (state.darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            contentDescription = "Toggle theme",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Text(quotaSubtext, fontSize = 11.sp, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (pricingOn && !isFreeUnlimited && !signedIn) {
                    Spacer(Modifier.height(2.dp))
                    PrimaryButton(
                        text = "View plans",
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { openExternalUrl("$CANONICAL_WEBSITE/pricing") }
                    )
                }
                Text(
                    text = when {
                        signedIn -> "Manage account"
                        pricingOn -> "I already have an account"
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
