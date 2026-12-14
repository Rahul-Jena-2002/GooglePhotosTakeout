package com.takeoutfix.compose.plugins.videoencoder

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.takeoutfix.compose.plugins.TakeoutPlugin
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.*
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.pickDirectory
import com.takeoutfix.restore.infrastructure.MediaScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

data class VideoEncodeEntry(
    val fileName: String,
    val status: String,
    val ok: Boolean
)

class VideoEncoderPlugin : TakeoutPlugin {
    override val id: String = "video-encoder"

    @Composable
    override fun Content(appState: TakeoutAppState) {
        val colors = LocalTakeoutColors.current
        val scope = rememberCoroutineScope()

        var folderPath by remember { mutableStateOf("") }
        var modeIndex by remember { mutableStateOf(0) } // 0 = Repair container (-c copy), 1 = Convert to MP4 (H.264)
        var isRunning by remember { mutableStateOf(false) }
        var progress by remember { mutableStateOf(0) }
        var results by remember { mutableStateOf<List<VideoEncodeEntry>>(emptyList()) }
        var statusText by remember { mutableStateOf<String?>(null) }

        fun changeFolder(path: String) {
            if (isRunning || folderPath == path) return
            folderPath = path
            results = emptyList()
            statusText = null
            progress = 0
        }

        fun runEncode() {
            if (appState.activeTaskCount > 0 || appState.activePreparationCount > 0) return
            val dir = File(folderPath.trim())
            if (!dir.isDirectory) {
                statusText = "Select an existing folder containing videos."
                return
            }
            isRunning = true
            progress = 0
            statusText = null
            results = emptyList()
            appState.activeTaskCount = 1
            appState.statusMessage = "Encoding videos..."

            val reencode = modeIndex == 1
            scope.launch {
                try {
                    val batch = withContext(Dispatchers.IO) {
                        if (!checkFfmpegAvailable()) null else encodeBatch(dir, reencode) { pct ->
                            scope.launch { progress = pct }
                        }
                    }
                    if (batch == null) {
                        statusText = "FFmpeg could not start. Check that it is installed and available on your system path."
                    } else {
                        val (output, items) = batch
                        results = items
                        val saved = items.count { it.ok }
                        statusText = if (output == null) "No supported videos found."
                        else "Saved $saved of ${items.size} videos to ${output.name}."
                    }
                } catch (_: IOException) {
                    statusText = "Could not save the batch. Check free space and folder permissions."
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    statusText = "Couldn’t finish. Check folder access and choose a folder without linked files."
                } finally {
                    isRunning = false
                    appState.activeTaskCount = 0
                    appState.statusMessage = "Ready"
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                Text("Plugins / Video Encoder", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                Text("Video Encoder", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                Text(
                    "Save a playable MP4 copy of each video. Originals stay in place. Requires FFmpeg.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
            }

            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    FolderPickerField(
                        label = "Video folder",
                        path = folderPath,
                        placeholder = "Select a folder with videos",
                        onPathChange = ::changeFolder,
                        onBrowse = { if (!isRunning) pickDirectory("Select video folder", folderPath)?.let { changeFolder(it.absolutePath) } },
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = if (isRunning) "Working $progress%" else "Start",
                        enabled = folderPath.isNotBlank() && !isRunning && appState.activeTaskCount == 0 && appState.activePreparationCount == 0,
                        onClick = { runEncode() }
                    )
                }
                Spacer(Modifier.height(TakeoutSpacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Mode", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                    SegmentedTabs(
                        options = listOf("Repair container (Fast)", "Convert to MP4 (H.264)"),
                        selectedIndex = modeIndex,
                        onSelect = {
                            if (!isRunning && modeIndex != it) {
                                modeIndex = it
                                results = emptyList()
                                statusText = null
                            }
                        }
                    )
                }
                if (isRunning) {
                    Spacer(Modifier.height(TakeoutSpacing.sm))
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = colors.accent,
                        trackColor = colors.elevated
                    )
                }
                statusText?.let {
                    Spacer(Modifier.height(TakeoutSpacing.sm))
                    Text(it, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
            }

            if (results.isNotEmpty()) {
                SurfaceCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
                        items(results) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(item.fileName, style = TakeoutTextStyles.mono, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                Text(
                                    item.status,
                                    style = TakeoutTextStyles.secondary,
                                    color = if (item.ok) colors.success else colors.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun encodeBatch(dir: File, reencode: Boolean, onProgress: (Int) -> Unit): Pair<File?, List<VideoEncodeEntry>> {
    val outputPrefix = "_TakeoutFix_EncodedVideos"
    val extensions = setOf("mp4", "mov", "avi", "3gp", "wmv", "flv", "mkv", "m4v")
    val videos = MediaScanner().listMediaFiles(dir).filter { file ->
        file.extension.lowercase() in extensions && file.relativeTo(dir).toPath().none {
            it.toString().startsWith(outputPrefix, ignoreCase = true) ||
                it.toString().equals("_TakeoutFix_Quarantine", ignoreCase = true)
        }
    }
    if (videos.isEmpty()) return null to emptyList()

    val output = Files.createTempDirectory(dir.toPath(), "$outputPrefix-").toFile()
    val entries = videos.mapIndexed { index, file ->
        var destination = File(output, "${file.nameWithoutExtension}.mp4")
        var suffix = 2
        while (destination.exists()) {
            destination = File(output, "${file.nameWithoutExtension} ($suffix).mp4")
            suffix++
        }
        val ok = encodeVideo(file, destination, reencode)
        onProgress((index + 1) * 100 / videos.size)
        VideoEncodeEntry(file.relativeTo(dir).path, if (ok) "Saved ${destination.name}" else "FFmpeg failed", ok)
    }
    return output to entries
}

private fun checkFfmpegAvailable(): Boolean = try {
    runFfmpeg(listOf("ffmpeg", "-version"), 5)
} catch (_: IOException) {
    false
}

private fun encodeVideo(src: File, dst: File, reencode: Boolean): Boolean {
    val codec = if (reencode) {
        listOf("-c:v", "libx264", "-c:a", "aac")
    } else {
        listOf("-c", "copy")
    }
    // Keep playlist and network inputs out of local video processing.
    val staging = Files.createTempDirectory(dst.parentFile.toPath(), ".encoding-")
    val partial = staging.resolve("copy.mp4")
    try {
        val command = listOf("ffmpeg", "-nostdin", "-n", "-protocol_whitelist", "file",
            "-format_whitelist", "mov,mp4,m4a,3gp,3g2,mj2,avi,asf,flv,matroska,webm,m4v",
            "-i", src.absolutePath) + codec + listOf("-movflags", "+faststart", partial.toString())
        if (!runFfmpeg(command, 300)) return false
        Files.move(partial, dst.toPath())
        return true
    } finally {
        Files.deleteIfExists(partial)
        Files.deleteIfExists(staging)
    }
}

private fun runFfmpeg(command: List<String>, timeoutSeconds: Long): Boolean {
    val process = ProcessBuilder(command).redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    try {
        return process.waitFor(timeoutSeconds, TimeUnit.SECONDS) && process.exitValue() == 0
    } finally {
        if (process.isAlive) process.destroyForcibly().waitFor()
    }
}
