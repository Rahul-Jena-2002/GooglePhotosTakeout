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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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

        fun runEncode() {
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

            scope.launch {
                val (ffmpegAvailable, items) = withContext(Dispatchers.IO) {
                    val hasFfmpeg = checkFfmpegAvailable()
                    if (!hasFfmpeg) {
                        return@withContext false to emptyList<VideoEncodeEntry>()
                    }
                    val exts = setOf("mp4", "mov", "avi", "3gp", "wmv", "flv", "mkv", "m4v")
                    val videos = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in exts }.toList()
                    val outDir = File(dir, "_TakeoutFix_EncodedVideos").apply { mkdirs() }
                    val list = mutableListOf<VideoEncodeEntry>()
                    videos.forEachIndexed { idx, file ->
                        val outFile = File(outDir, file.nameWithoutExtension + ".mp4")
                        val ok = encodeVideo(file, outFile, reencode = modeIndex == 1)
                        list.add(VideoEncodeEntry(file.name, if (ok) "Saved -> ${outFile.name}" else "FFmpeg failed", ok))
                        val pct = if (videos.isNotEmpty()) ((idx + 1) * 100) / videos.size else 100
                        scope.launch { progress = pct }
                    }
                    true to list
                }
                if (!ffmpegAvailable) {
                    statusText = "FFmpeg was not found on PATH. Install FFmpeg (free & open-source) to repair or convert videos."
                } else {
                    results = items
                    val okCount = items.count { it.ok }
                    statusText = "Processed ${items.size} video(s): $okCount succeeded."
                }
                isRunning = false
                appState.activeTaskCount = 0
                appState.statusMessage = "Ready"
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
                    "Repairs broken video containers and converts legacy formats (.avi, .3gp, .wmv, .mov) to modern MP4 via FFmpeg.",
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
                        onPathChange = { folderPath = it },
                        onBrowse = { pickDirectory("Select video folder", folderPath)?.let { folderPath = it.absolutePath } },
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = if (isRunning) "Working $progress%" else "Start",
                        enabled = folderPath.isNotBlank() && !isRunning,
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
                        onSelect = { modeIndex = it }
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

private fun checkFfmpegAvailable(): Boolean = try {
    val p = ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start()
    p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
} catch (_: Exception) {
    false
}

private fun encodeVideo(src: File, dst: File, reencode: Boolean): Boolean = try {
    val cmd = if (reencode) {
        listOf("ffmpeg", "-y", "-i", src.absolutePath, "-c:v", "libx264", "-c:a", "aac", "-movflags", "+faststart", dst.absolutePath)
    } else {
        listOf("ffmpeg", "-y", "-i", src.absolutePath, "-c", "copy", "-movflags", "+faststart", dst.absolutePath)
    }
    val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
    p.waitFor(5, TimeUnit.MINUTES) && p.exitValue() == 0
} catch (_: Exception) {
    false
}
