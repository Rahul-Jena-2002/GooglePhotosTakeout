package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.pickDirectory
import com.takeoutfix.duplicates.DuplicateScanService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import javax.imageio.ImageIO

// ponytail: bounded LRU thumbnail cache (120 entries); replace with DiskLruCache if library > 50k visible thumbs
private val thumbCache = object : LinkedHashMap<Path, ImageBitmap?>(120, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Path, ImageBitmap?>?): Boolean = size > 120
}

@Composable
fun DuplicatesWorkspace(appState: TakeoutAppState) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val service = remember { DuplicateScanService() }

    var folderPath by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var scanMode by remember { mutableStateOf(0) } // 0 = Exact SHA-256, 1 = Visually similar
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf(0) }
    var scanResult by remember { mutableStateOf<DuplicateScanService.ScanResult?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmQuarantine by remember { mutableStateOf(false) }
    var showQuarantineManager by remember { mutableStateOf(false) }
    var quarantinedItems by remember { mutableStateOf<List<Path>>(emptyList()) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    val selectedPaths = remember { mutableStateMapOf<Path, Boolean>() }

    fun refreshQuarantineList() {
        val dir = File(folderPath.trim())
        if (!dir.isDirectory) {
            quarantinedItems = emptyList()
            return
        }
        val qDir = dir.toPath().resolve("_TakeoutFix_Quarantine")
        quarantinedItems = runCatching { service.listQuarantinedFiles(qDir) }.getOrDefault(emptyList())
    }

    fun runScan() {
        val dir = File(folderPath.trim())
        if (!dir.isDirectory) {
            errorMessage = "Select an existing folder to scan."
            return
        }
        errorMessage = null
        statusNotice = null
        isScanning = true
        scanProgress = 0
        selectedPaths.clear()
        appState.activeTaskCount = 1
        appState.statusMessage = "Scanning for duplicates..."

        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    if (scanMode == 1) {
                        service.scanVisuallySimilar(dir, 6) { pct -> scope.launch { scanProgress = pct } }
                    } else {
                        service.scan(dir) { pct -> scope.launch { scanProgress = pct } }
                    }
                }
                scanResult = res
                res.groups().forEach { group ->
                    group.files().drop(1).forEach { copy -> selectedPaths[copy] = true }
                }
            } catch (e: Exception) {
                errorMessage = e.message ?: "Scan failed."
            } finally {
                isScanning = false
                appState.activeTaskCount = 0
                appState.statusMessage = "Ready"
                refreshQuarantineList()
            }
        }
    }

    val filteredGroups = remember(scanResult, searchQuery) {
        val groups = scanResult?.groups().orEmpty()
        if (searchQuery.isBlank()) groups
        else groups.filter { g -> g.files().any { it.toString().contains(searchQuery, ignoreCase = true) } }
    }

    val checkedFiles = selectedPaths.filterValues { it }.keys.toList()
    val selectedBytes = remember(checkedFiles, scanResult) {
        val sizeByPath = scanResult?.groups().orEmpty()
            .flatMap { g -> g.files().map { it to g.fileSizeBytes() } }
            .toMap()
        checkedFiles.sumOf { sizeByPath[it] ?: 0L }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
            Text("Duplicate Finder", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            Text("Identify identical media files and reclaim storage safely.", style = TakeoutTextStyles.body, color = colors.textSecondary)
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                FolderPickerField(
                    label = "Folder to scan",
                    path = folderPath,
                    placeholder = "Select a photo library or Takeout folder",
                    onPathChange = { folderPath = it },
                    onBrowse = { pickDirectory("Select folder to scan", folderPath)?.let { folderPath = it.absolutePath } },
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton(
                    text = if (isScanning) "Scanning ${scanProgress}%" else "Scan folder",
                    enabled = folderPath.isNotBlank() && !isScanning,
                    onClick = { runScan() }
                )
            }
            Spacer(Modifier.height(TakeoutSpacing.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Match mode", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                SegmentedTabs(
                    options = listOf("Exact (SHA-256)", "Visually similar"),
                    selectedIndex = scanMode,
                    onSelect = { scanMode = it }
                )
            }
            if (isScanning) {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                LinearProgressIndicator(
                    progress = { scanProgress / 100f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = colors.accent,
                    trackColor = colors.elevated
                )
            }
            errorMessage?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }
            statusNotice?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.success)
            }
        }

        // KPI Cards
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
            MetricCard("Files scanned", formatCount((scanResult?.totalFilesScanned() ?: 0).toLong()), Modifier.weight(1f))
            MetricCard("Duplicate groups", formatCount((scanResult?.groups()?.size ?: 0).toLong()), Modifier.weight(1f))
            MetricCard(
                "Recoverable",
                formatBytes(scanResult?.recoverableBytes() ?: 0L),
                Modifier.weight(1f),
                accentColor = colors.accent
            )
        }

        CompactTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "Search duplicate groups...",
            leadingIcon = Icons.Outlined.Search,
            modifier = Modifier.fillMaxWidth()
        )

        // Groups List
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (scanResult == null && !isScanning) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("Choose a folder and run a SHA-256 scan to inspect exact duplicate groups.", style = TakeoutTextStyles.body, color = colors.textSecondary)
                }
            } else if (filteredGroups.isEmpty() && !isScanning) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("No duplicate groups found.", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                ) {
                    itemsIndexed(filteredGroups, key = { _, g -> g.hash() }) { idx, group ->
                        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Group ${String.format("%03d", idx + 1)}",
                                    style = TakeoutTextStyles.cardHeading,
                                    color = colors.textPrimary
                                )
                                Text(
                                    "${group.files().size} identical files · ${formatBytes(group.fileSizeBytes() * group.files().size)}",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary
                                )
                            }
                            Spacer(Modifier.height(TakeoutSpacing.sm))
                            group.files().forEachIndexed { fileIdx, path ->
                                val isChecked = selectedPaths[path] == true
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { selectedPaths[path] = !isChecked }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { selectedPaths[path] = it }
                                    )
                                    ThumbnailBox(path)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(path.fileName.toString(), style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(path.parent?.toString() ?: "", style = TakeoutTextStyles.secondary, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    StatusBadge(
                                        text = if (fileIdx == 0) "Original" else "Exact copy",
                                        color = if (fileIdx == 0) colors.success else colors.textSecondary
                                    )
                                    Text(formatBytes(group.fileSizeBytes()), style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom Selection Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "${checkedFiles.size} files selected · ${formatBytes(selectedBytes)}",
                style = TakeoutTextStyles.bodyMedium,
                color = colors.textSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                if (quarantinedItems.isNotEmpty()) {
                    SecondaryButton(
                        text = "Manage Quarantine (${quarantinedItems.size})",
                        onClick = {
                            refreshQuarantineList()
                            showQuarantineManager = true
                        }
                    )
                }
                PrimaryButton(
                    text = "Move selected to quarantine",
                    enabled = checkedFiles.isNotEmpty() && !isScanning,
                    onClick = { confirmQuarantine = true }
                )
            }
        }
    }

    if (showQuarantineManager) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showQuarantineManager = false }) {
            SurfaceCard(modifier = Modifier.width(520.dp), padding = TakeoutSpacing.xl) {
                Text("Quarantine Manager", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                Spacer(Modifier.height(TakeoutSpacing.xs))
                Text(
                    "${quarantinedItems.size} file(s) in _TakeoutFix_Quarantine",
                    style = TakeoutTextStyles.secondary,
                    color = colors.textSecondary
                )
                Spacer(Modifier.height(TakeoutSpacing.md))
                LazyColumn(modifier = Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(quarantinedItems) { _, item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(item.fileName.toString(), style = TakeoutTextStyles.mono, color = colors.textPrimary, modifier = Modifier.weight(1f))
                            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                                SecondaryButton("Restore", compact = true, onClick = {
                                    val targetDir = File(folderPath.trim()).toPath()
                                    scope.launch {
                                        withContext(Dispatchers.IO) { service.restoreFromQuarantine(listOf(item), targetDir) }
                                        refreshQuarantineList()
                                        statusNotice = "Restored ${item.fileName}."
                                    }
                                })
                                SecondaryButton("Delete", compact = true, onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { service.deletePermanently(listOf(item)) }
                                        refreshQuarantineList()
                                        statusNotice = "Deleted ${item.fileName}."
                                    }
                                })
                            }
                        }
                    }
                }
                Spacer(Modifier.height(TakeoutSpacing.lg))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PrimaryButton("Done", onClick = { showQuarantineManager = false })
                }
            }
        }
    }

    if (confirmQuarantine) {
        ConfirmModal(
            title = "Move duplicates to quarantine?",
            message = "${checkedFiles.size} selected file(s) (${formatBytes(selectedBytes)}) will be moved into _TakeoutFix_Quarantine inside the scanned folder. Nothing is permanently deleted.",
            confirmLabel = "Move to quarantine",
            onConfirm = {
                confirmQuarantine = false
                val root = File(folderPath.trim()).toPath()
                val quarantineDir = root.resolve("_TakeoutFix_Quarantine")
                scope.launch {
                    val moved = withContext(Dispatchers.IO) {
                        service.quarantineFiles(checkedFiles, quarantineDir)
                    }
                    statusNotice = "Moved ${moved.size} file(s) to ${quarantineDir.fileName}."
                    runScan()
                }
            },
            onDismiss = { confirmQuarantine = false }
        )
    }
}

@Composable
private fun ThumbnailBox(path: Path) {
    val colors = LocalTakeoutColors.current
    var bitmap by remember(path) { mutableStateOf(thumbCache[path]) }

    LaunchedEffect(path) {
        if (!thumbCache.containsKey(path)) {
            val loaded = withContext(Dispatchers.IO) { loadThumbnail(path.toFile()) }
            thumbCache[path] = loaded
            bitmap = loaded
        }
    }

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.elevated)
            .border(1.dp, colors.border, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center
    ) {
        val img = bitmap
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.Image, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

private fun loadThumbnail(file: File): ImageBitmap? = runCatching {
    val src: BufferedImage = ImageIO.read(file) ?: return null
    val scaled = BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB)
    val g = scaled.createGraphics()
    g.drawImage(src, 0, 0, 48, 48, null)
    g.dispose()
    val out = ByteArrayOutputStream()
    ImageIO.write(scaled, "png", out)
    org.jetbrains.skia.Image.makeFromEncoded(out.toByteArray()).toComposeImageBitmap()
}.getOrNull()
