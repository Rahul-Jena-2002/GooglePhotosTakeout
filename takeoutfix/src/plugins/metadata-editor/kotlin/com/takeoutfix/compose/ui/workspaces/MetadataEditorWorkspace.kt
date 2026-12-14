package com.takeoutfix.compose.ui.workspaces

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class EditorMode(val label: String) {
    Solo("Single file"),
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
    var loadedFile by remember { mutableStateOf<File?>(null) }

    fun clearFields() {
        dateTimeOriginal = ""
        gpsLatitude = ""
        gpsLongitude = ""
        cameraMake = ""
        cameraModel = ""
        description = ""
        copyright = ""
        shiftHoursText = ""
        shiftMinutesText = ""
        stripGps = false
    }

    fun resetSelection() {
        clearFields()
        loadedFile = null
        batchFiles.clear()
        selectedBatch.clear()
        statusText = null
        errorText = null
        progressPct = 0
    }

    fun loadSolo(file: File) {
        resetSelection()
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
                loadedFile = file
                statusText = "Loaded ${file.name}"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorText = "Couldn’t read this file. Choose a supported photo or video you can open."
                statusText = null
            } finally {
                isBusy = false
            }
        }
    }

    fun loadBatchFolder(folder: File) {
        resetSelection()
        if (!folder.isDirectory) {
            errorText = "Select an existing folder."
            return
        }
        errorText = null
        statusText = "Scanning media files..."
        isBusy = true
        scope.launch {
            try {
                val files = withContext(Dispatchers.IO) { service.listEditableMedia(folder) }
                batchFiles.addAll(files)
                files.forEach { selectedBatch[it] = true }
                statusText = if (files.isEmpty()) "No supported photos or videos found."
                    else "Only fields you fill in will change."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                resetSelection()
                errorText = "Couldn’t scan this folder. Check access and choose a folder without linked files."
            } finally {
                isBusy = false
            }
        }
    }

    fun applyChanges() {
        if (appState.activeTaskCount > 0 || appState.activePreparationCount > 0) return
        val h = shiftHoursText.trim().ifBlank { "0" }.toIntOrNull()
        val m = shiftMinutesText.trim().ifBlank { "0" }.toIntOrNull()
        if (h == null || m == null || m !in -59..59 || (h > 0 && m < 0)) {
            errorText = "Enter whole hours and up to 59 minutes. Put the minus sign on the first nonzero value."
            return
        }
        val shift = h * 60L + if (h < 0) -kotlin.math.abs(m) else m
        if (shift !in -Int.MAX_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
            errorText = "The time shift is too large. Check the hours and minutes."
            return
        }
        val patch = MetadataEditorService.MetadataPatch(
            dateTimeOriginal, gpsLatitude, gpsLongitude, cameraMake, cameraModel, description, copyright,
            shift.toInt(), stripGps
        )
        if (patch.isEmpty()) {
            errorText = "Enter at least one metadata field to write."
            return
        }
        val targets: List<File> = when (mode) {
            EditorMode.Solo -> {
                val f = File(soloPath.trim())
                if (f != loadedFile || !f.isFile) {
                    errorText = "Load the photo or video before applying changes."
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
        statusText = "Saving changes…"
        val backup = keepBackups
        appState.activeTaskCount = 1
        appState.statusMessage = "Writing metadata..."

        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    service.applyMetadata(targets, patch, backup) { pct ->
                        scope.launch { progressPct = pct }
                    }
                }
                if (updated == targets.size) {
                    statusText = if (updated == 1) "Updated one file." else "Updated $updated files."
                } else {
                    statusText = null
                    errorText = "Updated $updated of ${targets.size} files. Check which files changed before trying again."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                statusText = null
                errorText = "Saving stopped. Check which files changed before trying again."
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
                    "Change dates, locations and camera details for one file or a folder.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                EditorMode.entries.forEach { m ->
                    if (mode == m) {
                        PrimaryButton(m.label, enabled = !isBusy, onClick = { errorText = null }, compact = true)
                    } else {
                        SecondaryButton(m.label, enabled = !isBusy, onClick = { resetSelection(); mode = m }, compact = true)
                    }
                }
            }
        }

        val picker = Modifier.fillMaxWidth()
        SurfaceCard(modifier = if (appState.reduceMotion) picker else picker.animateContentSize()) {
            if (mode == EditorMode.Solo) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    FolderPickerField(
                        label = "Media file",
                        path = soloPath,
                        placeholder = "Select a photo or video (.jpg, .heic, .png, .mp4, .mov)",
                        onPathChange = { if (!isBusy && soloPath != it) { resetSelection(); soloPath = it } },
                        onBrowse = browse@{
                            if (isBusy) return@browse
                            pickMediaFile("Select media file", soloPath)?.let {
                                soloPath = it.absolutePath
                                loadSolo(it)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "Load details",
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
                        onPathChange = { if (!isBusy && batchFolderPath != it) { resetSelection(); batchFolderPath = it } },
                        onBrowse = browse@{
                            if (isBusy) return@browse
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
            if (isBusy) {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                if (progressPct == 0) LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = colors.accent,
                    trackColor = colors.elevated
                ) else LinearProgressIndicator(
                    progress = { progressPct / 100f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = colors.accent,
                    trackColor = colors.elevated
                )
            }
            statusText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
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
                            SecondaryButton("All", enabled = !isBusy, compact = true, onClick = { batchFiles.forEach { selectedBatch[it] = true } })
                            SecondaryButton("None", enabled = !isBusy, compact = true, onClick = { batchFiles.forEach { selectedBatch[it] = false } })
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
                                    .heightIn(min = 44.dp)
                                    .toggleable(value = checked, enabled = !isBusy, role = Role.Checkbox) { selectedBatch[file] = it }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = checked, enabled = !isBusy, onCheckedChange = null, modifier = Modifier.padding(horizontal = 10.dp))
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
                        val label = "Remove GPS coordinates"
                        Column(modifier = Modifier.weight(1f)) {
                            Text(label, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                            Text("Remove embedded GPS coordinates before sharing publicly.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        }
                        Switch(checked = stripGps, enabled = !isBusy, onCheckedChange = { stripGps = it }, modifier = Modifier.semantics { contentDescription = label })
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
                        val label = "Keep backup copies"
                        Column(modifier = Modifier.weight(1f)) {
                            Text(label, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                            Text("Edits are saved to the selected files. When enabled, each original is backed up in the same folder.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        }
                        Switch(checked = keepBackups, enabled = !isBusy, onCheckedChange = { keepBackups = it }, modifier = Modifier.semantics { contentDescription = label })
                    }
                }

                Spacer(Modifier.height(TakeoutSpacing.md))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    SecondaryButton("Clear fields", enabled = !isBusy, onClick = { clearFields(); errorText = null; statusText = null })
                    Spacer(Modifier.width(TakeoutSpacing.sm))
                    val targetCount = if (mode == EditorMode.Solo) 1 else batchFiles.count { selectedBatch[it] == true }
                    PrimaryButton(
                        text = if (mode == EditorMode.Solo) "Apply metadata" else if (targetCount == 1) "Apply to one file" else "Apply to $targetCount files",
                        enabled = !isBusy && (if (mode == EditorMode.Solo) loadedFile != null else targetCount > 0) && appState.activeTaskCount == 0 && appState.activePreparationCount == 0,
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
            modifier = Modifier.fillMaxWidth(),
            accessibleName = label
        )
    }
}
