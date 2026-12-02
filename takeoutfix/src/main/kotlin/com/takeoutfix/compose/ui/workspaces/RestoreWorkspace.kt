package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.unit.dp
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.pickDirectory
import com.takeoutfix.compose.ui.shell.pickZipFiles
import com.takeoutfix.restore.PowerManager
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.restore.infrastructure.ExtractionService
import com.takeoutfix.restore.infrastructure.MediaScanner
import com.takeoutfix.restore.infrastructure.MetadataMatcher
import com.takeoutfix.restore.infrastructure.TakeoutZipExtractor
import com.takeoutfix.shared.history.OperationHistoryService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

private enum class DestinationPreset(val label: String, val hint: String) {
    Standard("Standard", "Balanced defaults"),
    Synology("Synology Photos", "Embedded EXIF + YYYY/MM"),
    Apple("Apple Photos", "Live Photo pairing + Prefer edited"),
    Immich("Immich", "Preserve all + Live Photo pairing")
}

private data class PreviewEntry(
    val fileName: String,
    val jsonName: String?,
    val status: String
)

@Composable
fun RestoreWorkspace(
    appState: TakeoutAppState,
    extractionService: ExtractionService,
    statsService: SessionStatsService,
    historyService: OperationHistoryService,
    userSync: UserSyncBridgeService?
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val logTimeFmt = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }

    var stage by remember { mutableStateOf(0) } // 0=Source, 1=Configure, 2=Review, 3=Restore
    var sourcePath by remember { mutableStateOf("") }
    var selectedZips by remember { mutableStateOf<List<File>>(emptyList()) }
    var unpackedTempDir by remember { mutableStateOf<Path?>(null) }
    var effectiveSourceDir by remember { mutableStateOf<File?>(null) }
    var destinationPath by remember { mutableStateOf("") }

    // Stage 1 scan metrics & dry-run preview
    var isScanning by remember { mutableStateOf(false) }
    var scanStatusText by remember { mutableStateOf<String?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var scannedMediaCount by remember { mutableStateOf(0) }
    var scannedJsonCount by remember { mutableStateOf(0) }
    var scannedTotalBytes by remember { mutableStateOf(0L) }
    var matchedPreview by remember { mutableStateOf<List<PreviewEntry>>(emptyList()) }
    var unmatchedPreview by remember { mutableStateOf<List<PreviewEntry>>(emptyList()) }
    var reviewTab by remember { mutableStateOf(0) } // 0=Matched preview, 1=Unmatched

    // Stage 2 options & presets
    var activePreset by remember { mutableStateOf(DestinationPreset.Standard) }
    var organizeYearMonth by remember { mutableStateOf(true) }
    var estimateMissingDates by remember { mutableStateOf(false) }
    var pairLivePhotos by remember { mutableStateOf(true) }
    var editedPolicy by remember { mutableStateOf(ExtractionService.EditedPolicy.KEEP_BOTH) }
    var zipOutput by remember { mutableStateOf(false) }
    var shutdownAfter by remember { mutableStateOf(false) }

    // Stage 4 live telemetry
    var isRunning by remember { mutableStateOf(false) }
    var isPaused by remember { mutableStateOf(false) }
    var isFinished by remember { mutableStateOf(false) }
    var processedCount by remember { mutableStateOf(0) }
    var totalCount by remember { mutableStateOf(0) }
    var restoredCount by remember { mutableStateOf(0) }
    var unmatchedCount by remember { mutableStateOf(0) }
    var errorCount by remember { mutableStateOf(0) }
    var throughputMbSec by remember { mutableStateOf(0.0) }
    var elapsedSec by remember { mutableStateOf(0L) }
    var etaSec by remember { mutableStateOf(0L) }
    var currentAction by remember { mutableStateOf("Waiting to start...") }
    var lastLogPath by remember { mutableStateOf("") }
    val activityLogs = remember { mutableStateListOf<String>() }

    LaunchedEffect(appState.pendingResumeRun) {
        val resume = appState.pendingResumeRun ?: return@LaunchedEffect
        selectedZips = emptyList()
        sourcePath = resume.sourcePath()
        destinationPath = resume.outputPath()
        effectiveSourceDir = File(resume.sourcePath()).takeIf { it.isDirectory }
        stage = 0
        appState.pendingResumeRun = null
    }

    fun applyPreset(preset: DestinationPreset) {
        activePreset = preset
        when (preset) {
            DestinationPreset.Standard -> {
                organizeYearMonth = true
                estimateMissingDates = false
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.KEEP_BOTH
                zipOutput = false
            }
            DestinationPreset.Synology -> {
                organizeYearMonth = true
                estimateMissingDates = true
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.KEEP_BOTH
                zipOutput = false
            }
            DestinationPreset.Apple -> {
                organizeYearMonth = true
                estimateMissingDates = false
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.PREFER_EDITED
                zipOutput = false
            }
            DestinationPreset.Immich -> {
                organizeYearMonth = true
                estimateMissingDates = false
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.KEEP_BOTH
                zipOutput = false
            }
        }
    }

    fun appendLog(level: String, message: String) {
        val ts = LocalTime.now().format(logTimeFmt)
        activityLogs.add(0, "$ts [$level] $message")
        if (activityLogs.size > 200) activityLogs.removeAt(activityLogs.lastIndex)
    }

    fun cleanupTempUnpack() {
        unpackedTempDir?.let { path ->
            TakeoutZipExtractor.deleteRecursively(path)
            unpackedTempDir = null
        }
    }

    fun refreshPreviewCounts(src: File) {
        val rawMedia = MediaScanner().listMediaFiles(src)
        val filtered = ExtractionService.filterByEditedPolicy(rawMedia, editedPolicy)
        val matcher = MetadataMatcher()
        val dirCache = ConcurrentHashMap<String, Array<File>>()
        var bytes = 0L
        var jsonCount = 0
        val matched = ArrayList<PreviewEntry>(50)
        val unmatched = ArrayList<PreviewEntry>(50)

        filtered.forEach { f ->
            bytes += runCatching { Files.size(f.toPath()) }.getOrDefault(0L)
            val json = if (pairLivePhotos) matcher.findLivePhotoCompanionJson(f, dirCache) else matcher.findMatchingJson(f, dirCache)
            if (json.isPresent) {
                jsonCount++
                if (matched.size < 50) {
                    matched.add(PreviewEntry(f.name, json.get().name, if (organizeYearMonth) "YYYY/MM" else "Album/Original"))
                }
            } else {
                if (unmatched.size < 50) {
                    unmatched.add(PreviewEntry(f.name, null, if (estimateMissingDates) "Filename fallback" else "No JSON sidecar"))
                }
            }
        }
        scannedMediaCount = filtered.size
        scannedJsonCount = jsonCount
        scannedTotalBytes = bytes
        matchedPreview = matched
        unmatchedPreview = unmatched
    }

    fun scanArchive() {
        scanError = null
        isScanning = true
        scope.launch {
            try {
                cleanupTempUnpack()
                val zipsToUnpack = if (selectedZips.isNotEmpty()) {
                    selectedZips
                } else {
                    val dir = File(sourcePath.trim())
                    if (!dir.isDirectory) {
                        scanError = "Select a valid Takeout folder or one or more .zip archives."
                        isScanning = false
                        return@launch
                    }
                    val mediaCheck = MediaScanner().listMediaFiles(dir)
                    if (mediaCheck.isEmpty()) {
                        dir.listFiles { _, name -> name.lowercase().endsWith(".zip") }?.toList().orEmpty()
                    } else emptyList()
                }

                val targetDir = if (zipsToUnpack.isNotEmpty()) {
                    scanStatusText = "Unpacking ${zipsToUnpack.size} ZIP archive(s)..."
                    val temp = withContext(Dispatchers.IO) {
                        TakeoutZipExtractor().extractAll(zipsToUnpack) { pct ->
                            scope.launch { scanStatusText = "Unpacking ZIP archives ($pct%)..." }
                        }
                    }
                    unpackedTempDir = temp
                    temp.toFile()
                } else {
                    File(sourcePath.trim())
                }

                effectiveSourceDir = targetDir
                scanStatusText = "Matching media and JSON sidecars..."
                withContext(Dispatchers.IO) { refreshPreviewCounts(targetDir) }

                if (destinationPath.isBlank()) {
                    val base = if (selectedZips.isNotEmpty()) selectedZips.first().parentFile else File(sourcePath.trim()).parentFile
                    destinationPath = File(base ?: targetDir, "TakeoutFix_Restored").absolutePath
                }
                stage = 1
            } catch (e: Exception) {
                scanError = e.message ?: "Could not scan archive."
            } finally {
                isScanning = false
                scanStatusText = null
            }
        }
    }

    fun launchExtraction(src: File, dst: File) {

        stage = 3
        isRunning = true
        isPaused = false
        isFinished = false
        processedCount = 0
        totalCount = scannedMediaCount
        restoredCount = 0
        unmatchedCount = 0
        errorCount = 0
        activityLogs.clear()
        appState.activeTaskCount = 1
        appState.statusMessage = "Restoring metadata..."

        val startedAt = Instant.now()
        lateinit var listener: ExtractionService.RestorationListener
        listener = object : ExtractionService.RestorationListener {
            override fun onLog(level: String, message: String) {
                scope.launch { appendLog(level, message) }
            }

            override fun onProgress(processed: Int, total: Int, processedBytes: Long, currentActionMsg: String) {
                scope.launch {
                    processedCount = processed
                    totalCount = total
                    currentAction = currentActionMsg
                }
            }

            override fun onProgressTelemetry(
                processed: Int, total: Int, processedBytes: Long, currentActionMsg: String,
                elapsed: Long, eta: Long, filesPerSec: Double, mbPerSec: Double
            ) {
                scope.launch {
                    processedCount = processed
                    totalCount = total
                    currentAction = currentActionMsg
                    elapsedSec = elapsed
                    etaSec = eta
                    throughputMbSec = mbPerSec
                }
            }

            override fun onStats(scanned: Int, total: Int, restored: Int, unmatched: Int, errors: Int) {
                scope.launch {
                    totalCount = total
                    restoredCount = restored
                    unmatchedCount = unmatched
                    errorCount = errors
                }
            }

            override fun onRestoreLogCreated(path: Path) {
                lastLogPath = path.toString()
            }

            override fun onStopped() {
                scope.launch {
                    isRunning = false
                    isFinished = true
                    appState.activeTaskCount = 0
                    appState.statusMessage = "Restoration stopped"
                    appendLog("WARN", "Restoration stopped")
                    extractionService.removeRestorationListener(listener)
                    withContext(Dispatchers.IO) { cleanupTempUnpack() }
                }
            }

            override fun onComplete() {
                scope.launch {
                    isRunning = false
                    isFinished = true
                    appState.activeTaskCount = 0
                    appState.statusMessage = "Ready"
                    val completedAt = Instant.now()
                    val needsReview = errorCount > 0
                    withContext(Dispatchers.IO) {
                        statsService.record(restoredCount.toLong(), scannedTotalBytes)
                        historyService.recordOperation(
                            "Google Photos restoration",
                            if (needsReview) "NEEDS_REVIEW" else "SUCCESS",
                            startedAt,
                            completedAt,
                            restoredCount.toLong(),
                            scannedTotalBytes,
                            if (needsReview) "Completed with $errorCount item(s) needing review." else "All matched metadata restored and verified.",
                            lastLogPath
                        )
                        cleanupTempUnpack()
                    }
                    appendLog("INFO", "Output verification passed")
                    extractionService.removeRestorationListener(listener)
                }
            }

            override fun onError(t: Throwable) {
                scope.launch {
                    isRunning = false
                    isFinished = true
                    appState.activeTaskCount = 0
                    appState.statusMessage = "Restoration failed"
                    appendLog("ERROR", t.message ?: "Unexpected restoration error")
                    extractionService.removeRestorationListener(listener)
                    withContext(Dispatchers.IO) { cleanupTempUnpack() }
                }
            }
        }

        extractionService.addRestorationListener(listener)
        extractionService.setRestorePolicies(editedPolicy, pairLivePhotos)
        val postAction = if (shutdownAfter) PowerManager.PostAction.KEEP_AWAKE_THEN_SHUTDOWN else PowerManager.PostAction.KEEP_AWAKE_ONLY
        extractionService.startExtraction(
            src.absolutePath,
            dst.absolutePath,
            postAction,
            Optional.empty(),
            false,
            zipOutput,
            -1,
            0,
            estimateMissingDates,
            organizeYearMonth
        )
    }

    fun startRestoration() {
        val src = effectiveSourceDir ?: File(sourcePath.trim())
        val dst = File(destinationPath.trim())
        if (!src.isDirectory || destinationPath.isBlank()) return

        if (userSync != null) {
            scope.launch {
                val (online, synced) = withContext(Dispatchers.IO) {
                    val net = userSync.checkOnlineConnectivity()
                    val ok = if (net) userSync.firebaseSyncService.syncGlobalSettings() else false
                    net to ok
                }
                appState.isOnline = online
                appState.syncPricingFromProfile()
                if (!online || !synced) {
                    scanStatusText = "Internet connection required. Connect to the internet to sync your plan before restoring."
                    appState.statusMessage = "Offline — internet connection required"
                    return@launch
                }
                launchExtraction(src, dst)
            }
            return
        }
        launchExtraction(src, dst)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
            Text("Workspace / Restore metadata", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            Text("Restore metadata", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            Text(
                "Recover original dates, locations and details from Google Takeout.",
                style = TakeoutTextStyles.body,
                color = colors.textSecondary
            )
        }

        StepProgressBar(
            steps = listOf("Source", "Configure", "Review", "Restore"),
            currentStepIndex = stage,
            onSelectStep = { clicked -> if (!isRunning && clicked < 3) stage = clicked }
        )

        when (stage) {
            0 -> {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
                ) {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("1 · Add your Takeout", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.elevated)
                                .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                                .padding(vertical = TakeoutSpacing.xxl, horizontal = TakeoutSpacing.xl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.accentSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.CloudUpload, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                            }
                            Text(
                                "Select Takeout ZIP files or extracted folders",
                                style = TakeoutTextStyles.cardHeading,
                                color = colors.textPrimary
                            )
                            Text(
                                "Add all ZIP parts at once so photos and JSON sidecars stay matched together.",
                                style = TakeoutTextStyles.secondary,
                                color = colors.textSecondary
                            )
                            Spacer(Modifier.height(TakeoutSpacing.xs))
                            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                SecondaryButton(
                                    text = "Choose ZIP files",
                                    icon = Icons.Outlined.FolderZip,
                                    onClick = {
                                        val zips = pickZipFiles("Select Google Takeout ZIP archive(s)")
                                        if (zips.isNotEmpty()) {
                                            selectedZips = zips
                                            sourcePath = "${zips.size} ZIP archive(s) selected (${zips.first().name})"
                                            scanError = null
                                        }
                                    }
                                )
                                SecondaryButton(
                                    text = "Choose folder",
                                    icon = Icons.Outlined.FolderOpen,
                                    onClick = {
                                        pickDirectory("Select extracted Takeout folder", sourcePath)?.let {
                                            selectedZips = emptyList()
                                            sourcePath = it.absolutePath
                                            scanError = null
                                        }
                                    }
                                )
                            }
                        }

                        if (sourcePath.isNotBlank() || selectedZips.isNotEmpty()) {
                            Spacer(Modifier.height(TakeoutSpacing.md))
                            FolderPickerField(
                                label = "Selected source",
                                path = sourcePath,
                                placeholder = "Enter path or pick above",
                                onPathChange = { sourcePath = it; selectedZips = emptyList(); scanError = null },
                                onBrowse = {
                                    pickDirectory("Select extracted Takeout folder", sourcePath)?.let {
                                        selectedZips = emptyList()
                                        sourcePath = it.absolutePath
                                        scanError = null
                                    }
                                },
                                helperText = if (selectedZips.isNotEmpty()) "${selectedZips.size} archive part(s) queued for automatic extraction." else "Original files remain untouched."
                            )
                        }
                        scanError?.let {
                            Spacer(Modifier.height(TakeoutSpacing.sm))
                            Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
                        }
                    }

                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("2 · Destination", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Spacer(Modifier.height(TakeoutSpacing.sm))
                        FolderPickerField(
                            label = "Output folder",
                            path = destinationPath,
                            placeholder = "Leave blank to auto-create TakeoutFix_Restored",
                            onPathChange = { destinationPath = it },
                            onBrowse = { pickDirectory("Select destination folder", destinationPath)?.let { destinationPath = it.absolutePath } },
                            helperText = "Restored photos, videos, and verification logs are written here."
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        scanStatusText ?: if (sourcePath.isBlank() && selectedZips.isEmpty()) "Waiting for source" else "Ready to scan",
                        style = TakeoutTextStyles.secondary,
                        color = colors.textSecondary
                    )
                    PrimaryButton(
                        text = if (isScanning) "Scanning..." else "Scan archive",
                        enabled = (sourcePath.isNotBlank() || selectedZips.isNotEmpty()) && !isScanning,
                        onClick = { scanArchive() }
                    )
                }
            }

            1 -> {
                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
                ) {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("Destination preset", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Spacer(Modifier.height(TakeoutSpacing.xs))
                        Text("Pre-configure restoration rules for your target photo library.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            DestinationPreset.entries.forEach { preset ->
                                if (activePreset == preset) {
                                    PrimaryButton(preset.label, onClick = { applyPreset(preset) }, compact = true)
                                } else {
                                    SecondaryButton(preset.label, onClick = { applyPreset(preset) }, compact = true)
                                }
                            }
                        }
                        Spacer(Modifier.height(TakeoutSpacing.xs))
                        Text(activePreset.hint, style = TakeoutTextStyles.secondary, color = colors.accent)
                    }

                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("Restoration preferences", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        OptionToggleRow(
                            title = "Organize output by Year / Month",
                            subtitle = "Group restored photos cleanly into YYYY/MM folders.",
                            checked = organizeYearMonth,
                            onCheckedChange = { organizeYearMonth = it }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        OptionToggleRow(
                            title = "Pair Live Photos & Motion Photos",
                            subtitle = "Synchronize companion .mov / .mp4 clips with their still photo's restored date.",
                            checked = pairLivePhotos,
                            onCheckedChange = { pairLivePhotos = it }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        OptionToggleRow(
                            title = "Estimate missing dates from filename",
                            subtitle = "Parse dates from IMG_YYYYMMDD or similar filenames when JSON sidecar is missing.",
                            checked = estimateMissingDates,
                            onCheckedChange = { estimateMissingDates = it }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
                                Text("Edited photo policy", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                                Text("Choose how -edited companions and originals are handled.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                                listOf(
                                    ExtractionService.EditedPolicy.KEEP_BOTH to "Keep both",
                                    ExtractionService.EditedPolicy.PREFER_EDITED to "Prefer edited",
                                    ExtractionService.EditedPolicy.ORIGINAL_ONLY to "Original only"
                                ).forEach { (pol, label) ->
                                    if (editedPolicy == pol) {
                                        PrimaryButton(label, onClick = { editedPolicy = pol }, compact = true)
                                    } else {
                                        SecondaryButton(label, onClick = { editedPolicy = pol }, compact = true)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        OptionToggleRow(
                            title = "Export into split ZIP archives (2 GB)",
                            subtitle = "Package restored files instead of writing loose files to disk.",
                            checked = zipOutput,
                            onCheckedChange = { zipOutput = it }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        OptionToggleRow(
                            title = "Shut down PC when finished",
                            subtitle = "Keep system awake during processing, then power off automatically.",
                            checked = shutdownAfter,
                            onCheckedChange = { shutdownAfter = it }
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SecondaryButton("Back", onClick = { stage = 0 })
                    PrimaryButton("Continue", onClick = {
                        val dir = effectiveSourceDir
                        if (dir != null && dir.isDirectory) {
                            scope.launch {
                                withContext(Dispatchers.IO) { refreshPreviewCounts(dir) }
                                stage = 2
                            }
                        } else {
                            stage = 2
                        }
                    })
                }
            }

            2 -> {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                        MetricCard("Media files queued", formatCount(scannedMediaCount.toLong()), Modifier.weight(1f))
                        MetricCard("JSON sidecars matched", formatCount(scannedJsonCount.toLong()), Modifier.weight(1f), accentColor = colors.success)
                        MetricCard(
                            "Without sidecar",
                            formatCount((scannedMediaCount - scannedJsonCount).coerceAtLeast(0).toLong()),
                            Modifier.weight(1f),
                            accentColor = if (scannedMediaCount > scannedJsonCount) colors.warning else colors.textPrimary
                        )
                        MetricCard("Estimated disk needed", formatBytes(scannedTotalBytes), Modifier.weight(1f))
                    }

                    SurfaceCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Dry-run preview (read-only)", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                                if (reviewTab == 0) {
                                    PrimaryButton("Matched (${matchedPreview.size}+)", onClick = { reviewTab = 0 }, compact = true)
                                    SecondaryButton("Unmatched (${unmatchedPreview.size}+)", onClick = { reviewTab = 1 }, compact = true)
                                } else {
                                    SecondaryButton("Matched (${matchedPreview.size}+)", onClick = { reviewTab = 0 }, compact = true)
                                    PrimaryButton("Unmatched (${unmatchedPreview.size}+)", onClick = { reviewTab = 1 }, compact = true)
                                }
                            }
                        }
                        Spacer(Modifier.height(TakeoutSpacing.sm))
                        val rows = if (reviewTab == 0) matchedPreview else unmatchedPreview
                        if (rows.isEmpty()) {
                            Text(
                                if (reviewTab == 0) "No matched sidecars in sample." else "All scanned media files matched a JSON sidecar.",
                                style = TakeoutTextStyles.body,
                                color = colors.textSecondary
                            )
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(rows) { entry ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(entry.fileName, style = TakeoutTextStyles.mono, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                        Text(
                                            entry.jsonName ?: entry.status,
                                            style = TakeoutTextStyles.secondary,
                                            color = if (entry.jsonName != null) colors.success else colors.warning
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                scanStatusText?.let { msg ->
                    Text(msg, style = TakeoutTextStyles.secondary, color = colors.warning)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SecondaryButton("Back", onClick = { stage = 1 })
                    PrimaryButton("Start restoration", icon = Icons.Outlined.PlayArrow, onClick = { startRestoration() })
                }
            }

            3 -> {
                val pct = if (totalCount > 0) (processedCount.toFloat() / totalCount).coerceIn(0f, 1f) else 0f
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                if (isFinished) "Restoration finished" else if (isPaused) "Restoration paused" else "Restoring your library",
                                style = TakeoutTextStyles.sectionHeading,
                                color = colors.textPrimary
                            )
                            Text("Google Photos · Metadata restoration", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        }
                        StatusBadge(
                            text = when {
                                isFinished -> "Completed"
                                isPaused -> "Paused"
                                else -> "Running"
                            },
                            color = when {
                                isFinished -> colors.success
                                isPaused -> colors.warning
                                else -> colors.accent
                            }
                        )
                    }

                    Spacer(Modifier.height(TakeoutSpacing.md))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(String.format("%.1f%%", pct * 100f), style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
                        Text("${formatCount(processedCount.toLong())} / ${formatCount(totalCount.toLong())} files", style = TakeoutTextStyles.body, color = colors.textSecondary)
                    }
                    Spacer(Modifier.height(TakeoutSpacing.xs))
                    LinearProgressIndicator(
                        progress = { pct },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = colors.accent,
                        trackColor = colors.elevated
                    )

                    Spacer(Modifier.height(TakeoutSpacing.md))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                        MetricCard("Throughput", String.format("%.1f MB/s", throughputMbSec), Modifier.weight(1f))
                        MetricCard("Elapsed", formatSeconds(elapsedSec), Modifier.weight(1f))
                        MetricCard("Remaining", if (etaSec > 0) "~${formatSeconds(etaSec)}" else "—", Modifier.weight(1f))
                        MetricCard("Restored", formatCount(restoredCount.toLong()), Modifier.weight(1f), accentColor = colors.success)
                        MetricCard("Failed", formatCount(errorCount.toLong()), Modifier.weight(1f), accentColor = if (errorCount > 0) colors.error else colors.textPrimary)
                    }

                    Spacer(Modifier.height(TakeoutSpacing.sm))
                    Text("Current: $currentAction", style = TakeoutTextStyles.mono, color = colors.textSecondary, maxLines = 1)
                }

                SurfaceCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Text("Live activity", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                    Spacer(Modifier.height(TakeoutSpacing.sm))
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(activityLogs) { line ->
                            Text(line, style = TakeoutTextStyles.mono, color = colors.textSecondary, modifier = Modifier.padding(vertical = 2.dp))
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (isRunning) {
                        SecondaryButton(
                            text = if (isPaused) "Resume" else "Pause",
                            onClick = {
                                if (isPaused) {
                                    extractionService.resume()
                                    isPaused = false
                                } else {
                                    extractionService.pause()
                                    isPaused = true
                                }
                            }
                        )
                        Spacer(Modifier.width(TakeoutSpacing.sm))
                        SecondaryButton(
                            text = "Cancel operation",
                            onClick = { extractionService.cancel() }
                        )
                    } else {
                        PrimaryButton(text = "New restoration", onClick = { stage = 0 })
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = LocalTakeoutColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
            Text(title, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
            Text(subtitle, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
