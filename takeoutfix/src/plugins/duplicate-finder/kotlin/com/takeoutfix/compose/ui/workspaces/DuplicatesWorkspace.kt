package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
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
    var resultMode by remember { mutableStateOf(0) }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf(0) }
    var scanResult by remember { mutableStateOf<DuplicateScanService.ScanResult?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmQuarantine by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Path?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var showQuarantineManager by remember { mutableStateOf(false) }
    var quarantinedItems by remember { mutableStateOf<List<Path>>(emptyList()) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    val selectedPaths = remember { mutableStateMapOf<Path, Boolean>() }

    fun clearScan() {
        scanResult = null
        selectedPaths.clear()
        searchQuery = ""
        errorMessage = null
        statusNotice = null
    }

    fun changeFolder(path: String) {
        if (isScanning || deleting || folderPath == path) return
        folderPath = path
        clearScan()
        quarantinedItems = emptyList()
    }

    fun refreshQuarantineList() {
        val dir = File(folderPath.trim())
        if (!dir.isDirectory) {
            quarantinedItems = emptyList()
            return
        }
        val qDir = dir.toPath().resolve(DuplicateScanService.QUARANTINE)
        quarantinedItems = try {
            service.listQuarantinedFiles(qDir)
        } catch (_: IOException) {
            errorMessage = "Couldn’t open quarantine safely. Check the folder and scan again."
            emptyList()
        }
    }

    fun canStart() = appState.activeTaskCount == 0 && appState.activePreparationCount == 0

    fun runScan() {
        if (!canStart()) return
        val dir = File(folderPath.trim())
        if (!dir.isDirectory) {
            errorMessage = "Select an existing folder to scan."
            return
        }
        clearScan()
        isScanning = true
        scanProgress = 0
        val requestedMode = scanMode
        appState.activeTaskCount = 1
        appState.statusMessage = "Scanning for duplicates..."

        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    if (requestedMode == 1) {
                        service.scanVisuallySimilar(dir, 6) { pct -> scope.launch { scanProgress = pct } }
                    } else {
                        service.scan(dir) { pct -> scope.launch { scanProgress = pct } }
                    }
                }
                if (File(folderPath.trim()) == dir) {
                    scanResult = res
                    resultMode = requestedMode
                    if (requestedMode == 0) {
                        res.groups().forEach { group ->
                            group.files().drop(1).forEach { copy -> selectedPaths[copy] = true }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorMessage = "Couldn’t scan this folder. Choose a readable folder outside quarantine without linked files."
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

    val checkedFiles = filteredGroups.flatMap { group -> group.files().filter { selectedPaths[it] == true } }
    val sizeByPath = remember(scanResult) {
        scanResult?.groups().orEmpty()
            .flatMap { g -> g.files().map { it to if (resultMode == 1) it.toFile().length() else g.fileSizeBytes() } }
            .toMap()
    }
    val selectedBytes = checkedFiles.sumOf { sizeByPath[it] ?: 0L }

    Column(
        modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
            Text("Duplicate Finder", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            Text("Find identical files or review visually similar photos.", style = TakeoutTextStyles.body, color = colors.textSecondary)
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                FolderPickerField(
                    label = "Folder to scan",
                    path = folderPath,
                    placeholder = "Select a photo library or Takeout folder",
                    onPathChange = ::changeFolder,
                    onBrowse = { if (!isScanning && !deleting) pickDirectory("Select folder to scan", folderPath)?.let { changeFolder(it.absolutePath) } },
                    modifier = Modifier.weight(1f)
                )
                PrimaryButton(
                    text = if (isScanning) "Scanning ${scanProgress}%" else "Scan folder",
                    enabled = folderPath.isNotBlank() && !isScanning && !deleting && canStart(),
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
                    options = listOf("Identical files", "Visually similar"),
                    selectedIndex = scanMode,
                    onSelect = { if (!isScanning && !deleting && scanMode != it) { clearScan(); scanMode = it } }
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
                if (resultMode == 1) "Potential space" else "Recoverable",
                formatBytes(scanResult?.recoverableBytes() ?: 0L),
                Modifier.weight(1f),
                accentColor = colors.accent
            )
        }

        CompactTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "Search duplicate groups…",
            accessibleName = "Search duplicate groups",
            leadingIcon = Icons.Outlined.Search,
            modifier = Modifier.fillMaxWidth()
        )

        // Groups List
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (scanResult == null && !isScanning) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("Choose a folder and scan for matching files.", style = TakeoutTextStyles.body, color = colors.textSecondary)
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
                                    if (resultMode == 1) "${group.files().size} visually similar photos"
                                    else "${group.files().size} identical files · ${formatBytes(group.fileSizeBytes() * group.files().size)}",
                                    style = TakeoutTextStyles.secondary,
                                    color = colors.textSecondary
                                )
                            }
                            Spacer(Modifier.height(TakeoutSpacing.sm))
                            val remaining = group.files().count { selectedPaths[it] != true }
                            group.files().forEach { path ->
                                val isChecked = selectedPaths[path] == true
                                val selectable = !deleting && (isChecked || remaining > 1)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .toggleable(value = isChecked, enabled = selectable, role = Role.Checkbox) { selectedPaths[path] = it }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        enabled = selectable,
                                        onCheckedChange = null
                                    )
                                    ThumbnailBox(path)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(path.fileName.toString(), style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(path.parent?.toString() ?: "", style = TakeoutTextStyles.secondary, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    StatusBadge(
                                        text = if (isChecked) "Move" else "Keep",
                                        color = if (isChecked) colors.textSecondary else colors.success
                                    )
                                    Text(formatBytes(sizeByPath[path] ?: 0L), style = TakeoutTextStyles.secondary, color = colors.textSecondary)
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
                "${checkedFiles.size} ${if (checkedFiles.size == 1) "file" else "files"} selected · ${formatBytes(selectedBytes)}",
                style = TakeoutTextStyles.bodyMedium,
                color = colors.textSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                if (quarantinedItems.isNotEmpty()) {
                    SecondaryButton(
                        text = "Manage Quarantine (${quarantinedItems.size})",
                        enabled = !deleting && !isScanning && canStart(),
                        onClick = {
                            refreshQuarantineList()
                            showQuarantineManager = quarantinedItems.isNotEmpty()
                        }
                    )
                }
                PrimaryButton(
                    text = "Move selected to quarantine",
                    enabled = checkedFiles.isNotEmpty() && !isScanning && !deleting && canStart(),
                    onClick = { confirmQuarantine = true }
                )
            }
        }
    }

    if (showQuarantineManager && pendingDelete == null) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showQuarantineManager = false }) {
            SurfaceCard(modifier = Modifier.width(520.dp), padding = TakeoutSpacing.xl) {
                Text("Quarantine Manager", style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                Spacer(Modifier.height(TakeoutSpacing.xs))
                Text(
                    "${quarantinedItems.size} file(s) in _TakeoutFix_Quarantine",
                    style = TakeoutTextStyles.secondary,
                    color = colors.textSecondary
                )
                Text(
                    "Restore moves a file to the scanned folder. You can then move it to its original subfolder.",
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
                                SecondaryButton("Restore", compact = true, enabled = !deleting, onClick = {
                                    if (!canStart()) return@SecondaryButton
                                    val targetDir = File(folderPath.trim()).toPath()
                                    appState.activeTaskCount++
                                    deleting = true
                                    statusNotice = null
                                    errorMessage = null
                                    scope.launch {
                                        try {
                                            val restored = withContext(Dispatchers.IO) { service.restoreFromQuarantine(listOf(item), targetDir) }
                                            clearScan()
                                            statusNotice = if (restored.isEmpty()) "This file is no longer in quarantine."
                                                else "Moved ${restored.first().fileName} to the scanned folder."
                                        } catch (_: IOException) {
                                            showQuarantineManager = false
                                            errorMessage = "Could not restore ${item.fileName}. Check that the folder is available and try again."
                                        } finally {
                                            appState.activeTaskCount--
                                            deleting = false
                                            refreshQuarantineList()
                                        }
                                    }
                                })
                                SecondaryButton("Delete", compact = true, enabled = !deleting, onClick = { pendingDelete = item })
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

    pendingDelete?.let { item ->
        ConfirmModal(
            title = "Permanently delete this file?",
            message = "${item.fileName} will be removed from quarantine. This action cannot be undone.",
            confirmLabel = "Delete permanently",
            isDestructive = true,
            onConfirm = {
                if (pendingDelete == item && canStart()) {
                    pendingDelete = null
                    appState.activeTaskCount++
                    deleting = true
                    statusNotice = null
                    errorMessage = null
                    scope.launch {
                        try {
                            val count = withContext(Dispatchers.IO) { service.deletePermanently(listOf(item)) }
                            statusNotice = if (count == 1) "Deleted ${item.fileName}." else "This file is no longer in quarantine."
                        } catch (_: IOException) {
                            showQuarantineManager = false
                            errorMessage = "Could not delete ${item.fileName}. Check that the file is available and try again."
                        } finally {
                            appState.activeTaskCount--
                            deleting = false
                            refreshQuarantineList()
                        }
                    }
                }
            },
            onDismiss = { pendingDelete = null }
        )
    }

    if (confirmQuarantine) {
        ConfirmModal(
            title = "Move duplicates to quarantine?",
            message = "Move ${checkedFiles.size} ${if (checkedFiles.size == 1) "file" else "files"} (${formatBytes(selectedBytes)}) to quarantine in the scanned folder? You can restore them later.",
            confirmLabel = "Move to quarantine",
            onConfirm = {
                confirmQuarantine = false
                if (!canStart()) return@ConfirmModal
                if (filteredGroups.any { group -> group.files().all { selectedPaths[it] == true } }) {
                    errorMessage = "Keep at least one file in each group."
                    return@ConfirmModal
                }
                val root = File(folderPath.trim()).toPath()
                val quarantineDir = root.resolve(DuplicateScanService.QUARANTINE)
                appState.activeTaskCount++
                deleting = true
                scope.launch {
                    val moved = try {
                        withContext(Dispatchers.IO) {
                            service.quarantineFiles(checkedFiles, quarantineDir)
                        }
                    } catch (_: IOException) {
                        scanResult = null
                        selectedPaths.clear()
                        refreshQuarantineList()
                        errorMessage = "Some files could not be moved. Check quarantine and scan the folder again."
                        return@launch
                    } finally {
                        appState.activeTaskCount--
                        deleting = false
                    }
                    runScan()
                    statusNotice = if (moved.size == 1) "Moved one file to quarantine." else "Moved ${moved.size} files to quarantine."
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
