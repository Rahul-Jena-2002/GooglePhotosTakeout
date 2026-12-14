package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.toComposeImageBitmap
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
import androidx.compose.material3.VerticalDivider
import com.takeoutfix.compose.ui.components.PartnerTipSection
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.compose.ui.shell.CANONICAL_WEBSITE
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.shared.history.OperationHistoryService
import com.takeoutfix.updates.DesktopSponsorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.ImageBitmap
import com.takeoutfix.shared.util.BrowserUtil
import javax.swing.JOptionPane

@Composable
fun OverviewWorkspace(
    appState: TakeoutAppState,
    statsService: SessionStatsService,
    historyService: OperationHistoryService,
    sponsorFeed: DesktopSponsorService.DesktopSponsorFeed = DesktopSponsorService.DesktopSponsorFeed.empty(),
    dismissedSponsorKey: String? = null,
    onDismissSponsor: (String) -> Unit = {},
    onNavigate: (WorkspaceRoute) -> Unit,
    onOpenOperation: (String) -> Unit
) {
    val colors = LocalTakeoutColors.current
    val historyResult by produceState<Result<List<OperationHistoryService.OperationRecord>>?>(null, historyService) {
        value = withContext(Dispatchers.IO) { runCatching { historyService.loadRecordsChecked() } }
    }
    val records = historyResult?.getOrNull().orEmpty()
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
            }
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                SecondaryButton(
                    text = "Website",
                    icon = Icons.Outlined.Language,
                    onClick = { openExternalUrl(CANONICAL_WEBSITE) }
                )
            }
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth(), padding = 0.dp) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showArtwork = maxWidth >= 540.dp
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        modifier = Modifier.weight(1f).padding(TakeoutSpacing.xl),
                        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                    ) {
                        Text("Restore your photos", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                        Text(
                            "Use the matching JSON files in your Google Takeout export to recover dates and locations.",
                            style = TakeoutTextStyles.body,
                            color = colors.textSecondary
                        )
                        PrimaryButton(
                            text = "Start a restore",
                            icon = Icons.Outlined.Add,
                            onClick = { onNavigate(WorkspaceRoute.Restore) }
                        )
                    }
                    if (showArtwork) {
                        val artwork = if (colors.isDark) "hero-graphic-dark.webp" else "hero-graphic-light.webp"
                        val bitmap by produceState<ImageBitmap?>(null, artwork) {
                            value = withContext(Dispatchers.IO) {
                                val stream = requireNotNull(WorkspaceRoute::class.java.getResourceAsStream("/illustrations/$artwork"))
                                stream.use { org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
                            }
                        }
                        Box(Modifier.size(204.dp)) {
                            bitmap?.let { image ->
                                Image(
                                    image, contentDescription = null, modifier = Modifier.fillMaxSize(),
                                    filterQuality = FilterQuality.High
                                )
                            }
                            Spacer(Modifier.fillMaxHeight().width(28.dp).background(
                                Brush.horizontalGradient(listOf(colors.card, colors.card.copy(alpha = 0f)))
                            ))
                        }
                    }
                }
            }
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth(), padding = TakeoutSpacing.lg) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val metrics = listOf(
                    "Media processed" to formatCount(totalFiles),
                    "Data processed" to formatBytes(totalBytes),
                    "Completed runs" to (if (historyResult == null) "Loading" else if (historyResult?.isFailure == true) "Unavailable" else completedCount.toString()),
                    "Needs attention" to (if (historyResult == null) "Loading" else if (historyResult?.isFailure == true) "Unavailable" else attentionCount.toString())
                )
                metrics.forEachIndexed { index, (label, value) ->
                    if (index > 0) VerticalDivider(Modifier.height(36.dp), color = colors.border)
                    Column(Modifier.weight(1f).padding(horizontal = TakeoutSpacing.md)) {
                        Text(value, style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                        Text(label, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                    }
                }
            }
        }

        if (appState.metadataEditorInstalled || appState.duplicatesInstalled || appState.compareInstalled) {
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                Text("Photo tools", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                ) {
                    if (appState.metadataEditorInstalled) {
                        QuickActionCard(
                            title = "Edit metadata",
                            subtitle = "Change tags, dates, and location details",
                            icon = Icons.Outlined.EditNote,
                            onClick = { onNavigate(WorkspaceRoute.MetadataEditor) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (appState.duplicatesInstalled) {
                        QuickActionCard(
                            title = "Find duplicates",
                            subtitle = "Find photos and videos with identical contents",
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
        }

        // Recent Operations
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Recent runs", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                if (records.isNotEmpty()) {
                    SecondaryButton(text = "View all", compact = true, onClick = { onNavigate(WorkspaceRoute.Operations) })
                }
            }

            if (historyResult == null) {
                RunHistoryLoading("Loading recent runs")
            } else if (historyResult?.isFailure == true) {
                Text("Could not read recent runs. Your files are still on your device.", style = TakeoutTextStyles.secondary, color = colors.error)
            } else if (records.isEmpty()) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("No runs yet.", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                    Spacer(Modifier.height(TakeoutSpacing.xs))
                    Text(
                        "Your restore history and results appear here.",
                        style = TakeoutTextStyles.body,
                        color = colors.textSecondary
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    records.take(5).forEach { op ->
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
                                RunStatusBadge(op.status())
                            }
                        }
                    }
                }
            }
        }

        PartnerTipSection(
            feed = sponsorFeed,
            dismissedKey = dismissedSponsorKey,
            onDismiss = onDismissSponsor,
            onOpenUrl = { openExternalUrl(it) }
        )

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
    if (!BrowserUtil.openBrowser(url)) {
        JOptionPane.showMessageDialog(null, "Check that a default web browser is installed and try again.",
            "Unable to open link", JOptionPane.WARNING_MESSAGE)
    }
}
