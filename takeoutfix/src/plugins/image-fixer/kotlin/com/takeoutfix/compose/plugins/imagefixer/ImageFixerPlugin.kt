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
import com.takeoutfix.restore.infrastructure.MediaScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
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

        fun changeFolder(path: String) {
            if (isRunning || folderPath == path) return
            folderPath = path
            results = emptyList()
            statusText = null
            progress = 0
        }

        fun repairFolder() {
            if (appState.activeTaskCount > 0 || appState.activePreparationCount > 0) return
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
            appState.statusMessage = "Checking images…"

            scope.launch {
                try {
                    val (output, scanned) = withContext(Dispatchers.IO) {
                        repairImages(dir) { pct -> scope.launch { progress = pct } }
                    }
                    results = scanned
                    val repaired = scanned.count { it.status == "Repaired copy saved" }
                    val failed = scanned.count { !it.healthy }
                    statusText = "Checked ${scanned.size} images. Saved $repaired repaired copies. $failed could not be repaired."
                    if (output != null) statusText += " Output folder: ${output.name}."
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
                Text("Plugins / Image Fixer", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                Text("Image Fixer", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
                Text(
                    "Checks images and saves repaired copies of readable, truncated JPEGs. Repaired copies may lose embedded metadata.",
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
                        onPathChange = ::changeFolder,
                        onBrowse = { if (!isRunning) pickDirectory("Select photo folder", folderPath)?.let { changeFolder(it.absolutePath) } },
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = if (isRunning) "Repairing $progress%" else "Scan & repair",
                        enabled = folderPath.isNotBlank() && !isRunning && appState.activeTaskCount == 0 && appState.activePreparationCount == 0,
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

private fun repairImages(dir: File, onProgress: (Int) -> Unit): Pair<File?, List<ImageRepairEntry>> {
    val outputPrefix = "_TakeoutFix_RepairedImages"
    val extensions = setOf("jpg", "jpeg", "png", "bmp")
    val images = MediaScanner().listMediaFiles(dir).filter { file ->
        file.extension.lowercase() in extensions && file.relativeTo(dir).toPath().none {
            it.toString().startsWith(outputPrefix, ignoreCase = true) ||
                it.toString().equals("_TakeoutFix_ImageBackups", ignoreCase = true) ||
                it.toString().equals("_TakeoutFix_Quarantine", ignoreCase = true)
        }
    }
    val output = lazy { Files.createTempDirectory(dir.toPath(), "$outputPrefix-").toFile() }
    val results = images.mapIndexed { index, file ->
        val relative = file.relativeTo(dir)
        val result = repairSingleImage(file, relative.path) { output.value.resolve(relative) }
        onProgress((index + 1) * 100 / images.size)
        result
    }
    return (if (output.isInitialized()) output.value else null) to results
}

private fun repairSingleImage(file: File, name: String, outputFile: () -> File): ImageRepairEntry {
    return try {
        ImageIO.createImageInputStream(file)?.use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull()
                ?: return ImageRepairEntry(name, "Could not read image", false)
            try {
                var truncatedJpeg = false
                if (reader.formatName.equals("JPEG", ignoreCase = true)) {
                    // Use the decoder warning so a valid JPEG with trailing motion data stays untouched.
                    reader.addIIOReadWarningListener { _, warning ->
                        if (warning == "Truncated File - Missing EOI marker") truncatedJpeg = true
                    }
                }
                reader.setInput(input)
                val image = reader.read(0)
                if (!truncatedJpeg) return ImageRepairEntry(name, "Readable", true)

                val output = outputFile().toPath()
                Files.createDirectories(output.parent)
                val staged = Files.createTempFile(output.parent, "image-", ".partial")
                try {
                    if (!ImageIO.write(image, "jpg", staged.toFile())) throw IOException("JPEG encoder unavailable")
                    Files.move(staged, output)
                } finally {
                    Files.deleteIfExists(staged)
                }
                ImageRepairEntry(name, "Repaired copy saved", true)
            } finally {
                reader.dispose()
            }
        } ?: ImageRepairEntry(name, "Could not read image", false)
    } catch (_: IOException) {
        ImageRepairEntry(name, "Could not read or save image", false)
    } catch (_: RuntimeException) {
        ImageRepairEntry(name, "Could not repair image", false)
    }
}
