package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.MetricCard
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.StatusBadge
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.compose.ui.shell.CANONICAL_WEBSITE
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.shared.history.OperationHistoryService
import java.awt.Desktop
import java.net.URI

@Composable
fun OverviewWorkspace(
    appState: TakeoutAppState,
    statsService: SessionStatsService,
    historyService: OperationHistoryService,
    onNavigate: (WorkspaceRoute) -> Unit,
    onOpenOperation: (String) -> Unit
) {
    val colors = LocalTakeoutColors.current
    val records = remember { historyService.loadRecords() }
    val totalFiles = remember { statsService.totalFiles }
    val totalBytes = remember { statsService.totalBytes }
    val completedCount = remember(records) { records.count { it.status().equals("SUCCESS", ignoreCase = true) } }
    val attentionCount = remember(records) {
        records.count {
            it.status().equals("NEEDS_REVIEW", ignoreCase = true) || it.status().equals("FAILED", ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xl)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Overview", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                Spacer(Modifier.height(TakeoutSpacing.xs))
                Text("Your photo restoration workspace", style = TakeoutTextStyles.body, color = colors.textSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                SecondaryButton(
                    text = "Website",
                    icon = Icons.Outlined.Language,
                    onClick = { openExternalUrl(CANONICAL_WEBSITE) }
                )
                if (appState.pricingEnabled) {
                    SecondaryButton(
                        text = "Plans",
                        icon = Icons.Outlined.WorkspacePremium,
                        onClick = { openExternalUrl("$CANONICAL_WEBSITE/pricing") }
                    )
                }
                PrimaryButton(
                    text = "+ New restoration",
                    onClick = { onNavigate(WorkspaceRoute.Restore) }
                )
            }
        }

        // KPI Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
        ) {
            MetricCard("Media processed", formatCount(totalFiles), Modifier.weight(1f))
            MetricCard("Data processed", formatBytes(totalBytes), Modifier.weight(1f))
            MetricCard("Completed operations", completedCount.toString(), Modifier.weight(1f), accentColor = colors.success)
            MetricCard(
                "Needs attention",
                attentionCount.toString(),
                Modifier.weight(1f),
                accentColor = if (attentionCount > 0) colors.warning else colors.textPrimary
            )
        }

        // Quick Actions
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
            Text("Quick actions", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
            ) {
                QuickActionCard(
                    title = "Restore metadata",
                    subtitle = "Recover photo dates, GPS, and details",
                    icon = Icons.Outlined.AutoFixHigh,
                    onClick = { onNavigate(WorkspaceRoute.Restore) },
                    modifier = Modifier.weight(1f)
                )
                if (appState.metadataEditorInstalled) {
                    QuickActionCard(
                        title = "Edit metadata",
                        subtitle = "Batch edit tags, shifts & GPS privacy",
                        icon = Icons.Outlined.EditNote,
                        onClick = { onNavigate(WorkspaceRoute.MetadataEditor) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (appState.duplicatesInstalled) {
                    QuickActionCard(
                        title = "Find duplicates",
                        subtitle = "Identify exact copies safely",
                        icon = Icons.Outlined.ContentCopy,
                        onClick = { onNavigate(WorkspaceRoute.Duplicates) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (appState.compareInstalled) {
                    QuickActionCard(
                        title = "Compare folders",
                        subtitle = "Verify your backups",
                        icon = Icons.AutoMirrored.Outlined.CompareArrows,
                        onClick = { onNavigate(WorkspaceRoute.Compare) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Recent Operations
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Recent operations", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                if (records.isNotEmpty()) {
                    SecondaryButton(text = "View all", compact = true, onClick = { onNavigate(WorkspaceRoute.Operations) })
                }
            }

            if (records.isEmpty()) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("No operations recorded yet.", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                    Spacer(Modifier.height(TakeoutSpacing.xs))
                    Text(
                        "Start a metadata restoration to see throughput, verification results, and history here.",
                        style = TakeoutTextStyles.body,
                        color = colors.textSecondary
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    records.take(5).forEach { op ->
                        val statusColor = when (op.status().uppercase()) {
                            "SUCCESS" -> colors.success
                            "NEEDS_REVIEW" -> colors.warning
                            "FAILED" -> colors.error
                            else -> colors.info
                        }
                        val statusLabel = when (op.status().uppercase()) {
                            "SUCCESS" -> "Completed"
                            "NEEDS_REVIEW" -> "Needs review"
                            "FAILED" -> "Failed"
                            else -> op.status()
                        }
                        SurfaceCard(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { onOpenOperation(op.id()) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(op.operationType(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        "${formatCount(op.itemsProcessed())} items · ${formatBytes(op.bytesProcessed())} · ${formatTimestamp(op.completedAt())} · ${OperationHistoryService.formatDuration(op.startedAt(), op.completedAt())}",
                                        style = TakeoutTextStyles.secondary,
                                        color = colors.textSecondary
                                    )
                                }
                                StatusBadge(statusLabel, statusColor)
                            }
                        }
                    }
                }
            }
        }

        // Privacy statement
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
        ) {
            Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = colors.success, modifier = Modifier.size(16.dp))
            Text(
                "Your media stays on your device during local operations.",
                style = TakeoutTextStyles.secondary,
                color = colors.textSecondary
            )
        }
    }
}

@Composable
private fun QuickActionCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    SurfaceCard(modifier = modifier, onClick = onClick) {
        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(TakeoutSpacing.md))
        Text(title, style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
        Spacer(Modifier.height(TakeoutSpacing.xs))
        Text(subtitle, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
    }
}

internal fun openExternalUrl(url: String) {
    runCatching {
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(URI(url))
        }
    }
}
