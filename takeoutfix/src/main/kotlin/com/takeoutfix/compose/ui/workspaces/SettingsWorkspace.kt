package com.takeoutfix.compose.ui.workspaces

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import com.takeoutfix.compose.ui.components.WorkspaceHeading
import com.takeoutfix.compose.ui.components.ConfirmModal
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.takeoutfix.compose.ui.shell.displayScaleRange
import com.takeoutfix.network.SystemHardwareInfo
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
    val systemDark = isSystemInDarkTheme()
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(SettingsTab.Appearance) }
    var showSecurityDetails by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var confirmPreferencesReset by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 940.dp).fillMaxWidth().padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(if (appState.compactDensity) TakeoutSpacing.sm else TakeoutSpacing.lg)
    ) {
        WorkspaceHeading("Settings", "Appearance, performance, account, and updates.")
        SegmentedTabs(
            options = SettingsTab.entries.map { it.label },
            selectedIndex = activeTab.ordinal,
            onSelect = { activeTab = SettingsTab.entries[it] }
        )
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
        ) {
            when (activeTab) {
                SettingsTab.Appearance -> {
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
                                    Text("Text and control size", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                                    Text("Make text and buttons smaller or larger.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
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
                                    val snapped = (raw * 20f).roundToInt() / 20f
                                    appState.updateUiScale(snapped)
                                },
                                valueRange = displayScaleRange,
                                steps = 13,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        SettingsSwitchRow(
                            title = "Reduce motion",
                            subtitle = "Use less animation when moving around the app.",
                            checked = appState.reduceMotion,
                            onCheckedChange = { appState.updateReduceMotion(it) }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        SettingsSwitchRow(
                            title = "Compact layout",
                            subtitle = "Fit more on screen with less space between items.",
                            checked = appState.compactDensity,
                            onCheckedChange = { appState.updateCompactDensity(it) }
                        )
                    }
                    SecondaryButton("Reset preferences…", onClick = { confirmPreferencesReset = true })
                }

                SettingsTab.Performance -> {
                    var showDetails by remember { mutableStateOf(false) }
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        SettingsSwitchRow(
                            title = "Show performance in the status bar",
                            subtitle = "See processor and memory use at the bottom of the window.",
                            checked = appState.showDiagnostics,
                            onCheckedChange = { appState.updateShowDiagnostics(it) }
                        )
                    }
                    SurfaceCard(modifier = Modifier.fillMaxWidth(), padding = 0.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { showDetails = !showDetails }
                                .padding(horizontal = TakeoutSpacing.xl, vertical = TakeoutSpacing.lg),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("About this computer", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                                Text(if (showDetails) "Hide technical details" else "Show technical details",
                                    style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                            }
                            Icon(if (showDetails) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null, tint = colors.textSecondary)
                        }
                        if (showDetails) {
                            val hardware by produceState<Map<String, String>?>(null) {
                                value = withContext(Dispatchers.IO) {
                                    val adapters = SystemHardwareInfo.getGraphicsAdapters()
                                    val modules = SystemHardwareInfo.getMemoryModuleSummary()
                                    val memory = readSystemTelemetry()
                                    SystemHardwareInfo.awaitCpuDetails()
                                    val cores = SystemHardwareInfo.getPhysicalCores()
                                    val threads = SystemHardwareInfo.getLogicalProcessors()
                                    val topology = listOfNotNull(
                                        "$cores cores".takeIf { cores > 0 }, "$threads logical processors"
                                    ).joinToString(" · ")
                                    val ram = listOfNotNull(
                                        "%.1f GiB usable".format(memory.ramTotalGb).takeIf { memory.ramTotalGb > 0 },
                                        modules.takeIf { it.isNotBlank() }
                                    )
                                    mapOf(
                                        "CPU" to "${SystemHardwareInfo.getCpuName()}\n$topology",
                                        "GPU" to adapters.joinToString("\n").ifBlank { "Model unavailable" },
                                        "RAM" to ram.joinToString("\n").ifBlank { "Capacity unavailable" }
                                    )
                                }
                            }
                            for ((label, icon) in listOf("CPU" to Icons.Outlined.Memory, "GPU" to Icons.Outlined.DeveloperBoard, "RAM" to Icons.Outlined.Storage)) {
                                HorizontalDivider(Modifier.padding(start = 80.dp, end = TakeoutSpacing.xl), color = colors.border)
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = TakeoutSpacing.xl, vertical = TakeoutSpacing.lg),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
                                ) {
                                    Box(Modifier.size(40.dp).background(colors.accentSoft, RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center) {
                                        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(21.dp))
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(label, style = TakeoutTextStyles.secondaryMedium, color = colors.textSecondary)
                                        val lines = hardware?.get(label)?.lines() ?: listOf("Reading…")
                                        lines.forEachIndexed { index, line ->
                                            val primary = index == 0 || label == "GPU"
                                            Text(line, style = if (primary) TakeoutTextStyles.cardHeading else TakeoutTextStyles.secondary,
                                                color = if (primary) colors.textPrimary else colors.textSecondary)
                                        }
                                    }
                                }
                            }
                        }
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
                                    if (signedIn) "Your restores appear in your run history." else "Sign in to keep your run history separate from guest activity.",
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

                        SettingsSwitchRow(
                            title = "Include restores in the public count",
                            subtitle = "Send one anonymous signal after each successful restore on this device. No filenames or account details are sent.",
                            checked = appState.shareRestoreCounts,
                            onCheckedChange = appState::updateShareRestoreCounts
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.md))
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
                                "TakeoutFix saves sign-in information on this computer. Connect to the internet to sign in, verify restore access or check for updates. Your photos stay on this device during restoration.",
                                style = TakeoutTextStyles.secondary,
                                color = colors.textSecondary
                            )
                        }
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            SecondaryButton("Privacy Policy", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/privacy") })
                            SecondaryButton("Terms of Service", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/terms") })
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
                                    updateStatus ?: "See what’s new and check for a newer version.",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary
                                )
                            }
                            PrimaryButton(
                                text = "View updates",
                                onClick = { appState.otaDialogOpen = true }
                            )
                        }
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            SecondaryButton("Website", compact = true, onClick = { openExternalUrl(CANONICAL_WEBSITE) })
                            SecondaryButton("Support", compact = true, onClick = { openExternalUrl("$CANONICAL_WEBSITE/support") })
                            SecondaryButton("Send feedback", compact = true, onClick = { appState.feedbackDialogOpen = true })
                        }
                    }
                }
            }
        }
    }

    if (confirmPreferencesReset) {
        ConfirmModal(
            title = "Reset desktop preferences?",
            message = "Restore the default theme, text size, layout, motion, and status bar settings. Your account, files, and run history stay available.",
            confirmLabel = "Reset preferences",
            onConfirm = {
                appState.resetPreferences(systemDark)
                confirmPreferencesReset = false
            },
            onDismiss = { confirmPreferencesReset = false }
        )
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
        modifier = Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
            Text(title, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
            Text(subtitle, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        }
        Text(if (checked) "On" else "Off", style = TakeoutTextStyles.secondaryMedium, color = colors.textSecondary)
        Spacer(Modifier.width(TakeoutSpacing.sm))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedTrackColor = colors.accent,
                checkedThumbColor = colors.onAccent,
                uncheckedTrackColor = colors.elevated,
                uncheckedBorderColor = colors.textSecondary,
                uncheckedThumbColor = colors.textSecondary
            )
        )
    }
}
