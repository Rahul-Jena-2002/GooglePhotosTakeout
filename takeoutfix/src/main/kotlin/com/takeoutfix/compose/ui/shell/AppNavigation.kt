package com.takeoutfix.compose.ui.shell

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.takeoutfix.shared.history.RunResultsParser
import com.takeoutfix.shared.theme.AppTheme
import com.takeoutfix.shared.theme.ThemeManager
import com.takeoutfix.updates.PluginCatalogService
import com.takeoutfix.shared.Website
import java.io.File
import java.util.prefs.Preferences
import javax.swing.JFileChooser

enum class WorkspaceRoute(
    val label: String,
    val group: String,
    val icon: ImageVector,
    val shortcutHint: String
) {
    Overview("Overview", "WORKSPACE", Icons.Outlined.Home, "Ctrl+1"),
    Restore("Restore metadata", "WORKSPACE", Icons.Outlined.AutoFixHigh, "Ctrl+2"),
    MetadataEditor("Edit metadata", "WORKSPACE", Icons.Outlined.EditNote, "Ctrl+3"),
    Duplicates("Find duplicates", "WORKSPACE", Icons.Outlined.ContentCopy, "Ctrl+4"),
    Compare("Compare folders", "WORKSPACE", Icons.AutoMirrored.Outlined.CompareArrows, "Ctrl+5"),
    ImageFixer("Image Fixer", "WORKSPACE", Icons.Outlined.BrokenImage, "Ctrl+6"),
    VideoEncoder("Video Encoder", "WORKSPACE", Icons.Outlined.Movie, "Ctrl+7"),
    Operations("Runs", "MANAGEMENT", Icons.Outlined.History, "Ctrl+8"),
    Extensions("Extensions", "MANAGEMENT", Icons.Outlined.Extension, "Ctrl+9"),
    Settings("Settings", "MANAGEMENT", Icons.Outlined.Settings, "Ctrl+,")
}

enum class ThemeMode(val label: String) {
    LIGHT("Light"),
    DARK("Dark"),
    SYSTEM("System default")
}

internal enum class RestorePause { NONE, MANUAL }

// Only controls survive workspace changes. Paths, previews and logs stay with the starting profile.
internal class RestoreControls(val owner: java.nio.file.Path, val startedAsGuest: Boolean) {
    var pause by mutableStateOf(RestorePause.NONE)
}

internal val displayScaleRange = 0.8f..1.5f

private fun safeDisplayScale(scale: Float) =
    if (scale.isFinite()) scale.coerceIn(displayScaleRange) else 1f

class TakeoutAppState internal constructor(private val prefs: Preferences) {
    constructor() : this(Preferences.userNodeForPackage(TakeoutAppState::class.java))

    var currentRoute by mutableStateOf(WorkspaceRoute.Overview)
    var sidebarCollapsed by mutableStateOf(false)
    var commandPaletteOpen by mutableStateOf(false)
    var signInDialogOpen by mutableStateOf(false)
    var otaDialogOpen by mutableStateOf(false)
    var feedbackDialogOpen by mutableStateOf(false)
    var themeMode by mutableStateOf(loadInitialThemeMode())
    var darkTheme by mutableStateOf(ThemeManager.isDark())
    var uiScale by mutableStateOf(safeDisplayScale(prefs.getFloat("uiScale", 1f)))
        private set
    var reduceMotion by mutableStateOf(prefs.getBoolean("reduceMotion", false))
    var compactDensity by mutableStateOf(prefs.getBoolean("compactDensity", false))
    var shareRestoreCounts by mutableStateOf(prefs.getBoolean("shareRestoreCounts", false))
        private set
    var showDiagnostics by mutableStateOf(prefs.getBoolean("showDiagnostics", false))

    var metadataEditorInstalled by mutableStateOf(false)
    var duplicatesInstalled by mutableStateOf(false)
    var compareInstalled by mutableStateOf(false)
    var imageFixerInstalled by mutableStateOf(false)
    var videoEncoderInstalled by mutableStateOf(false)

    var restoreSettingsAvailable by mutableStateOf(true)
    var profileRevision by mutableStateOf(0)

    fun refreshProfile() {
        profileRevision++
    }

    var pendingResumeRun by mutableStateOf<RunResultsParser.ResumableRun?>(null)
    var selectedOperationId by mutableStateOf<String?>(null)

    var activeTaskCount by mutableStateOf(0)
    internal var restoreControls by mutableStateOf<RestoreControls?>(null)
    var activePreparationCount by mutableStateOf(0)
    val canRestartForUpdate: Boolean get() = activeTaskCount == 0 && activePreparationCount == 0
    var statusMessage by mutableStateOf("Ready")

    fun syncPluginsFromCatalog(catalogService: PluginCatalogService) {
        val list = catalogService.getCachedOrDefaultCatalog()
        metadataEditorInstalled = list.firstOrNull { it.id() == "metadata-editor" }?.let { it.installed() && it.enabled() } ?: false
        duplicatesInstalled = list.firstOrNull { it.id() == "duplicate-finder" }?.let { it.installed() && it.enabled() } ?: false
        compareInstalled = list.firstOrNull { it.id() == "folder-compare" }?.let { it.installed() && it.enabled() } ?: false
        imageFixerInstalled = list.firstOrNull { it.id() == "image-fixer" }?.let { it.installed() && it.enabled() } ?: false
        videoEncoderInstalled = list.firstOrNull { it.id() == "video-encoder" }?.let { it.installed() && it.enabled() } ?: false
    }

    private fun loadInitialThemeMode(): ThemeMode {
        val raw = prefs.get("themeMode", null)
        if (raw != null) {
            return runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.SYSTEM)
        }
        return if (ThemeManager.isDark()) ThemeMode.DARK else ThemeMode.LIGHT
    }

    fun toggleTheme() = setTheme(!darkTheme)

    fun setTheme(dark: Boolean) {
        setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dark)
    }

    fun setThemeMode(mode: ThemeMode, systemDark: Boolean = darkTheme) {
        themeMode = mode
        prefs.put("themeMode", mode.name)
        val resolvedDark = when (mode) {
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
            ThemeMode.SYSTEM -> systemDark
        }
        darkTheme = resolvedDark
        ThemeManager.setTheme(if (resolvedDark) AppTheme.TAKEOUTFIX_DARK else AppTheme.TAKEOUTFIX_LIGHT)
    }

    fun syncSystemTheme(systemDark: Boolean) {
        if (themeMode == ThemeMode.SYSTEM && darkTheme != systemDark) {
            darkTheme = systemDark
            ThemeManager.setTheme(if (systemDark) AppTheme.TAKEOUTFIX_DARK else AppTheme.TAKEOUTFIX_LIGHT)
        }
    }

    fun updateReduceMotion(enabled: Boolean) {
        reduceMotion = enabled
        prefs.putBoolean("reduceMotion", enabled)
    }

    fun updateCompactDensity(enabled: Boolean) {
        compactDensity = enabled
        prefs.putBoolean("compactDensity", enabled)
    }

    fun updateShareRestoreCounts(enabled: Boolean) {
        shareRestoreCounts = enabled
        prefs.putBoolean("shareRestoreCounts", enabled)
    }

    fun updateShowDiagnostics(enabled: Boolean) {
        showDiagnostics = enabled
        prefs.putBoolean("showDiagnostics", enabled)
    }

    fun updateUiScale(scale: Float) {
        uiScale = safeDisplayScale(scale)
        prefs.putFloat("uiScale", uiScale)
    }

    fun resetPreferences(systemDark: Boolean) {
        updateReduceMotion(false)
        updateShareRestoreCounts(false)
        updateCompactDensity(false)
        updateShowDiagnostics(false)
        updateUiScale(1.0f)
        setThemeMode(ThemeMode.SYSTEM, systemDark)
        sidebarCollapsed = false
    }

    fun isRouteAvailable(route: WorkspaceRoute): Boolean = when (route) {
        WorkspaceRoute.MetadataEditor -> metadataEditorInstalled
        WorkspaceRoute.Duplicates -> duplicatesInstalled
        WorkspaceRoute.Compare -> compareInstalled
        WorkspaceRoute.ImageFixer -> imageFixerInstalled
        WorkspaceRoute.VideoEncoder -> videoEncoderInstalled
        else -> true
    }
}

fun pickDirectory(title: String, initialPath: String? = null): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isAcceptAllFileFilterUsed = false
        if (!initialPath.isNullOrBlank()) {
            val f = File(initialPath)
            if (f.exists()) currentDirectory = f
        }
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

fun pickMediaFile(title: String, initialPath: String? = null): File? {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.FILES_ONLY
        if (!initialPath.isNullOrBlank()) {
            val f = File(initialPath)
            if (f.exists()) currentDirectory = if (f.isDirectory) f else f.parentFile
        }
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

fun pickZipFiles(title: String): List<File> {
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.FILES_ONLY
        isMultiSelectionEnabled = true
        fileFilter = javax.swing.filechooser.FileNameExtensionFilter("Google Takeout ZIP archives (*.zip)", "zip")
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        chooser.selectedFiles?.toList().orEmpty()
    } else emptyList()
}

const val CANONICAL_WEBSITE = Website.ORIGIN
