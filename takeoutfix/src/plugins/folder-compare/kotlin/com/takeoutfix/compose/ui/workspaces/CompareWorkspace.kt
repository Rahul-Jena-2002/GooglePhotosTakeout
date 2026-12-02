package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.takeoutfix.compare.ArchiveCompareService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.pickDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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

    fun runCompare() {
        val orig = File(originalPath.trim())
        val back = File(backupPath.trim())
        if (!orig.isDirectory || !back.isDirectory) {
            errorMessage = "Select two valid folders to compare."
            return
        }
        errorMessage = null
        isComparing = true
        appState.activeTaskCount = 1
        appState.statusMessage = "Comparing folders..."
        scope.launch {
            try {
                result = withContext(Dispatchers.IO) { service.compare(orig, back) }
            } catch (e: Exception) {
                errorMessage = e.message ?: "Comparison failed."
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
            Text("Verify restored libraries against your original archive or backup.", style = TakeoutTextStyles.body, color = colors.textSecondary)
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                FolderPickerField(
                    label = "Original folder",
                    path = originalPath,
                    placeholder = "Select source archive",
                    onPathChange = { originalPath = it },
                    onBrowse = { pickDirectory("Select original folder", originalPath)?.let { originalPath = it.absolutePath } },
                    modifier = Modifier.weight(1f)
                )
                FolderPickerField(
                    label = "Backup / Restored folder",
                    path = backupPath,
                    placeholder = "Select restored or backup folder",
                    onPathChange = { backupPath = it },
                    onBrowse = { pickDirectory("Select backup folder", backupPath)?.let { backupPath = it.absolutePath } },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(TakeoutSpacing.md))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(errorMessage ?: "Compares relative paths and file sizes.", style = TakeoutTextStyles.secondary, color = if (errorMessage != null) colors.error else colors.textSecondary)
                PrimaryButton(
                    text = if (isComparing) "Comparing..." else "Compare folders",
                    enabled = originalPath.isNotBlank() && backupPath.isNotBlank() && !isComparing,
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

            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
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
    if (selected) {
        PrimaryButton(text = label, onClick = onClick, compact = true)
    } else {
        SecondaryButton(text = label, onClick = onClick, compact = true)
    }
}
