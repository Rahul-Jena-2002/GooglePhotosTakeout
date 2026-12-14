package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.StatusBadge
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.shared.util.AppVersion
import com.takeoutfix.updates.UpdateCheckerService
import com.takeoutfix.updates.UpdateDownloader
import com.takeoutfix.updates.UpdateInstaller
import com.takeoutfix.updates.UpdateVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess

internal class VerifiedUpdate private constructor(val info: UpdateCheckerService.UpdateInfo, val file: File) {
    private val modifiedAt = file.lastModified()

    fun matches(candidate: UpdateCheckerService.UpdateInfo?): Boolean =
        candidate?.isUpdateAvailable == true && candidate.versionTag == info.versionTag &&
            candidate.sha256 == info.sha256 && candidate.downloadUrl == info.downloadUrl &&
            candidate.sizeBytes == info.sizeBytes && file.isFile && file.length() == info.sizeBytes &&
            file.lastModified() == modifiedAt

    companion object {
        fun verify(info: UpdateCheckerService.UpdateInfo, file: File): VerifiedUpdate? =
            if (info.isUpdateAvailable && info.sizeBytes > 0 && file.isFile && file.length() == info.sizeBytes &&
                UpdateInstaller.supportsPackage(file) && UpdateVerifier.verifyFile(file, info.sha256)) VerifiedUpdate(info, file) else null
    }
}

@Composable
internal fun OtaUpdateDialog(
    updateInfo: UpdateCheckerService.UpdateInfo?,
    onChecked: (UpdateCheckerService.UpdateInfo) -> Unit,
    verified: VerifiedUpdate?,
    onVerified: (VerifiedUpdate?) -> Unit,
    updateChecker: UpdateCheckerService,
    visible: Boolean = true,
    autoDownload: Boolean = true,
    canRestart: () -> Boolean = { true },
    restart: (VerifiedUpdate) -> Unit = { update ->
        UpdateInstaller.launchPackage(update.file, update.info.sha256)
        exitProcess(0)
    },
    onDismiss: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val downloader = remember { UpdateDownloader() }

    DisposableEffect(downloader) { onDispose { downloader.cancel() } }
    var isChecking by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var installing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val currentUpdate by rememberUpdatedState(updateInfo)
    var automaticallyAttempted by remember { mutableStateOf<UpdateCheckerService.UpdateInfo?>(null) }

    fun checkNow() {
        isChecking = true
        errorText = null
        statusText = "Checking for updates..."
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { updateChecker.checkForUpdates() }
                if (info == null) {
                    statusText = null
                    errorText = "Could not check for updates. Try again when online."
                } else {
                    onChecked(info)
                    statusText = if (info.isUpdateAvailable) null else "You are running the latest version."
                }
            } finally {
                isChecking = false
            }
        }
    }

    fun startDownload(info: UpdateCheckerService.UpdateInfo) {
        if (isDownloading) return
        if (info.downloadUrl.isNullOrBlank()) {
            openExternalUrl(info.htmlUrl)
            return
        }
        downloadProgress = 0f
        isDownloading = true
        errorText = null
        statusText = "Downloading ${info.versionTag}..."
        val fileName = info.downloadUrl.substringAfterLast('/').ifBlank { "TakeoutFix-Update.exe" }
        downloader.downloadAsync(
            info.downloadUrl,
            fileName,
            info.sizeBytes,
            UpdateDownloader.DownloadProgressListener { bytesRead, totalBytes, fraction, speedMbPerSec ->
                scope.launch {
                    if (isDownloading && currentUpdate == info && totalBytes > 0) {
                        downloadProgress = fraction.toFloat().coerceIn(0f, 1f)
                        statusText = String.format("Downloading %s / %s (%.1f MB/s)", formatBytes(bytesRead), formatBytes(totalBytes), speedMbPerSec)
                    }
                }
            }
        ).whenComplete { file, err ->
            scope.launch {
                if (err != null || file == null) {
                    isDownloading = false
                    statusText = null
                    errorText = "Couldn’t download the update. Check your connection and try again."
                    return@launch
                }
                val prepared = withContext(Dispatchers.IO) { VerifiedUpdate.verify(info, file) }
                if (currentUpdate != info) {
                    file.delete()
                    isDownloading = false
                    return@launch
                }
                if (prepared == null) {
                    file.delete()
                    isDownloading = false
                    statusText = null
                    errorText = "Installer verification failed. Please download directly from GitHub Releases."
                    return@launch
                }
                isDownloading = false
                onVerified(prepared)
                downloadProgress = 1f
                statusText = null
            }
        }
    }

    LaunchedEffect(updateInfo, isDownloading) {
        if (autoDownload && !isDownloading && updateInfo != automaticallyAttempted && updateInfo?.isUpdateAvailable == true && !updateInfo.downloadUrl.isNullOrBlank() && verified?.matches(updateInfo) != true) {
            automaticallyAttempted = updateInfo
            startDownload(updateInfo)
        }
    }

    // File changes do not trigger recomposition. Monitor only a staged installer,
    // leaving the full digest check to the restart action.
    LaunchedEffect(verified) {
        val staged = verified ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            while (staged.matches(staged.info)) delay(2_000)
        }
        onVerified(null)
        statusText = null
        errorText = "The installer changed or was removed. Download the update again."
    }

    if (!visible) return

    Dialog(onDismissRequest = {
        onDismiss()
    }) {
        val info = updateInfo
        val ready = verified?.takeIf { it.matches(info) }
        SurfaceCard(modifier = Modifier.width(520.dp), padding = TakeoutSpacing.xl) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    if (info != null && info.isUpdateAvailable) "What's New in ${info.versionTag}" else "Software Updates",
                    style = TakeoutTextStyles.sectionHeading,
                    color = colors.textPrimary
                )
                StatusBadge("Current v${AppVersion.getVersion()}", colors.accent)
            }
            Spacer(Modifier.height(TakeoutSpacing.md))

            if (info != null && info.isUpdateAvailable) {
                SurfaceCard(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 240.dp),
                    elevated = true
                ) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            info.releaseNotes?.takeIf { it.isNotBlank() } ?: info.releaseName ?: "A new release is available.",
                            style = TakeoutTextStyles.body,
                            color = colors.textPrimary
                        )
                    }
                }
            } else {
                Text(
                    if (info == null) "Check for a newer version of TakeoutFix." else "Installed version is up to date.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
            }

            if (isDownloading) {
                Spacer(Modifier.height(TakeoutSpacing.md))
                LinearProgressIndicator(
                    progress = { downloadProgress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = colors.accent,
                    trackColor = colors.elevated
                )
            }

            (statusText ?: if (ready != null && errorText == null) "Verified and ready to install." else null)?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            }
            errorText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }

            if (ready != null) {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text("TakeoutFix will close and open the installer. The installed Windows app will reopen after a successful update.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            }
            if (ready != null && !canRestart()) {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text("Wait for the current restore to finish before updating.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            }

            Spacer(Modifier.height(TakeoutSpacing.xl))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SecondaryButton(
                    text = if (isChecking) "Checking..." else "Check again",
                    enabled = !isChecking && !isDownloading && !installing,
                    onClick = { checkNow() }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    SecondaryButton("Close", onClick = {
                        onDismiss()
                    })
                    if (!isChecking && !isDownloading && ready != null) {
                        PrimaryButton(
                            text = "Restart to update",
                            enabled = !installing && canRestart(),
                            icon = Icons.Outlined.RestartAlt,
                            onClick = {
                                installing = true
                                scope.launch {
                                    try {
                                        val valid = withContext(Dispatchers.IO) {
                                            ready.matches(info) && UpdateVerifier.verifyFile(ready.file, ready.info.sha256)
                                        }
                                        if (currentUpdate != info) return@launch
                                        if (valid && !canRestart()) {
                                            errorText = "Wait for the current restore to finish before updating."
                                        } else if (valid) {
                                            restart(ready)
                                        } else {
                                            onVerified(null)
                                            statusText = null
                                            errorText = "Installer verification failed. Download the update again."
                                        }
                                    } catch (_: java.io.IOException) {
                                        statusText = null
                                        errorText = "Couldn’t open the installer. Try again or download the update from GitHub Releases."
                                    } finally {
                                        installing = false
                                    }
                                }
                            }
                        )
                    } else if (info != null && info.isUpdateAvailable) {
                        PrimaryButton(
                            text = if (isDownloading) "Downloading..." else "Download update",
                            enabled = !isDownloading && !isChecking,
                            icon = Icons.Outlined.Download,
                            onClick = { startDownload(info) }
                        )
                    }
                }
            }
        }
    }
}
