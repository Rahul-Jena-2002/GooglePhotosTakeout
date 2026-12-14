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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import javax.imageio.ImageIO

private val restoreLogName = Regex("""restoration_log(?:-[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})?\.log""")

internal fun restoreReportPath(value: String): Path? {
    val path = try {
        Path.of(value)
    } catch (_: java.nio.file.InvalidPathException) {
        return null
    }
    return path.takeIf {
        it.isAbsolute && it == it.normalize() && it.fileName?.toString()?.matches(restoreLogName) == true &&
            Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS)
    }
}

@Composable
fun OperationsWorkspace(
    historyService: OperationHistoryService,
    initialSelectedId: String? = null,
    onResumeRun: (RunResultsParser.ResumableRun) -> Unit = {}
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()

    var refresh by remember(historyService) { mutableIntStateOf(0) }
    var records by remember(historyService, refresh) { mutableStateOf(emptyList<OperationHistoryService.OperationRecord>()) }
    var loaded by remember(historyService, refresh) { mutableStateOf(false) }
    var historyLoadFailed by remember(historyService, refresh) { mutableStateOf(false) }
    val resumeIndex = historyService.historyFile.toPath().resolveSibling("resumable_runs.json")
    var resumableRuns by remember(resumeIndex, refresh) { mutableStateOf(emptyList<RunResultsParser.ResumableRun>()) }
    LaunchedEffect(historyService, refresh) {
        val (history, unfinished) = withContext(Dispatchers.IO) {
            runCatching { historyService.loadRecordsChecked() } to RunResultsParser.listActiveResumableRuns(resumeIndex)
        }
        historyLoadFailed = history.isFailure
        records = history.getOrDefault(emptyList())
        resumableRuns = unfinished
        loaded = true
    }
    var expandedRunId by remember(historyService, initialSelectedId) { mutableStateOf(initialSelectedId) }

    // 3-column explorer filter state
    var outcomeFilter by remember { mutableStateOf<RunResultsParser.Outcome?>(null) }
    var folderFilter by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var mediaTabIndex by remember { mutableStateOf(0) } // 0=All, 1=Images, 2=Videos
    var selectedFile by remember { mutableStateOf<RunResultsParser.RunFileEntry?>(null) }
    var confirmClear by remember(historyService) { mutableStateOf(false) }
    var clearingHistory by remember(historyService) { mutableStateOf(false) }
    var clearHistoryError by remember(historyService) { mutableStateOf(false) }

    val expandedRecord = remember(records, expandedRunId) {
        records.firstOrNull { it.id() == expandedRunId }
    }
    val reportPath = expandedRecord?.restoreLogPath()?.takeIf { it.isNotBlank() }
    var parsedResults by remember(historyService, expandedRecord?.id(), reportPath, refresh) {
        mutableStateOf<RunResultsParser.ParsedRunResults?>(null)
    }
    var isLoadingResults by remember(historyService, expandedRecord?.id(), reportPath, refresh) {
        mutableStateOf(reportPath != null)
    }

    var openError by remember(historyService, expandedRecord?.id(), reportPath, refresh) {
        mutableStateOf<String?>(null)
    }
    fun openLocation(message: String, resolve: () -> File?) {
        openError = null
        scope.launch {
            val opened = withContext(Dispatchers.IO) {
                try {
                    val target = resolve() ?: return@withContext false
                    Desktop.getDesktop().open(target)
                    true
                } catch (_: java.io.IOException) {
                    false
                } catch (_: UnsupportedOperationException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
            if (!opened) openError = message
        }
    }

    LaunchedEffect(historyService, expandedRecord?.id(), reportPath, refresh) {
        selectedFile = null
        outcomeFilter = null
        folderFilter = null
        searchQuery = ""
        mediaTabIndex = 0
        if (reportPath != null) {
            parsedResults = withContext(Dispatchers.IO) {
                restoreReportPath(reportPath)?.let { path ->
                    runCatching { RunResultsParser.parseLog(path) }.getOrNull()
                }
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
            WorkspaceHeading("Runs", "Resume a restore or browse its results.",
                modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md))
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                SecondaryButton("Refresh", enabled = loaded && !clearingHistory, icon = Icons.Outlined.Refresh, onClick = {
                    refresh++
                })
                if (records.isNotEmpty()) {
                    SecondaryButton("Clear history", enabled = !clearingHistory, onClick = { confirmClear = true })
                }
            }
        }

        if (clearHistoryError) {
            Text("Could not clear run history. Check that TakeoutFix can write to its local data folder and try again.",
                style = TakeoutTextStyles.secondary, color = colors.error)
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
                                Text("Unfinished restore", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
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
                                    RunResultsParser.clearResumableRun(resumeIndex, run.outputPath())
                                    refresh++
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
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            Text(expandedRecord.operationType(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                            RunStatusBadge(expandedRecord.status())
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${formatTimestamp(expandedRecord.completedAt())} · ${formatCount(expandedRecord.itemsProcessed())} files · ${formatBytes(expandedRecord.bytesProcessed())} · ${OperationHistoryService.formatDuration(expandedRecord.startedAt(), expandedRecord.completedAt())}",
                            style = TakeoutTextStyles.secondary,
                            color = colors.textSecondary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                        if (reportPath != null && parsedResults != null) {
                            SecondaryButton("Open log", compact = true, onClick = {
                                openLocation("Couldn’t open the log. Check the output folder and select Refresh.") {
                                    restoreReportPath(reportPath)?.toFile()
                                }
                            })
                        }
                        SecondaryButton("Hide results", compact = true, onClick = { expandedRunId = null })
                    }
                }
            }

            openError?.let { Text(it, style = TakeoutTextStyles.body, color = colors.error) }
            val parsed = parsedResults
            if (isLoadingResults) {
                RunHistoryLoading("Loading results")
            } else if (parsed == null || parsed.entries().isEmpty()) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("File details are unavailable for this run.", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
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
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val inspectorWidth = (maxWidth * 0.30f).coerceIn(300.dp, 410.dp)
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
                                Text("Result", style = TakeoutTextStyles.secondaryMedium, color = colors.textSecondary)
                                OutcomeFilterRow("All", parsed.entries().size, outcomeFilter == null, colors.textPrimary) { outcomeFilter = null }
                                OutcomeFilterRow("Completed", parsed.completedCount(), outcomeFilter == RunResultsParser.Outcome.COMPLETED, colors.success) {
                                    outcomeFilter = RunResultsParser.Outcome.COMPLETED
                                }
                                if (parsed.reviewCount() > 0) {
                                    OutcomeFilterRow("Needs review", parsed.reviewCount(), outcomeFilter == RunResultsParser.Outcome.NEEDS_REVIEW, colors.warning) {
                                        outcomeFilter = RunResultsParser.Outcome.NEEDS_REVIEW
                                    }
                                }
                                OutcomeFilterRow("No metadata", parsed.noMetadataCount(), outcomeFilter == RunResultsParser.Outcome.NO_METADATA, colors.warning) {
                                    outcomeFilter = RunResultsParser.Outcome.NO_METADATA
                                }
                                OutcomeFilterRow("Errors", parsed.errorCount(), outcomeFilter == RunResultsParser.Outcome.ERROR, colors.error) {
                                    outcomeFilter = RunResultsParser.Outcome.ERROR
                                }

                                Spacer(Modifier.height(TakeoutSpacing.md))
                                Text("Source folders", style = TakeoutTextStyles.secondaryMedium, color = colors.textSecondary)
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
                                        placeholder = "Search by file name",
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
                                                RunResultsParser.Outcome.NEEDS_REVIEW, RunResultsParser.Outcome.NO_METADATA -> colors.warning
                                                RunResultsParser.Outcome.ERROR -> colors.error
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(if (isSelected) colors.accentSoft else Color.Transparent)
                                                    .clickable { selectedFile = entry }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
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
                                                    if (folderFilter == null) Text(entry.sourceFolder(), style = TakeoutTextStyles.secondary, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

                            val inspectorScroll = rememberScrollState()
                            LaunchedEffect(selectedFile) { inspectorScroll.scrollTo(0) }
                            Column(
                                modifier = Modifier
                                    .width(inspectorWidth)
                                    .fillMaxHeight()
                                    .verticalScroll(inspectorScroll)
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                val active = selectedFile
                                if (active == null) {
                                    Box(modifier = Modifier.fillMaxSize().padding(top = 48.dp), contentAlignment = Alignment.TopCenter) {
                                        Text("Select a file to see its details", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                                    }
                                } else {
                                    key(active) { RunFileInspector(active) }
                                    FilePaths(active)
                                    val target = active.resolvedOutputFile()
                                    if (target != null && target.exists()) {
                                        SecondaryButton(
                                            text = "Open file location",
                                            icon = Icons.Outlined.FolderOpen,
                                            onClick = {
                                                openLocation("Couldn’t open the folder. Check that it’s still available.") {
                                                    target.parentFile?.takeIf { it.isDirectory }
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Compact Runs List
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                if (records.isNotEmpty()) Text("Run history (${records.size})", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                if (!loaded) {
                    RunHistoryLoading("Loading runs")
                } else if (historyLoadFailed) {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("Could not read run history. Your files are still on your device. Try Refresh, or contact support if the problem continues.",
                            style = TakeoutTextStyles.body, color = colors.error)
                    }
                } else if (records.isEmpty()) {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = TakeoutSpacing.xl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                        ) {
                            Box(
                                Modifier.size(60.dp).background(colors.accentSoft, androidx.compose.foundation.shape.CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.History, contentDescription = null, tint = colors.accent, modifier = Modifier.size(30.dp))
                            }
                            Text("No completed runs yet.", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                            Text("Finish a restore to see its files and results here.", style = TakeoutTextStyles.body, color = colors.textSecondary)
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                    ) {
                        items(records, key = { it.id() }) { op ->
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
                                            RunStatusBadge(op.status())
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
            message = "This removes saved run summaries. Activity totals and preferences are not reset. A restore in progress may add a new run. Your photos and log files are not deleted.",
            confirmLabel = "Clear history",
            isDestructive = true,
            onConfirm = {
                confirmClear = false
                clearingHistory = true
                clearHistoryError = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { historyService.clearHistory() }
                        expandedRunId = null
                        refresh++
                    } catch (_: java.io.IOException) {
                        clearHistoryError = true
                    } catch (_: SecurityException) {
                        clearHistoryError = true
                    } finally {
                        clearingHistory = false
                    }
                }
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
private fun FilePaths(entry: RunResultsParser.RunFileEntry) {
    var showPaths by remember(entry) { mutableStateOf(false) }
    SecondaryButton(if (showPaths) "Hide paths" else "Show paths", compact = true, onClick = { showPaths = !showPaths })
    if (showPaths) {
        InspectorField("Source path", entry.sourceRelative())
        if (entry.destRelative().isNotBlank()) InspectorField("Restored path", entry.destRelative())
    }
}

@Composable
private fun RunFileInspector(entry: RunResultsParser.RunFileEntry) {
    val colors = LocalTakeoutColors.current
    val file = entry.resolvedOutputFile()
    if (entry.mediaKind() != RunResultsParser.MediaKind.OTHER) {
        FilePreviewBox(file, entry.mediaKind() == RunResultsParser.MediaKind.VIDEO)
    }
    Text(entry.fileName(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (entry.outcome()) {
            RunResultsParser.Outcome.COMPLETED -> StatusBadge("Completed", colors.success)
            RunResultsParser.Outcome.NEEDS_REVIEW -> StatusBadge("Needs review", colors.warning)
            RunResultsParser.Outcome.NO_METADATA -> StatusBadge("No metadata", colors.warning)
            RunResultsParser.Outcome.ERROR -> StatusBadge("Error", colors.error)
        }
        Text(entry.mediaKind().name.lowercase().replaceFirstChar { it.uppercase() },
            style = TakeoutTextStyles.secondary, color = colors.textSecondary)
    }
    Text(entry.detail(), style = TakeoutTextStyles.body, color = colors.textSecondary)
    if (file == null) return
    HorizontalDivider(color = colors.border)
    Text("File details", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
    val tags by produceState<Map<String, String>?>(null, file) {
        kotlinx.coroutines.delay(120)
        value = kotlinx.coroutines.runInterruptible(Dispatchers.IO) { readInspectorTags(file) }
    }
    val loaded = tags
    if (loaded.isNullOrEmpty()) {
        Text(if (loaded == null) "Reading file details…" else "Couldn’t read metadata from this copy.",
            style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        return
    }
    val summary = remember(loaded) { inspectorSummary(loaded) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        InspectorRow("File size", formatBytes(file.length()))
        summary.forEach { (name, value) ->
            val uncertain = entry.outcome() == RunResultsParser.Outcome.NEEDS_REVIEW && name == "Date taken"
            InspectorRow(if (uncertain) "Date to verify" else name, value)
        }
    }
    var expanded by remember { mutableStateOf(false) }
    SecondaryButton(if (expanded) "Hide metadata" else "All metadata (" + loaded.size + ")",
        compact = true, onClick = { expanded = !expanded })
    if (expanded) {
        androidx.compose.foundation.text.selection.SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                loaded.forEach { (name, value) -> InspectorField(name, value) }
            }
        }
    }
    HorizontalDivider(color = colors.border)
}

@Composable
private fun InspectorRow(label: String, value: String) {
    val colors = LocalTakeoutColors.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(0.38f), style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        Text(value, Modifier.weight(0.62f), style = TakeoutTextStyles.body, color = colors.textPrimary)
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
private fun FilePreviewBox(file: File?, video: Boolean) {
    val colors = LocalTakeoutColors.current
    var bitmap by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(file) { mutableStateOf(true) }
    LaunchedEffect(file) {
        kotlinx.coroutines.delay(120)
        bitmap = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            if (file == null || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) null
            else if (video) loadVideoThumbnail(file) else loadInspectorBitmap(file)
        }
        loading = false
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (!loading && bitmap == null) 72.dp else 150.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.elevated)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center
    ) {
        val img = bitmap
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(if (video) Icons.Outlined.Videocam else Icons.Outlined.Image,
                    contentDescription = null, tint = colors.textSecondary)
                Text(if (loading) "Loading preview…" else "Preview unavailable",
                    style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            }
        }
    }
}

// Decode one local frame in memory. Never open playlists or network sources.
internal fun loadVideoThumbnail(file: File): ImageBitmap? {
    return try {
        val process = ProcessBuilder(
            "ffmpeg", "-nostdin", "-v", "error", "-protocol_whitelist", "file",
            "-format_whitelist", "mov,mp4,m4a,3gp,3g2,mj2,avi,asf,flv,matroska,webm,m4v",
            "-threads", "1", "-i", file.absolutePath, "-map", "0:v:0", "-frames:v", "1",
            "-vf", "scale=720:480:force_original_aspect_ratio=decrease", "-f", "image2pipe", "-vcodec", "png", "pipe:1"
        ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            val frame = java.util.concurrent.FutureTask { process.inputStream.use { it.readNBytes(2_000_000) } }
            Thread.startVirtualThread(frame)
            if (!process.waitFor(6, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0) return null
            ImageIO.read(frame.get().inputStream())?.toComposeImageBitmap()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    } catch (_: java.io.IOException) {
        null // FFmpeg is optional.
    } catch (_: java.util.concurrent.ExecutionException) {
        null // The frame stream closed before decoding finished.
    }
}

internal fun loadInspectorBitmap(file: File): ImageBitmap? = runCatching {
    val src = ImageIO.createImageInputStream(file)?.use { input ->
        val readers = ImageIO.getImageReaders(input)
        if (!readers.hasNext()) return null
        val reader = readers.next()
        try {
            reader.setInput(input, true, true)
            val longestEdge = maxOf(reader.getWidth(0), reader.getHeight(0))
            val stride = (longestEdge - 1) / 960 + 1
            val params = reader.defaultReadParam
            params.setSourceSubsampling(stride, stride, 0, 0)
            reader.read(0, params)
        } finally {
            reader.dispose()
        }
    } ?: return null
    src.toComposeImageBitmap()
}.getOrNull()

@Composable
internal fun RunStatusBadge(status: String) {
    val colors = LocalTakeoutColors.current
    when (status.uppercase()) {
        "SUCCESS" -> StatusBadge("Completed", colors.success)
        "NEEDS_REVIEW" -> StatusBadge("Needs review", colors.warning)
        "FAILED" -> StatusBadge("Failed", colors.error)
        else -> StatusBadge(status.replace('_', ' '), colors.info)
    }
}

@Composable
internal fun RunHistoryLoading(label: String) {
    val colors = LocalTakeoutColors.current
    Text(
        label,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = TakeoutTextStyles.secondary,
        color = colors.textSecondary
    )
    repeat(2) {
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                Spacer(Modifier.fillMaxWidth(0.4f).height(14.dp).background(colors.border, RoundedCornerShape(4.dp)))
                Spacer(Modifier.fillMaxWidth(0.25f).height(10.dp).background(colors.border, RoundedCornerShape(4.dp)))
            }
        }
    }
}
