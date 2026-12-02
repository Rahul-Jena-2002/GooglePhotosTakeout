package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.shared.history.OperationHistoryService
import com.takeoutfix.shared.history.RunResultsParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import javax.imageio.ImageIO

@Composable
fun OperationsWorkspace(
    historyService: OperationHistoryService,
    initialSelectedId: String? = null,
    onResumeRun: (RunResultsParser.ResumableRun) -> Unit = {}
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()

    var records by remember { mutableStateOf(historyService.loadRecords()) }
    var resumableRuns by remember { mutableStateOf(RunResultsParser.listActiveResumableRuns()) }
    var expandedRunId by remember(initialSelectedId) { mutableStateOf(initialSelectedId) }
    var parsedResults by remember { mutableStateOf<RunResultsParser.ParsedRunResults?>(null) }
    var isLoadingResults by remember { mutableStateOf(false) }

    // 3-column explorer filter state
    var outcomeFilter by remember { mutableStateOf<RunResultsParser.Outcome?>(null) }
    var folderFilter by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var mediaTabIndex by remember { mutableStateOf(0) } // 0=All, 1=Images, 2=Videos
    var selectedFile by remember { mutableStateOf<RunResultsParser.RunFileEntry?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    val expandedRecord = remember(records, expandedRunId) {
        records.firstOrNull { it.id() == expandedRunId }
    }

    LaunchedEffect(expandedRecord?.id()) {
        val rec = expandedRecord
        selectedFile = null
        outcomeFilter = null
        folderFilter = null
        searchQuery = ""
        mediaTabIndex = 0
        if (rec == null || rec.restoreLogPath().isNullOrBlank()) {
            parsedResults = null
        } else {
            isLoadingResults = true
            parsedResults = withContext(Dispatchers.IO) {
                runCatching { RunResultsParser.parseLog(Path.of(rec.restoreLogPath())) }.getOrNull()
            }
            isLoadingResults = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Runs", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                Text(
                    "Resume an unfinished export or inspect file-level results of past restorations.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                SecondaryButton("Refresh", onClick = {
                    records = historyService.loadRecords()
                    resumableRuns = RunResultsParser.listActiveResumableRuns()
                })
                if (records.isNotEmpty()) {
                    SecondaryButton("Clear history", onClick = { confirmClear = true })
                }
            }
        }

        // Unfinished / Resumable section
        if (resumableRuns.isNotEmpty() && expandedRecord == null) {
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                Text("Unfinished (${resumableRuns.size})", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                resumableRuns.forEach { run ->
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
                                Text("Paused / Incomplete restoration", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                                Text(
                                    "${run.sourcePath()} -> ${run.outputPath()}",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                SecondaryButton("Dismiss", compact = true, onClick = {
                                    RunResultsParser.clearResumableRun(run.outputPath())
                                    resumableRuns = RunResultsParser.listActiveResumableRuns()
                                })
                                PrimaryButton("Resume", compact = true, icon = Icons.Outlined.PlayArrow, onClick = { onResumeRun(run) })
                            }
                        }
                    }
                }
            }
        }

        // If a run is expanded, render the Metadata Fixer-inspired 3-Column Results Explorer
        if (expandedRecord != null) {
            val statusColor = when (expandedRecord.status().uppercase()) {
                "SUCCESS" -> colors.success
                "NEEDS_REVIEW" -> colors.warning
                "FAILED" -> colors.error
                else -> colors.info
            }
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            Text(expandedRecord.operationType(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                            StatusBadge(expandedRecord.status(), statusColor)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${formatTimestamp(expandedRecord.completedAt())} · ${formatCount(expandedRecord.itemsProcessed())} files · ${formatBytes(expandedRecord.bytesProcessed())} · ${OperationHistoryService.formatDuration(expandedRecord.startedAt(), expandedRecord.completedAt())}",
                            style = TakeoutTextStyles.secondary,
                            color = colors.textSecondary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                        if (!expandedRecord.restoreLogPath().isNullOrBlank()) {
                            val logFile = File(expandedRecord.restoreLogPath())
                            if (logFile.exists()) {
                                SecondaryButton("Open log", compact = true, onClick = {
                                    runCatching { Desktop.getDesktop().open(logFile) }
                                })
                            }
                        }
                        SecondaryButton("Hide results", compact = true, onClick = { expandedRunId = null })
                    }
                }
            }

            val parsed = parsedResults
            if (isLoadingResults) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("Loading run file results...", style = TakeoutTextStyles.body, color = colors.textSecondary)
                }
            } else if (parsed == null || parsed.entries().isEmpty()) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("Detailed per-file log entries were not found for this run.", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                    Spacer(Modifier.height(TakeoutSpacing.xs))
                    Text(expandedRecord.summary().ifBlank { "No additional summary available." }, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
            } else {
                val filteredFiles = remember(parsed, outcomeFilter, folderFilter, searchQuery, mediaTabIndex) {
                    parsed.entries().filter { entry ->
                        val okOutcome = outcomeFilter == null || entry.outcome() == outcomeFilter
                        val okFolder = folderFilter == null || entry.sourceFolder() == folderFilter
                        val okMedia = when (mediaTabIndex) {
                            1 -> entry.mediaKind() == RunResultsParser.MediaKind.IMAGE
                            2 -> entry.mediaKind() == RunResultsParser.MediaKind.VIDEO
                            else -> true
                        }
                        val okQuery = searchQuery.isBlank() ||
                            entry.fileName().contains(searchQuery, ignoreCase = true) ||
                            entry.sourceRelative().contains(searchQuery, ignoreCase = true)
                        okOutcome && okFolder && okMedia && okQuery
                    }
                }

                // 3-Column Results Explorer
                SurfaceCard(modifier = Modifier.weight(1f).fillMaxWidth(), padding = 0.dp) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        // Column 1: Outcome & Source Folders
                        Column(
                            modifier = Modifier
                                .width(195.dp)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(TakeoutSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)
                        ) {
                            Text("OUTCOME", style = TakeoutTextStyles.secondaryMedium, color = colors.textSecondary)
                            OutcomeFilterRow("All", parsed.entries().size, outcomeFilter == null, colors.textPrimary) { outcomeFilter = null }
                            OutcomeFilterRow("Completed", parsed.completedCount(), outcomeFilter == RunResultsParser.Outcome.COMPLETED, colors.success) {
                                outcomeFilter = RunResultsParser.Outcome.COMPLETED
                            }
                            OutcomeFilterRow("No metadata", parsed.noMetadataCount(), outcomeFilter == RunResultsParser.Outcome.NO_METADATA, colors.warning) {
                                outcomeFilter = RunResultsParser.Outcome.NO_METADATA
                            }
                            OutcomeFilterRow("Errors", parsed.errorCount(), outcomeFilter == RunResultsParser.Outcome.ERROR, colors.error) {
                                outcomeFilter = RunResultsParser.Outcome.ERROR
                            }

                            Spacer(Modifier.height(TakeoutSpacing.md))
                            Text("SOURCE FOLDERS", style = TakeoutTextStyles.secondaryMedium, color = colors.textSecondary)
                            OutcomeFilterRow("All folders", parsed.entries().size, folderFilter == null, colors.textPrimary) { folderFilter = null }
                            parsed.folderCounts().entries.take(30).forEach { (folder, count) ->
                                OutcomeFilterRow(folder, count, folderFilter == folder, colors.textPrimary) { folderFilter = folder }
                            }
                        }

                        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(colors.border))

                        // Column 2: Search + Media tabs + File list
                        Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(TakeoutSpacing.md)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                            ) {
                                CompactTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = "Search by filename...",
                                    leadingIcon = Icons.Outlined.Search,
                                    modifier = Modifier.weight(1f)
                                )
                                SegmentedTabs(
                                    options = listOf("All", "Images", "Videos"),
                                    selectedIndex = mediaTabIndex,
                                    onSelect = { mediaTabIndex = it }
                                )
                            }
                            Spacer(Modifier.height(TakeoutSpacing.sm))
                            HorizontalDivider(color = colors.border)

                            if (filteredFiles.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("No files match these filters.", style = TakeoutTextStyles.body, color = colors.textSecondary)
                                }
                            } else {
                                LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    items(filteredFiles) { entry ->
                                        val isSelected = selectedFile == entry
                                        val rowColor = when (entry.outcome()) {
                                            RunResultsParser.Outcome.COMPLETED -> colors.success
                                            RunResultsParser.Outcome.NO_METADATA -> colors.warning
                                            RunResultsParser.Outcome.ERROR -> colors.error
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isSelected) colors.accentSoft else Color.Transparent)
                                                .clickable { selectedFile = entry }
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                                        ) {
                                            Icon(
                                                if (entry.mediaKind() == RunResultsParser.MediaKind.VIDEO) Icons.Outlined.Videocam else Icons.Outlined.Image,
                                                contentDescription = null,
                                                tint = rowColor,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(entry.fileName(), style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(entry.sourceFolder(), style = TakeoutTextStyles.secondary, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            if (entry.resolvedOutputFile() != null) {
                                                Text(
                                                    formatBytes(entry.resolvedOutputFile()!!.length()),
                                                    style = TakeoutTextStyles.secondary,
                                                    color = colors.textSecondary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(colors.border))

                        // Column 3: File Inspector & Thumbnail Preview
                        Column(
                            modifier = Modifier
                                .width(275.dp)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(TakeoutSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                        ) {
                            val active = selectedFile
                            if (active == null) {
                                Box(modifier = Modifier.fillMaxSize().padding(top = 48.dp), contentAlignment = Alignment.TopCenter) {
                                    Text("Select a file to see its details", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                                }
                            } else {
                                FilePreviewBox(active.resolvedOutputFile())
                                Text(active.fileName(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                                InspectorField("Outcome", active.outcome().name.replace('_', ' '))
                                InspectorField("Details", active.detail())
                                InspectorField("Source path", active.sourceRelative())
                                if (active.destRelative().isNotBlank()) {
                                    InspectorField("Restored path", active.destRelative())
                                }
                                val target = active.resolvedOutputFile()
                                if (target != null && target.exists()) {
                                    SecondaryButton(
                                        text = "Open file location",
                                        icon = Icons.Outlined.FolderOpen,
                                        onClick = { runCatching { Desktop.getDesktop().open(target.parentFile) } }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Compact Runs List
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                Text("Completed (${records.size})", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                if (records.isEmpty()) {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("No completed runs yet.", style = TakeoutTextStyles.body, color = colors.textSecondary)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                    ) {
                        items(records, key = { it.id() }) { op ->
                            val statusColor = when (op.status().uppercase()) {
                                "SUCCESS" -> colors.success
                                "NEEDS_REVIEW" -> colors.warning
                                "FAILED" -> colors.error
                                else -> colors.info
                            }
                            SurfaceCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { expandedRunId = op.id() }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                            Text(op.operationType(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                                            StatusBadge(op.status().replace('_', ' '), statusColor)
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            "${formatTimestamp(op.completedAt())} · ${formatCount(op.itemsProcessed())} files · ${formatBytes(op.bytesProcessed())} · ${OperationHistoryService.formatDuration(op.startedAt(), op.completedAt())}",
                                            style = TakeoutTextStyles.secondary,
                                            color = colors.textSecondary
                                        )
                                    }
                                    SecondaryButton("View results", compact = true, onClick = { expandedRunId = op.id() })
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmModal(
            title = "Clear run history?",
            message = "This removes recorded operation summaries from TakeoutFix. Your restored photos and log files on disk are not deleted.",
            confirmLabel = "Clear history",
            isDestructive = true,
            onConfirm = {
                confirmClear = false
                historyService.clearHistory()
                records = emptyList()
                expandedRunId = null
            },
            onDismiss = { confirmClear = false }
        )
    }
}

@Composable
private fun OutcomeFilterRow(
    label: String,
    count: Int,
    selected: Boolean,
    dotColor: Color,
    onClick: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) colors.accentSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            label,
            style = if (selected) TakeoutTextStyles.secondaryMedium else TakeoutTextStyles.secondary,
            color = if (selected) colors.textPrimary else dotColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 6.dp)
        )
        Text(count.toString(), style = TakeoutTextStyles.secondary, color = colors.textSecondary)
    }
}

@Composable
private fun InspectorField(label: String, value: String) {
    val colors = LocalTakeoutColors.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        Text(value, style = TakeoutTextStyles.body, color = colors.textPrimary)
    }
}

@Composable
private fun FilePreviewBox(file: File?) {
    val colors = LocalTakeoutColors.current
    var bitmap by remember(file) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(file) {
        bitmap = if (file != null && file.isFile) {
            withContext(Dispatchers.IO) { loadInspectorBitmap(file) }
        } else null
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.elevated)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center
    ) {
        val img = bitmap
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.InsertDriveFile, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(32.dp))
        }
    }
}

private fun loadInspectorBitmap(file: File): ImageBitmap? = runCatching {
    val src: BufferedImage = ImageIO.read(file) ?: return null
    val w = 240
    val h = (src.height.toDouble() / src.width.coerceAtLeast(1) * w).toInt().coerceIn(80, 200)
    val scaled = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    val g = scaled.createGraphics()
    g.drawImage(src, 0, 0, w, h, null)
    g.dispose()
    val out = ByteArrayOutputStream()
    ImageIO.write(scaled, "png", out)
    org.jetbrains.skia.Image.makeFromEncoded(out.toByteArray()).toComposeImageBitmap()
}.getOrNull()
