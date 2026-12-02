package com.takeoutfix.compose.ui.workspaces

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.pickDirectory
import com.takeoutfix.compose.ui.shell.pickMediaFile
import com.takeoutfix.metadata.MetadataEditorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class EditorMode(val label: String) {
    Solo("Solo file"),
    Batch("Batch folder")
}

@Composable
fun MetadataEditorWorkspace(appState: TakeoutAppState) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val service = remember { MetadataEditorService() }

    var mode by remember { mutableStateOf(EditorMode.Solo) }
    var soloPath by remember { mutableStateOf("") }
    var batchFolderPath by remember { mutableStateOf("") }
    val batchFiles = remember { mutableStateListOf<File>() }
    val selectedBatch = remember { mutableStateMapOf<File, Boolean>() }

    // Editable fields
    var dateTimeOriginal by remember { mutableStateOf("") }
    var gpsLatitude by remember { mutableStateOf("") }
    var gpsLongitude by remember { mutableStateOf("") }
    var cameraMake by remember { mutableStateOf("") }
    var cameraModel by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var copyright by remember { mutableStateOf("") }
    var shiftHoursText by remember { mutableStateOf("") }
    var shiftMinutesText by remember { mutableStateOf("") }
    var stripGps by remember { mutableStateOf(false) }
    var keepBackups by remember { mutableStateOf(true) }

    var isBusy by remember { mutableStateOf(false) }
    var progressPct by remember { mutableStateOf(0) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun loadSolo(file: File) {
        if (!file.isFile) {
            errorText = "Select an existing photo or video file."
            return
        }
        errorText = null
        statusText = "Reading metadata..."
        isBusy = true
        scope.launch {
            try {
                val meta = withContext(Dispatchers.IO) { service.readMetadata(file) }
                dateTimeOriginal = meta.dateTimeOriginal()
                gpsLatitude = meta.gpsLatitude()
                gpsLongitude = meta.gpsLongitude()
                cameraMake = meta.cameraMake()
                cameraModel = meta.cameraModel()
                description = meta.description()
                copyright = meta.copyright()
                statusText = "Loaded ${file.name}"
            } catch (e: Exception) {
                errorText = e.message ?: "Failed to read metadata."
                statusText = null
            } finally {
                isBusy = false
            }
        }
    }

    fun loadBatchFolder(folder: File) {
        if (!folder.isDirectory) {
            errorText = "Select an existing folder."
            return
        }
        errorText = null
        statusText = "Scanning media files..."
        isBusy = true
        scope.launch {
            val files = withContext(Dispatchers.IO) { service.listEditableMedia(folder) }
            batchFiles.clear()
            batchFiles.addAll(files)
            selectedBatch.clear()
            files.forEach { selectedBatch[it] = true }
            isBusy = false
            statusText = "${files.size} media file(s) ready. Non-blank fields below will be written to selected files."
        }
    }

    fun applyChanges() {
        val h = shiftHoursText.trim().toIntOrNull() ?: 0
        val m = shiftMinutesText.trim().toIntOrNull() ?: 0
        val totalShiftMin = if (h < 0) h * 60 - kotlin.math.abs(m) else h * 60 + m
        val patch = MetadataEditorService.MetadataPatch(
            dateTimeOriginal, gpsLatitude, gpsLongitude, cameraMake, cameraModel, description, copyright,
            totalShiftMin, stripGps
        )
        if (patch.isEmpty()) {
            errorText = "Enter at least one metadata field to write."
            return
        }
        val targets: List<File> = when (mode) {
            EditorMode.Solo -> {
                val f = File(soloPath.trim())
                if (!f.isFile) {
                    errorText = "Select a valid file first."
                    return
                }
                listOf(f)
            }
            EditorMode.Batch -> {
                val chosen = batchFiles.filter { selectedBatch[it] == true }
                if (chosen.isEmpty()) {
                    errorText = "Select at least one file in the batch list."
                    return
                }
                chosen
            }
        }

        errorText = null
        isBusy = true
        progressPct = 0
        appState.activeTaskCount = 1
        appState.statusMessage = "Writing metadata..."

        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    service.applyMetadata(targets, patch, keepBackups) { pct ->
                        scope.launch { progressPct = pct }
                    }
                }
                statusText = "Updated metadata on $updated of ${targets.size} file(s)."
            } catch (e: Exception) {
                errorText = e.message ?: "Failed to write metadata."
            } finally {
                isBusy = false
                appState.activeTaskCount = 0
                appState.statusMessage = "Ready"
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Edit metadata", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                Text(
                    "Inspect and write genuine EXIF, XMP, and QuickTime tags in Solo or Batch mode.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                EditorMode.entries.forEach { m ->
                    if (mode == m) {
                        PrimaryButton(m.label, onClick = { mode = m; errorText = null }, compact = true)
                    } else {
                        SecondaryButton(m.label, onClick = { mode = m; errorText = null }, compact = true)
                    }
                }
            }
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
            if (mode == EditorMode.Solo) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    FolderPickerField(
                        label = "Media file",
                        path = soloPath,
                        placeholder = "Select a photo or video (.jpg, .heic, .png, .mp4, .mov)",
                        onPathChange = { soloPath = it },
                        onBrowse = {
                            pickMediaFile("Select media file", soloPath)?.let {
                                soloPath = it.absolutePath
                                loadSolo(it)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "Load tags",
                        enabled = soloPath.isNotBlank() && !isBusy,
                        onClick = { loadSolo(File(soloPath.trim())) }
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    FolderPickerField(
                        label = "Batch folder",
                        path = batchFolderPath,
                        placeholder = "Select a folder of photos/videos",
                        onPathChange = { batchFolderPath = it },
                        onBrowse = {
                            pickDirectory("Select batch folder", batchFolderPath)?.let {
                                batchFolderPath = it.absolutePath
                                loadBatchFolder(it)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "Scan folder",
                        enabled = batchFolderPath.isNotBlank() && !isBusy,
                        onClick = { loadBatchFolder(File(batchFolderPath.trim())) }
                    )
                }
            }
            if (isBusy && mode == EditorMode.Batch) {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                LinearProgressIndicator(
                    progress = { progressPct / 100f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = colors.accent,
                    trackColor = colors.elevated
                )
            }
            statusText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.success)
            }
            errorText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }
        }

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
        ) {
            if (mode == EditorMode.Batch) {
                val selectedCount = batchFiles.count { selectedBatch[it] == true }
                SurfaceCard(modifier = Modifier.weight(0.9f).fillMaxHeight()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Files ($selectedCount / ${batchFiles.size})", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                            SecondaryButton("All", compact = true, onClick = { batchFiles.forEach { selectedBatch[it] = true } })
                            SecondaryButton("None", compact = true, onClick = { batchFiles.forEach { selectedBatch[it] = false } })
                        }
                    }
                    Spacer(Modifier.height(TakeoutSpacing.sm))
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(batchFiles, key = { it.absolutePath }) { file ->
                            val checked = selectedBatch[file] == true
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { selectedBatch[file] = !checked }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = checked, onCheckedChange = { selectedBatch[file] = it })
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(file.name, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(file.parentFile?.name ?: "", style = TakeoutTextStyles.secondary, color = colors.textSecondary, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // Metadata Form
            SurfaceCard(modifier = Modifier.weight(1.1f).fillMaxHeight()) {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                ) {
                    Text(
                        if (mode == EditorMode.Solo) "Tag values" else "Batch fields (only non-blank fields are written)",
                        style = TakeoutTextStyles.cardHeading,
                        color = colors.textPrimary
                    )
                    MetadataField("Date / Time Taken", dateTimeOriginal, { dateTimeOriginal = it }, "YYYY:MM:DD HH:MM:SS (e.g. 2024:08:15 14:30:00)")
                    Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                        MetadataField("Time-Zone Shift (Hours)", shiftHoursText, { shiftHoursText = it }, "e.g. +5 or -8", Modifier.weight(1f))
                        MetadataField("Shift (Minutes)", shiftMinutesText, { shiftMinutesText = it }, "e.g. 30 or 0", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                        MetadataField("GPS Latitude", gpsLatitude, { gpsLatitude = it }, "e.g. 37.4220", Modifier.weight(1f))
                        MetadataField("GPS Longitude", gpsLongitude, { gpsLongitude = it }, "e.g. -122.0841", Modifier.weight(1f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Strip GPS / Location tags (Privacy)", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                            Text("Remove embedded GPS coordinates before sharing publicly.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        }
                        Switch(checked = stripGps, onCheckedChange = { stripGps = it })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                        MetadataField("Camera Make", cameraMake, { cameraMake = it }, "e.g. Google / Apple", Modifier.weight(1f))
                        MetadataField("Camera Model", cameraModel, { cameraModel = it }, "e.g. Pixel 8 Pro", Modifier.weight(1f))
                    }
                    MetadataField("Description / Caption", description, { description = it }, "Photo description or caption")
                    MetadataField("Copyright / Author", copyright, { copyright = it }, "e.g. © 2026 Rahul")

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep _original backup files", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                            Text("ExifTool preserves original files as *_original when enabled.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        }
                        Switch(checked = keepBackups, onCheckedChange = { keepBackups = it })
                    }
                }

                Spacer(Modifier.height(TakeoutSpacing.md))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SecondaryButton("Clear fields", onClick = {
                        dateTimeOriginal = ""; gpsLatitude = ""; gpsLongitude = ""
                        cameraMake = ""; cameraModel = ""; description = ""; copyright = ""
                    })
                    Spacer(Modifier.width(TakeoutSpacing.sm))
                    val targetCount = if (mode == EditorMode.Solo) 1 else batchFiles.count { selectedBatch[it] == true }
                    PrimaryButton(
                        text = if (isBusy) "Writing..." else if (mode == EditorMode.Solo) "Apply metadata" else "Apply to $targetCount file(s)",
                        enabled = !isBusy,
                        icon = Icons.Outlined.Save,
                        onClick = { applyChanges() }
                    )
                }
            }
        }
    }
}

@Composable
private fun MetadataField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    Column(modifier = modifier) {
        Text(label, style = TakeoutTextStyles.secondaryMedium, color = colors.textPrimary)
        Spacer(Modifier.height(TakeoutSpacing.xs))
        CompactTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
