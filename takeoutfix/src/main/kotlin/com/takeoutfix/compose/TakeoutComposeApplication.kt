package com.takeoutfix.compose

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.toArgb
import com.formdev.flatlaf.FlatDarkLaf
import com.formdev.flatlaf.FlatLightLaf
import com.formdev.flatlaf.ui.FlatNativeWindowsLibrary as Windows
import com.formdev.flatlaf.util.SystemInfo
import com.takeoutfix.compose.theme.DarkTakeoutColors
import com.takeoutfix.compose.theme.LightTakeoutColors
import javax.swing.SwingUtilities
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.takeoutfix.TakeoutFxApplication
import com.takeoutfix.compose.ui.shell.CANONICAL_WEBSITE
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import com.takeoutfix.compose.ui.workspaces.openExternalUrl
import com.takeoutfix.shared.util.AppVersion
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import java.awt.Dimension

fun main() {
    val springContext: ConfigurableApplicationContext = SpringApplicationBuilder(TakeoutFxApplication::class.java)
        .web(WebApplicationType.NONE)
        .headless(false)
        .run()

    application {
        val appState = remember { TakeoutAppState() }
        val windowState = rememberWindowState(
            width = 1280.dp,
            height = 820.dp,
            position = WindowPosition(Alignment.Center)
        )
        Window(
            onCloseRequest = {
                springContext.close()
                exitApplication()
            },
            state = windowState,
            icon = com.takeoutfix.compose.ui.shell.takeoutLogo,
            title = "TakeoutFix ${AppVersion.getVersion()}",
            onPreviewKeyEvent = { event ->
                if (event.type == KeyEventType.KeyDown && (event.isCtrlPressed || event.isMetaPressed)) {
                    when (event.key) {
                        Key.K -> { appState.commandPaletteOpen = !appState.commandPaletteOpen; true }
                        Key.One -> { appState.currentRoute = WorkspaceRoute.Overview; true }
                        Key.Two -> { appState.currentRoute = WorkspaceRoute.Restore; true }
                        Key.Three -> { if (appState.metadataEditorInstalled) appState.currentRoute = WorkspaceRoute.MetadataEditor; true }
                        Key.Four -> { if (appState.duplicatesInstalled) appState.currentRoute = WorkspaceRoute.Duplicates; true }
                        Key.Five -> { if (appState.compareInstalled) appState.currentRoute = WorkspaceRoute.Compare; true }
                        Key.Six -> { appState.currentRoute = WorkspaceRoute.Operations; true }
                        Key.Seven -> { appState.currentRoute = WorkspaceRoute.Extensions; true }
                        Key.Comma -> { appState.currentRoute = WorkspaceRoute.Settings; true }
                        else -> false
                    }
                } else false
            }
        ) {
            window.minimumSize = Dimension(960, 640)

            MenuBar {
                Menu("File") {
                    Item("New Restoration", shortcut = KeyShortcut(Key.Two, ctrl = true)) {
                        appState.currentRoute = WorkspaceRoute.Restore
                    }
                    Item("Command Palette", shortcut = KeyShortcut(Key.K, ctrl = true)) {
                        appState.commandPaletteOpen = true
                    }
                    Separator()
                    Item("Exit") {
                        springContext.close()
                        exitApplication()
                    }
                }
                Menu("Workspace") {
                    WorkspaceRoute.entries.filter { appState.isRouteAvailable(it) }.forEach { route ->
                        Item(route.label) { appState.currentRoute = route }
                    }
                }
                Menu("View") {
                    Item(if (appState.darkTheme) "Switch to Light Theme" else "Switch to Dark Theme") {
                        appState.toggleTheme()
                    }
                    Item(if (appState.sidebarCollapsed) "Expand Sidebar" else "Collapse Sidebar") {
                        appState.sidebarCollapsed = !appState.sidebarCollapsed
                    }
                    Separator()
                    Item("Display Scale: 100% (Default)") { appState.updateUiScale(1.0f) }
                    Item("Display Scale: 115% (Large)") { appState.updateUiScale(1.15f) }
                    Item("Display Scale: 130% (Extra Large)") { appState.updateUiScale(1.3f) }
                }
                Menu("Help") {
                    Item("TakeoutFix Website") { openExternalUrl(CANONICAL_WEBSITE) }
                    Item("Guides & Documentation") { openExternalUrl("$CANONICAL_WEBSITE/guides") }
                    Item("Support") { openExternalUrl("$CANONICAL_WEBSITE/support") }
                    Separator()
                    Item("Privacy Policy") { openExternalUrl("$CANONICAL_WEBSITE/privacy") }
                    Item("Terms of Service") { openExternalUrl("$CANONICAL_WEBSITE/terms") }
                    Separator()
                    Item("Send Feedback...") { appState.feedbackDialogOpen = true }
                    Item("Check for Updates...") { appState.otaDialogOpen = true }
                }
            }

            if (SystemInfo.isWindows) {
                val dark = appState.darkTheme
                LaunchedEffect(window, dark) {
                    // The native handle is available only after Compose attaches the window.
                    while (!window.isDisplayable) withFrameNanos { }
                    applyWindowTheme(window, dark)
                }
            }
            TakeoutFixRoot(springContext = springContext, appState = appState)
        }
    }
}

internal fun applyWindowTheme(window: javax.swing.JFrame, dark: Boolean) {
    val colors = if (dark) DarkTakeoutColors else LightTakeoutColors
    val background = java.awt.Color(colors.sidebar.toArgb())
    if (dark) FlatDarkLaf.setup() else FlatLightLaf.setup()
    window.jMenuBar?.let { bar ->
        SwingUtilities.updateComponentTreeUI(bar)
        bar.isOpaque = true
        bar.background = background
        bar.revalidate()
        bar.repaint()
    }
    if (Windows.isLoaded()) {
        val handle = Windows.getHWND(window)
        Windows.dwmSetWindowAttributeBOOL(handle, Windows.DWMWA_USE_IMMERSIVE_DARK_MODE, dark)
        Windows.dwmSetWindowAttributeCOLORREF(handle, Windows.DWMWA_CAPTION_COLOR, background)
        Windows.dwmSetWindowAttributeCOLORREF(handle, Windows.DWMWA_TEXT_COLOR, java.awt.Color(colors.textPrimary.toArgb()))
    }
}
