package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import com.takeoutfix.compare.ArchiveCompareService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.pickDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompareWorkspace(appState: TakeoutAppState) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val service = remember { ArchiveCompareService() }

    var originalPath by remember { mutableStateOf("") }
    var backupPath by remember { mutableStateOf("") }
    var isComparing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ArchiveCompareService.Result?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var filterKind by remember { mutableStateOf<ArchiveCompareService.Outcome?>(null) }

    fun changeFolders(original: String = originalPath, backup: String = backupPath) {
        originalPath = original
        backupPath = backup
        result = null
        errorMessage = null
    }

    fun runCompare() {
        if (isComparing || appState.activeTaskCount > 0 || appState.activePreparationCount > 0) return
        val original = originalPath.trim()
        val backup = backupPath.trim()
        fun stillSelected() = originalPath.trim() == original && backupPath.trim() == backup
        errorMessage = null
        result = null
        filterKind = null
        isComparing = true
        appState.activeTaskCount = 1
        appState.statusMessage = "Comparing folders..."
        scope.launch {
            try {
                val comparison = withContext(Dispatchers.IO) {
                    val orig = File(original)
                    val back = File(backup)
                    if (orig.isDirectory && back.isDirectory) service.compare(orig, back) else null
                }
                if (stillSelected()) {
                    result = comparison
                    if (comparison == null) errorMessage = "Select two valid folders to compare."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (stillSelected()) errorMessage = "Couldn’t compare the folders. Check that both are readable and contain no linked folders."
            } finally {
                isComparing = false
                appState.activeTaskCount = 0
                appState.statusMessage = "Ready"
            }
        }
    }

    val filteredDiffs = remember(result, filterKind) {
        val all = result?.differences().orEmpty()
        if (filterKind == null) all else all.filter { it.outcome() == filterKind }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
            Text("Compare folders", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            Text("Compare supported photos and videos in two folders.", style = TakeoutTextStyles.body, color = colors.textSecondary)
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                FolderPickerField(
                    label = "Original folder",
                    path = originalPath,
                    placeholder = "Select original folder",
                    onPathChange = { changeFolders(original = it) },
                    onBrowse = { pickDirectory("Select original folder", originalPath)?.let { changeFolders(original = it.absolutePath) } },
                    modifier = Modifier.weight(1f)
                )
                FolderPickerField(
                    label = "Backup / Restored folder",
                    path = backupPath,
                    placeholder = "Select restored or backup folder",
                    onPathChange = { changeFolders(backup = it) },
                    onBrowse = { pickDirectory("Select backup folder", backupPath)?.let { changeFolders(backup = it.absolutePath) } },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(TakeoutSpacing.md))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(errorMessage ?: "Checks files with the same name and folder path for differences.", modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md), style = TakeoutTextStyles.secondary, color = if (errorMessage != null) colors.error else colors.textSecondary)
                PrimaryButton(
                    text = if (isComparing) "Comparing..." else "Compare folders",
                    enabled = originalPath.isNotBlank() && backupPath.isNotBlank() && !isComparing && appState.activeTaskCount == 0 && appState.activePreparationCount == 0,
                    onClick = { runCompare() }
                )
            }
        }

        result?.let { res ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                MetricCard("Identical files", formatCount(res.identical().toLong()), Modifier.weight(1f), accentColor = colors.success)
                MetricCard(
                    "Differences found",
                    formatCount(res.differences().size.toLong()),
                    Modifier.weight(1f),
                    accentColor = if (res.differences().isEmpty()) colors.success else colors.warning
                )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm), verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                FilterChipButton("All (${res.differences().size})", filterKind == null) { filterKind = null }
                FilterChipButton("Only in original", filterKind == ArchiveCompareService.Outcome.ORIGINAL_ONLY) {
                    filterKind = ArchiveCompareService.Outcome.ORIGINAL_ONLY
                }
                FilterChipButton("Only in backup", filterKind == ArchiveCompareService.Outcome.BACKUP_ONLY) {
                    filterKind = ArchiveCompareService.Outcome.BACKUP_ONLY
                }
                FilterChipButton("Different", filterKind == ArchiveCompareService.Outcome.DIFFERENT) {
                    filterKind = ArchiveCompareService.Outcome.DIFFERENT
                }
            }

            if (filteredDiffs.isEmpty()) {
                Text(
                    when {
                        res.differences().isNotEmpty() -> "No files match this filter."
                        res.identical() == 0 -> "No supported photos or videos were found in either folder."
                        else -> "All compared files match."
                    },
                    style = TakeoutTextStyles.body, color = colors.textSecondary
                )
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
            ) {
                items(filteredDiffs) { diff ->
                    val badgeColor = when (diff.outcome()) {
                        ArchiveCompareService.Outcome.ORIGINAL_ONLY -> colors.warning
                        ArchiveCompareService.Outcome.BACKUP_ONLY -> colors.info
                        ArchiveCompareService.Outcome.DIFFERENT -> colors.error
                    }
                    val badgeText = when (diff.outcome()) {
                        ArchiveCompareService.Outcome.ORIGINAL_ONLY -> "Only in original"
                        ArchiveCompareService.Outcome.BACKUP_ONLY -> "Only in backup"
                        ArchiveCompareService.Outcome.DIFFERENT -> "Different"
                    }
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(diff.path().toString(), style = TakeoutTextStyles.mono, color = colors.textPrimary, modifier = Modifier.weight(1f))
                            StatusBadge(badgeText, badgeColor)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChipButton(label: String, selected: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.semantics { this.selected = selected }
    if (selected) {
        PrimaryButton(text = label, onClick = onClick, compact = true, modifier = modifier)
    } else {
        SecondaryButton(text = label, onClick = onClick, compact = true, modifier = modifier)
    }
}
