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
import com.takeoutfix.auth.UserController
import com.takeoutfix.auth.UserSyncBridgeService.RestoreSettingsStatus
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.RestoreControls
import com.takeoutfix.compose.ui.shell.RestorePause
import com.takeoutfix.compose.ui.shell.pickDirectory
import com.takeoutfix.compose.ui.shell.pickZipFiles
import com.takeoutfix.restore.PowerManager
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.restore.infrastructure.ExtractionService
import com.takeoutfix.restore.infrastructure.MediaScanner
import com.takeoutfix.restore.infrastructure.MetadataMatcher
import com.takeoutfix.restore.infrastructure.TakeoutZipExtractor
import com.takeoutfix.shared.history.OperationHistoryService
import com.takeoutfix.updates.DesktopSponsorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

private enum class DestinationPreset(val label: String, val hint: String) {
    Standard("Standard", "Balanced defaults"),
    Synology("Synology Photos", "Embed metadata and estimate missing dates"),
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
    userSync: UserSyncBridgeService?,
    completionScope: CoroutineScope,
    sponsorFeed: DesktopSponsorService.DesktopSponsorFeed = DesktopSponsorService.DesktopSponsorFeed.empty(),
    dismissedSponsorKey: String? = null,
    workspaceOwner: java.nio.file.Path? = null,
    onDismissSponsor: (String) -> Unit = {}
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val owner = workspaceOwner ?: remember { UserController.activityDirectory() }
    val logTimeFmt = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }

    var stage by remember { mutableStateOf(0) } // 0=Source, 1=Configure, 2=Review, 3=Restore
    var sourcePath by remember { mutableStateOf("") }
    var selectedZips by remember { mutableStateOf<List<File>>(emptyList()) }
    var unpackedTempDir by remember { mutableStateOf<Path?>(null) }
    var effectiveSourceDir by remember { mutableStateOf<File?>(null) }
    var destinationPath by remember { mutableStateOf("") }

    // Stage 1 scan metrics & dry-run preview
    var isScanning by remember { mutableStateOf(false) }
    var checkingConnection by remember { mutableStateOf(false) }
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
    var useCreationFor1970 by remember { mutableStateOf(false) }
    var estimateMissingDates by remember { mutableStateOf(false) }
    var pairLivePhotos by remember { mutableStateOf(true) }
    var editedPolicy by remember { mutableStateOf(ExtractionService.EditedPolicy.KEEP_BOTH) }
    var zipOutput by remember { mutableStateOf(false) }
    var shutdownAfter by remember { mutableStateOf(false) }

    // Stage 4 live telemetry
    var isRunning by remember { mutableStateOf(false) }
    val controls = appState.restoreControls
    val isPaused = controls != null && controls.pause != RestorePause.NONE
    var isFinished by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<String?>(null) }
    var historyWarning by remember { mutableStateOf(false) }
    var totalsWarning by remember { mutableStateOf(false) }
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
        if (appState.activeTaskCount > 0) {
            appState.pendingResumeRun = null
            return@LaunchedEffect
        }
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
                estimateMissingDates = false
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.KEEP_BOTH
                zipOutput = false
            }
            DestinationPreset.Synology -> {
                estimateMissingDates = true
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.KEEP_BOTH
                zipOutput = false
            }
            DestinationPreset.Apple -> {
                estimateMissingDates = false
                pairLivePhotos = true
                editedPolicy = ExtractionService.EditedPolicy.PREFER_EDITED
                zipOutput = false
            }
            DestinationPreset.Immich -> {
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

    fun checkpointUsage() {
        try {
            userSync?.checkpointCommittedUsage()
            userSync?.syncIfOnline()
        } catch (error: RuntimeException) {
            org.slf4j.LoggerFactory.getLogger("RestoreWorkspace")
                .warn("Could not schedule usage sync: {}", error.javaClass.simpleName)
        }
    }

    fun cleanupTempUnpack() {
        unpackedTempDir?.let { path ->
            TakeoutZipExtractor.deleteRecursively(path)
            unpackedTempDir = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (!isRunning && !isScanning) {
                val temp = unpackedTempDir
                unpackedTempDir = null
                if (temp != null) completionScope.launch(Dispatchers.IO) {
                    TakeoutZipExtractor.deleteRecursively(temp)
                }
            }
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
                    matched.add(PreviewEntry(f.name, json.get().name, "Original folder"))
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
        appState.activePreparationCount++
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val pendingTemp = AtomicReference<Path?>(null)
            var scanFinished = false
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
                    withContext(Dispatchers.IO) {
                        val mediaCheck = MediaScanner().listMediaFiles(dir)
                        if (mediaCheck.isEmpty()) {
                            dir.listFiles { _, name -> name.lowercase().endsWith(".zip") }?.toList().orEmpty()
                        } else emptyList()
                    }
                }

                val targetDir = if (zipsToUnpack.isNotEmpty()) {
                    scanStatusText = "Unpacking ${zipsToUnpack.size} ZIP archive(s)..."
                    val temp = runInterruptible(Dispatchers.IO) {
                        TakeoutZipExtractor().extractAll(zipsToUnpack) { pct ->
                            scope.launch { scanStatusText = "Unpacking ZIP archives ($pct%)..." }
                        }.also { pendingTemp.set(it) }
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
                scanFinished = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                scanError = when (e) {
                    is TakeoutZipExtractor.ArchiveProblem -> e.message
                    is java.util.zip.ZipException -> "Couldn’t read the ZIP. Download a fresh copy and try again."
                    is java.nio.file.AccessDeniedException -> "Check that you have permission to read the selected files and write temporary copies."
                    else -> "Couldn’t scan your export. Check that the files are available and try again."
                }
            } finally {
                if (!scanFinished) {
                    val temp = pendingTemp.getAndSet(null)
                    if (temp != null) withContext(NonCancellable + Dispatchers.IO) {
                        TakeoutZipExtractor.deleteRecursively(temp)
                    }
                    if (unpackedTempDir == temp) unpackedTempDir = null
                }
                isScanning = false
                scanStatusText = null
                appState.activePreparationCount--
            }
        }
    }

    fun launchExtraction(src: File, dst: File) {
        if (appState.activeTaskCount > 0) return
        // Account verification can finish before the sidebar switches workspaces.
        if (owner != UserController.activityDirectory()) {
            scanStatusText = "Your account changed. Choose your files again."
            return
        }

        stage = 3
        isRunning = true
        val run = RestoreControls(owner, !UserController.hasSignedInCredentials())
        appState.restoreControls = run
        isFinished = false
        outcome = null
        historyWarning = false
        totalsWarning = false
        processedCount = 0
        totalCount = scannedMediaCount
        restoredCount = 0
        unmatchedCount = 0
        errorCount = 0
        activityLogs.clear()
        appState.activeTaskCount = 1
        appState.statusMessage = "Restoring metadata..."

        val startedAt = Instant.now()
        val activityOwner = synchronized(UserController::class.java) {
            if (UserController.hasSignedInCredentials()) UserController.activityDirectory() else null
        }
        val usageOwner = synchronized(UserController::class.java) {
            if (UserController.hasSignedInCredentials()) {
                val profile = UserController.getCurrentUserProfile()
                (profile["uid"] ?: profile["googleId"]) as? String
            } else null
        }
        lateinit var listener: ExtractionService.RestorationListener
        listener = object : ExtractionService.RestorationListener {
            override fun onUsageCommitted(files: Long, bytes: Long) {
                userSync?.recordCommittedOutputForOwner(usageOwner, files, bytes)
            }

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
                completionScope.launch {
                    totalCount = total
                    restoredCount = restored
                    unmatchedCount = unmatched
                    errorCount = errors
                }
            }

            override fun onRestoreLogCreated(path: Path) {
                completionScope.launch { lastLogPath = path.toString() }
            }

            override fun onStopped() {
                extractionService.removeRestorationListener(listener)
                completionScope.launch {
                    appState.restoreControls = null
                    isRunning = false
                    isFinished = true
                    outcome = "Stopped"
                    appState.statusMessage = "Restoration stopped"
                    appendLog("WARN", "Restoration stopped")
                    try {
                        withContext(Dispatchers.IO) {
                            checkpointUsage()
                            cleanupTempUnpack()
                        }
                    } finally {
                        appState.activeTaskCount = 0
                    }
                }
            }

            override fun onComplete() {
                extractionService.removeRestorationListener(listener)
                val completedBytes = extractionService.processedBytes
                val dateReviews = extractionService.dateReviewCount
                completionScope.launch {
                    appState.restoreControls = null
                    isRunning = false
                    isFinished = true
                    val completedAt = Instant.now()
                    if (appState.shareRestoreCounts && restoredCount > 0) {
                        com.takeoutfix.network.RestoreCounter.report()
                    }
                    val needsReview = errorCount > 0 || dateReviews > 0
                    outcome = if (needsReview) "Needs review" else "Completed"
                    var historySaveFailed = false
                    var totalsSaveFailed = false
                    var cloudSyncFailed = false
                    val completedScanned = processedCount
                    val completedRestored = restoredCount
                    val completedUnmatched = unmatchedCount
                    val completedErrors = errorCount
                    try {
                        withContext(Dispatchers.IO) {
                            checkpointUsage()
                            statsService.record(restoredCount.toLong(), completedBytes)
                            totalsSaveFailed = statsService.hasPendingSave()
                            try {
                                historyService.recordOperation(
                                    "Google Photos restoration",
                                    if (needsReview) "NEEDS_REVIEW" else "SUCCESS",
                                    startedAt,
                                    completedAt,
                                    restoredCount.toLong(),
                                    completedBytes,
                                    if (needsReview) "Completed with ${errorCount + dateReviews} item(s) needing review." else "Restoration finished. Review the results and restored files.",
                                    lastLogPath
                                )
                            } catch (_: Exception) {
                                historySaveFailed = true
                            } finally {
                                cleanupTempUnpack()
                            }
                            if (activityOwner != null && userSync != null) {
                                cloudSyncFailed = !userSync.pushRecoveryToCloud(activityOwner, completedScanned,
                                    completedRestored, completedUnmatched, completedErrors, completedBytes,
                                    java.time.Duration.between(startedAt, completedAt).toMillis())
                            }
                        }
                        appendLog("INFO", "Restoration finished. Review the results and restored files.")
                        if (historySaveFailed) {
                            historyWarning = true
                            appendLog("WARN", "Your photos were restored, but this run could not be saved in history.")
                        }
                        if (totalsSaveFailed) {
                            totalsWarning = true
                            appendLog("WARN", "Activity totals could not be saved. They may be lost when you close the app.")
                        }
                        if (cloudSyncFailed) appendLog("WARN", "Restore completed, but account history could not be synced.")
                    } finally {
                        appState.activeTaskCount = 0
                        appState.statusMessage = when {
                            historySaveFailed -> "Run history could not be saved"
                            totalsSaveFailed -> "Activity totals could not be saved"
                            else -> "Ready"
                        }
                    }
                }
            }

            override fun onError(t: Throwable) {
                extractionService.removeRestorationListener(listener)
                completionScope.launch {
                    appState.restoreControls = null
                    isRunning = false
                    isFinished = true
                    outcome = "Failed"
                    appState.statusMessage = "Restoration failed"
                    appendLog("ERROR", "Couldn’t finish restoring your files. Check the source and output folders before retrying.")
                    try {
                        withContext(Dispatchers.IO) {
                            checkpointUsage()
                            cleanupTempUnpack()
                        }
                    } finally {
                        appState.activeTaskCount = 0
                    }
                }
            }
        }

        extractionService.addRestorationListener(listener)
        try {
            extractionService.setRestorePolicies(editedPolicy, pairLivePhotos, useCreationFor1970)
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
                false // Keep the source folder structure for every preset.
            )
        } catch (error: RuntimeException) {
            listener.onError(error)
        }
    }

    fun startRestoration() {
        val src = effectiveSourceDir ?: File(sourcePath.trim())
        val dst = File(destinationPath.trim())
        if (!src.isDirectory || destinationPath.isBlank() || checkingConnection || appState.activeTaskCount > 0) return

        if (userSync != null) {
            checkingConnection = true
            scanStatusText = null
            appState.activePreparationCount++
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val status = withContext(Dispatchers.IO) { userSync.checkRestoreSettingsForRun() }
                    appState.restoreSettingsAvailable = status != RestoreSettingsStatus.UNAVAILABLE
                    appState.refreshProfile()
                    when (status) {
                        RestoreSettingsStatus.UNAVAILABLE -> {
                            appState.statusMessage = "Ready"
                        }
                        RestoreSettingsStatus.ACCOUNT_UNAVAILABLE -> {
                            scanStatusText = "TakeoutFix couldn’t verify your account. Check your connection or sign in again."
                            appState.statusMessage = "Account verification unavailable"
                        }
                        RestoreSettingsStatus.READY -> launchExtraction(src, dst)
                    }
                } finally {
                    checkingConnection = false
                    appState.activePreparationCount--
                }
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
        WorkspaceHeading("Restore metadata", "Recover dates and locations from your Takeout export.")
        if (!isRunning && controls != null) {
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                if (controls.owner == UserController.activityDirectory() || controls.startedAsGuest) {
                    Text(if (isPaused) "Restoration paused" else "Restoring your library",
                        style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                    Spacer(Modifier.height(TakeoutSpacing.md))
                    RestoreActions(appState, extractionService, controls)
                } else {
                    Text("A restore is in progress. Sign in to the account that started it to manage it.",
                        style = TakeoutTextStyles.body, color = colors.textPrimary)
                }
            }
            return@Column
        }
        SurfaceCard(modifier = Modifier.fillMaxWidth(), padding = TakeoutSpacing.sm) {
            StepProgressBar(
                steps = listOf("Source", "Configure", "Review", "Restore"),
                currentStepIndex = stage,
                reduceMotion = appState.reduceMotion,
                onSelectStep = { clicked -> if (!isRunning && clicked < 3) stage = clicked }
            )
        }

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
                                .background(colors.accentSoft, com.takeoutfix.compose.theme.ContinuousCardShape)
                                .padding(vertical = TakeoutSpacing.xxl, horizontal = TakeoutSpacing.xl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(colors.card),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = colors.accent, modifier = Modifier.size(26.dp))
                            }
                            Text(
                                "Choose your Google Takeout files",
                                style = TakeoutTextStyles.cardHeading,
                                color = colors.textPrimary
                            )
                            Text(
                                "If your export has several ZIP files, select them together so each photo can be matched with its details.",
                                style = TakeoutTextStyles.secondary,
                                color = colors.textSecondary
                            )
                            Spacer(Modifier.height(TakeoutSpacing.xs))
                            Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                PrimaryButton(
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
                                placeholder = "Enter a folder path",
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
                            placeholder = "Leave blank to create a TakeoutFix_Restored folder",
                            onPathChange = { destinationPath = it },
                            onBrowse = { pickDirectory("Select destination folder", destinationPath)?.let { destinationPath = it.absolutePath } },
                            helperText = "Your restored copies and report will be saved here."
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
                        Text("Photo library", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                        Spacer(Modifier.height(TakeoutSpacing.xs))
                        Text("Choose the library where you’ll use your restored photos.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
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
                            title = "Use the Google Photos creation date for 1970 dates",
                            subtitle = "If a later creation date is available, use it as an estimate. Either way, these files are marked for review.",
                            checked = useCreationFor1970,
                            onCheckedChange = { useCreationFor1970 = it }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        OptionToggleRow(
                            title = "Pair Live Photos & Motion Photos",
                            subtitle = "Give each paired video the same date as its photo.",
                            checked = pairLivePhotos,
                            onCheckedChange = { pairLivePhotos = it }
                        )
                        HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = TakeoutSpacing.sm))
                        OptionToggleRow(
                            title = "Estimate missing dates from filename",
                            subtitle = "Use a date in the file name when the matching JSON file is missing.",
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
                                Text("Edited photos", style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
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
                            Text("Preview changes", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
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
                if (!appState.restoreSettingsAvailable) {
                    Text("TakeoutFix couldn’t check restore settings. Try again in a moment.",
                        style = TakeoutTextStyles.secondary, color = colors.warning)
                } else scanStatusText?.let { msg ->
                    Text(msg, style = TakeoutTextStyles.secondary, color = colors.warning)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SecondaryButton("Back", onClick = { stage = 1 })
                    PrimaryButton(if (checkingConnection) "Checking restore access…" else "Start restoration",
                        enabled = !checkingConnection && appState.activeTaskCount == 0, icon = Icons.Outlined.PlayArrow,
                        onClick = { startRestoration() })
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
                                when (outcome) {
                                    "Stopped" -> "Restoration stopped"
                                    "Failed" -> "Restoration failed"
                                    "Needs review" -> "Restoration needs review"
                                    "Completed" -> "Restoration finished"
                                    else -> if (isPaused) "Restoration paused" else "Restoring your library"
                                },
                                style = TakeoutTextStyles.sectionHeading,
                                color = colors.textPrimary
                            )
                            Text("Google Photos · Metadata restoration", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                        }
                        StatusBadge(
                            text = when {
                                outcome != null -> outcome!!
                                isPaused -> "Paused"
                                else -> "Running"
                            },
                            color = when {
                                outcome == "Failed" -> colors.error
                                outcome == "Stopped" || outcome == "Needs review" -> colors.warning
                                outcome == "Completed" -> colors.success
                                isPaused -> colors.warning
                                else -> colors.accent
                            }
                        )
                    }

                    if (historyWarning) {
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Text("Your photos were restored, but this run could not be saved in history.",
                            style = TakeoutTextStyles.body, color = colors.warning)
                    }
                    if (totalsWarning) {
                        Spacer(Modifier.height(TakeoutSpacing.md))
                        Text("Activity totals could not be saved. They may be lost when you close the app.",
                            style = TakeoutTextStyles.body, color = colors.warning)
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

                if (isFinished && !isRunning) {
                    PartnerTipSection(
                        feed = sponsorFeed,
                        dismissedKey = dismissedSponsorKey,
                        onDismiss = onDismissSponsor,
                        onOpenUrl = { openExternalUrl(it) }
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (isRunning && controls != null) {
                        RestoreActions(appState, extractionService, controls)
                    } else {
                        PrimaryButton(text = "New restoration", onClick = { stage = 0 })
                    }
                }
            }
        }
    }
}

@Composable
private fun RestoreActions(appState: TakeoutAppState, service: ExtractionService, controls: RestoreControls) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
        Spacer(Modifier.weight(1f))
        SecondaryButton(if (controls.pause == RestorePause.NONE) "Pause" else "Resume", onClick = {
            if (controls.pause == RestorePause.NONE) {
                service.pause()
                controls.pause = RestorePause.MANUAL
                appState.statusMessage = "Restoration paused"
            } else {
                service.resume()
                controls.pause = RestorePause.NONE
                appState.statusMessage = "Restoring metadata..."
            }
        })
        SecondaryButton("Cancel restore", onClick = { service.cancel() })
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
