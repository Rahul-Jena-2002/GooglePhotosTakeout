package com.takeoutfix.compose.plugins.imagefixer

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
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.imageio.ImageIO

data class ImageRepairEntry(
    val fileName: String,
    val status: String,
    val healthy: Boolean
)

class ImageFixerPlugin : TakeoutPlugin {
    override val id: String = "image-fixer"

    @Composable
    override fun Content(appState: TakeoutAppState) {
        val colors = LocalTakeoutColors.current
        val scope = rememberCoroutineScope()

        var folderPath by remember { mutableStateOf("") }
        var isRunning by remember { mutableStateOf(false) }
        var progress by remember { mutableStateOf(0) }
        var results by remember { mutableStateOf<List<ImageRepairEntry>>(emptyList()) }
        var statusText by remember { mutableStateOf<String?>(null) }

        fun repairFolder() {
            val dir = File(folderPath.trim())
            if (!dir.isDirectory) {
                statusText = "Select an existing folder containing images."
                return
            }
            isRunning = true
            progress = 0
            statusText = null
            results = emptyList()
            appState.activeTaskCount = 1
            appState.statusMessage = "Scanning & repairing images..."

            scope.launch {
                val scanned = withContext(Dispatchers.IO) {
                    val images = dir.walkTopDown()
                        .filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "bmp") }
                        .toList()
                    val out = mutableListOf<ImageRepairEntry>()
                    val backupDir = File(dir, "_TakeoutFix_ImageBackups")
                    images.forEachIndexed { idx, file ->
                        val entry = repairSingleImage(file, backupDir)
                        out.add(entry)
                        val pct = if (images.isNotEmpty()) ((idx + 1) * 100) / images.size else 100
                        scope.launch { progress = pct }
                    }
                    out
                }
                results = scanned
                val repaired = scanned.count { it.status.startsWith("Repaired") }
                val failed = scanned.count { !it.healthy }
                statusText = "Checked ${scanned.size} image(s): $repaired repaired, $failed unreadable."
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
                Text("Plugins / Image Fixer", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                Text("Image Fixer", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                Text(
                    "Detects corrupted or malformed JPEG/PNG headers that fail metadata writes and rebuilds clean image containers.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
            }

            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                    FolderPickerField(
                        label = "Folder to repair",
                        path = folderPath,
                        placeholder = "Select a folder with photos",
                        onPathChange = { folderPath = it },
                        onBrowse = { pickDirectory("Select photo folder", folderPath)?.let { folderPath = it.absolutePath } },
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = if (isRunning) "Repairing $progress%" else "Scan & repair",
                        enabled = folderPath.isNotBlank() && !isRunning,
                        onClick = { repairFolder() }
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
                                    color = if (item.healthy) colors.success else colors.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun repairSingleImage(file: File, backupDir: File): ImageRepairEntry {
    return try {
        val bytes = file.readBytes()
        val isJpeg = file.extension.lowercase() in setOf("jpg", "jpeg")
        val hasValidEoi = !isJpeg || (bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[bytes.size - 2] == 0xFF.toByte() && bytes[bytes.size - 1] == 0xD9.toByte())
        val img: BufferedImage? = ImageIO.read(file)
        if (img == null) {
            return ImageRepairEntry(file.name, "Corrupted (unreadable)", false)
        }
        if (hasValidEoi) {
            return ImageRepairEntry(file.name, "Healthy", true)
        }
        backupDir.mkdirs()
        Files.copy(file.toPath(), File(backupDir, file.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
        val fmt = if (file.extension.lowercase() == "png") "png" else "jpg"
        ImageIO.write(img, fmt, file)
        ImageRepairEntry(file.name, "Repaired (backup saved)", true)
    } catch (e: Exception) {
        ImageRepairEntry(file.name, "Failed: ${e.javaClass.simpleName}", false)
    }
}
