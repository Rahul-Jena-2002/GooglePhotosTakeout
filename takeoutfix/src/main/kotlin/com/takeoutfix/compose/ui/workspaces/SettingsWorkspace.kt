package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.SegmentedTabs
import com.takeoutfix.compose.ui.components.StatusBadge
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.compose.ui.shell.CANONICAL_WEBSITE
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.ThemeMode
import com.takeoutfix.compose.ui.shell.detectGpuBackend
import com.takeoutfix.compose.ui.shell.readSystemTelemetry
import com.takeoutfix.shared.util.AppVersion
import com.takeoutfix.updates.UpdateCheckerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class SettingsTab(val label: String) {
    Appearance("Appearance"),
    Performance("Performance"),
    Account("Account & Privacy"),
    Updates("Updates")
}

@Composable
fun SettingsWorkspace(
    appState: TakeoutAppState,
    userSync: UserSyncBridgeService?,
    updateChecker: UpdateCheckerService,
    onOpenSignIn: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(SettingsTab.Appearance) }
    var showSecurityDetails by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }

    Row(modifier = Modifier.fillMaxSize()) {
        // Secondary vertical settings sidebar
        Column(
            modifier = Modifier
                .width(210.dp)
                .fillMaxHeight()
                .background(colors.sidebar)
                .padding(TakeoutSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)
        ) {
            Text("Settings", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
            Spacer(Modifier.height(TakeoutSpacing.md))
            SettingsTab.entries.forEach { tab ->
                val selected = activeTab == tab
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) colors.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { activeTab = tab }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        tab.label,
                        style = if (selected) TakeoutTextStyles.bodyMedium else TakeoutTextStyles.body,
                        color = if (selected) colors.accent else colors.textSecondary
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(TakeoutDimens.pagePadding),
            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
        ) {
            Text(activeTab.label, style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)

            when (activeTab) {
                SettingsTab.Appearance -> {
                    val systemDark = isSystemInDarkTheme()
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = TakeoutSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
                                Text("Theme", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                                Text(
                                    "Choose Light, Dark, or match your system appearance.",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary
                                )
                            }
                            SegmentedTabs(
                                options = ThemeMode.entries.map { it.label },
                                selectedIndex = ThemeMode.entries.indexOf(appState.themeMode).coerceAtLeast(0),
                                onSelect = { idx -> appState.setThemeMode(ThemeMode.entries[idx], systemDark) }
                            )
                        }
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
                                    Text("Display scale", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                                    Text("Adjust UI and text size dynamically (80% – 150%).", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                    StatusBadge("${(appState.uiScale * 100).roundToInt()}%", colors.accent)
                                    if (kotlin.math.abs(appState.uiScale - 1.0f) >= 0.02f) {
                                        SecondaryButton("Reset", onClick = { appState.updateUiScale(1.0f) }, compact = true)
                                    }
                                }
                            }
                            Slider(
                                value = appState.uiScale,
                                onValueChange = { raw ->
                                    val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.8f, 1.5f)
                                    appState.updateUiScale(snapped)
                                },
                                valueRange = 0.8f..1.5f,
                                steps = 13,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        SettingsSwitchRow(
                            title = "Reduce motion",
                            subtitle = "Disable sidebar and theme transition animations.",
                            checked = appState.reduceMotion,
                            onCheckedChange = { appState.updateReduceMotion(it) }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        SettingsSwitchRow(
                            title = "Compact density",
                            subtitle = "Tighten spacing in dense tables and lists.",
                            checked = appState.compactDensity,
                            onCheckedChange = { appState.updateCompactDensity(it) }
                        )
                    }
                }

                SettingsTab.Performance -> {
                    val sys = remember { readSystemTelemetry() }
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        SettingsSwitchRow(
                            title = "Show diagnostics in status bar",
                            subtitle = "Display live CPU, App Memory, System RAM, and GPU renderer in the status bar.",
                            checked = appState.showDiagnostics,
                            onCheckedChange = { appState.updateShowDiagnostics(it) }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        Text("Hardware & Renderer", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                        Spacer(Modifier.height(TakeoutSpacing.xs))
                        Text(
                            "Graphics: ${detectGpuBackend()} · CPU cores: ${Runtime.getRuntime().availableProcessors()} · System RAM: ${String.format("%.1f GB", sys.ramTotalGb)}",
                            style = TakeoutTextStyles.secondary,
                            color = colors.textSecondary
                        )
                    }
                }

                SettingsTab.Account -> {
                    val signedIn = userSync?.isSignedIn == true
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    if (signedIn) (userSync?.currentEmail ?: "Signed in") else "Guest account",
                                    style = TakeoutTextStyles.cardHeading,
                                    color = colors.textPrimary
                                )
                                Text(
                                    if (signedIn) "Account connected for entitlement sync." else "Sign in to sync entitlements and higher limits.",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary
                                )
                            }
                            if (signedIn) {
                                SecondaryButton("Sign out", onClick = { userSync?.signOut() })
                            } else {
                                PrimaryButton("Sign in", onClick = onOpenSignIn)
                            }
                        }

                        Spacer(Modifier.height(TakeoutSpacing.md))
                        HorizontalDivider(color = colors.border)
                        Spacer(Modifier.height(TakeoutSpacing.md))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Your media stays on your device during local operations.", style = TakeoutTextStyles.body, color = colors.textPrimary)
                            SecondaryButton(
                                text = if (showSecurityDetails) "Hide details" else "Security details",
                                compact = true,
                                onClick = { showSecurityDetails = !showSecurityDetails }
                            )
                        }
                        if (showSecurityDetails) {
                            Spacer(Modifier.height(TakeoutSpacing.sm))
                            Text(
                                "Credentials are stored in your OS Credential Manager / Keychain via Java Keyring. All authentication and update checks run over TLS 1.2+.",
                                style = TakeoutTextStyles.secondary,
                                color = colors.textSecondary
                            )
                        }
                    }
                }

                SettingsTab.Updates -> {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                    Text("TakeoutFix", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                                    StatusBadge("v${AppVersion.getVersion()}", colors.accent)
                                }
                                Spacer(Modifier.height(TakeoutSpacing.xs))
                                Text(
                                    updateStatus ?: "Check for signed releases and OTA updates.",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary
                                )
                            }
                            PrimaryButton(
                                text = "Updates & Changelog",
                                onClick = { appState.otaDialogOpen = true }
                            )
                        }
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            SecondaryButton("Website", compact = true, onClick = { openExternalUrl(CANONICAL_WEBSITE) })
                            if (appState.pricingEnabled) {
                                SecondaryButton("Plans & Pricing", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/pricing") })
                            }
                            SecondaryButton("Support", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/support") })
                            SecondaryButton("Send feedback", compact = true, onClick = { appState.feedbackDialogOpen = true })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = LocalTakeoutColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
            Text(title, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
            Text(subtitle, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
