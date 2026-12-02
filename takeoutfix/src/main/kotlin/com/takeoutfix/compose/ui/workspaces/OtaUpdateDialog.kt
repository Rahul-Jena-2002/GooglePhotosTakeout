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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess

@Composable
fun OtaUpdateDialog(
    initialUpdate: UpdateCheckerService.UpdateInfo?,
    updateChecker: UpdateCheckerService,
    onDismiss: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()
    val downloader = remember { UpdateDownloader() }

    var updateInfo by remember(initialUpdate) { mutableStateOf(initialUpdate ?: updateChecker.latestUpdate) }
    var isChecking by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var downloadedFile by remember { mutableStateOf<File?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun checkNow() {
        isChecking = true
        errorText = null
        statusText = "Checking for updates..."
        updateChecker.addListener { info ->
            scope.launch {
                isChecking = false
                updateInfo = info
                statusText = if (info.isUpdateAvailable) null else "You are running the latest version."
            }
        }
        updateChecker.checkForUpdates()
    }

    fun startDownload(info: UpdateCheckerService.UpdateInfo) {
        if (info.downloadUrl.isNullOrBlank()) {
            openExternalUrl(info.htmlUrl)
            return
        }
        isDownloading = true
        errorText = null
        statusText = "Downloading ${info.versionTag}..."
        val fileName = info.downloadUrl.substringAfterLast('/').ifBlank { "TakeoutFix-Update.exe" }
        downloader.downloadAsync(
            info.downloadUrl,
            fileName,
            info.sizeBytes,
            UpdateDownloader.DownloadProgressListener { bytesRead, totalBytes, percentage, speedMbPerSec ->
                scope.launch {
                    if (totalBytes > 0) {
                        downloadProgress = (percentage.toFloat() / 100f).coerceIn(0f, 1f)
                        statusText = String.format("Downloading %s / %s (%.1f MB/s)", formatBytes(bytesRead), formatBytes(totalBytes), speedMbPerSec)
                    }
                }
            }
        ).whenComplete { file, err ->
            scope.launch {
                isDownloading = false
                if (err != null || file == null) {
                    errorText = err?.message ?: "Could not download update."
                    return@launch
                }
                if (!withContext(Dispatchers.IO) { UpdateVerifier.verifyFile(file, info.sha256) }) {
                    errorText = "Installer checksum verification failed. Please download directly from GitHub Releases."
                    return@launch
                }
                downloadedFile = file
                downloadProgress = 1f
                statusText = "Verified and ready to install."
            }
        }
    }

    Dialog(onDismissRequest = {
        if (isDownloading) downloader.cancel()
        onDismiss()
    }) {
        val info = updateInfo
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
                            info.releaseNotes?.takeIf { it.isNotBlank() } ?: info.releaseName ?: "New release ready to install.",
                            style = TakeoutTextStyles.body,
                            color = colors.textPrimary
                        )
                    }
                }
            } else {
                Text(
                    statusText ?: "You are on the latest version of TakeoutFix.",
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

            statusText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
            }
            errorText?.let {
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Text(it, style = TakeoutTextStyles.secondary, color = colors.error)
            }

            Spacer(Modifier.height(TakeoutSpacing.xl))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SecondaryButton(
                    text = if (isChecking) "Checking..." else "Check again",
                    enabled = !isChecking && !isDownloading,
                    onClick = { checkNow() }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    SecondaryButton("Close", onClick = {
                        if (isDownloading) downloader.cancel()
                        onDismiss()
                    })
                    if (downloadedFile != null) {
                        PrimaryButton(
                            text = "Install & Restart",
                            icon = Icons.Outlined.RestartAlt,
                            onClick = {
                                runCatching {
                                    UpdateInstaller.launchAndExit(downloadedFile)
                                    exitProcess(0)
                                }.onFailure { errorText = it.message ?: "Failed to launch installer." }
                            }
                        )
                    } else if (info != null && info.isUpdateAvailable) {
                        PrimaryButton(
                            text = if (isDownloading) "Downloading..." else "Download update",
                            enabled = !isDownloading,
                            icon = Icons.Outlined.Download,
                            onClick = { startDownload(info) }
                        )
                    }
                }
            }
        }
    }
}
