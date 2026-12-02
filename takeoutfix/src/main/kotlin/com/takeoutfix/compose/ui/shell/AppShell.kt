package com.takeoutfix.compose.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutTheme
import com.takeoutfix.compose.plugins.DynamicPluginHost
import com.takeoutfix.compose.ui.components.AnnouncementBanner
import com.takeoutfix.compose.ui.workspaces.*
import com.takeoutfix.restore.SessionStatsService
import com.takeoutfix.restore.infrastructure.ExtractionService
import com.takeoutfix.shared.history.OperationHistoryService
import com.takeoutfix.updates.*
import org.springframework.context.ConfigurableApplicationContext

@Composable
fun AppShell(
    appState: TakeoutAppState,
    springContext: ConfigurableApplicationContext?
) {
    val extractionService = remember(springContext) {
        runCatching { springContext?.getBean(ExtractionService::class.java) }.getOrNull() ?: ExtractionService()
    }
    val statsService = remember(springContext) {
        runCatching { springContext?.getBean(SessionStatsService::class.java) }.getOrNull() ?: SessionStatsService()
    }
    val updateChecker = remember(springContext) {
        runCatching { springContext?.getBean(UpdateCheckerService::class.java) }.getOrNull() ?: UpdateCheckerService()
    }
    val promotionService = remember(springContext) {
        runCatching { springContext?.getBean(PromotionService::class.java) }.getOrNull() ?: PromotionService()
    }
    val pluginCatalogService = remember(springContext) {
        runCatching { springContext?.getBean(PluginCatalogService::class.java) }.getOrNull() ?: PluginCatalogService()
    }
    val feedbackService = remember(springContext) {
        runCatching { springContext?.getBean(FeedbackService::class.java) }.getOrNull() ?: FeedbackService()
    }
    val userSync = remember(springContext) {
        runCatching { springContext?.getBean(UserSyncBridgeService::class.java) }.getOrNull()
    }
    val historyService = remember { OperationHistoryService() }

    var activePromotion by remember { mutableStateOf<PromotionService.Promotion?>(null) }
    var dismissedPromoMessage by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<UpdateCheckerService.UpdateInfo?>(null) }
    var dismissedUpdateTag by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        appState.syncPluginsFromCatalog(pluginCatalogService)
        promotionService.addListener { opt -> activePromotion = opt.orElse(null) }
        promotionService.fetchAsync()
        updateChecker.addListener { info ->
            if (info.isUpdateAvailable) availableUpdate = info
        }
    }

    LaunchedEffect(userSync) {
        if (userSync != null) {
            while (true) {
                val (online, _) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val net = userSync.checkOnlineConnectivity()
                    val synced = if (net) userSync.firebaseSyncService.syncGlobalSettings() else false
                    net to synced
                }
                appState.isOnline = online
                appState.syncPricingFromProfile()
                kotlinx.coroutines.delay(30_000L)
            }
        }
    }

    val systemDark = isSystemInDarkTheme()
    LaunchedEffect(appState.themeMode, systemDark) {
        appState.syncSystemTheme(systemDark)
    }

    TakeoutTheme(
        darkTheme = if (appState.themeMode == ThemeMode.SYSTEM) systemDark else appState.darkTheme,
        reduceMotion = appState.reduceMotion,
        uiScale = appState.uiScale
    ) {
        val colors = LocalTakeoutColors.current
        Column(modifier = Modifier.fillMaxSize().background(colors.background)) {
            val promo = activePromotion
            val upd = availableUpdate
            if (promo != null && promo.message() != dismissedPromoMessage) {
                AnnouncementBanner(
                    message = promo.message(),
                    actionLabel = "See offer",
                    onAction = { openExternalUrl(promo.fullUrl()) },
                    onDismiss = { dismissedPromoMessage = promo.message() }
                )
            } else if (upd != null && upd.isUpdateAvailable && upd.versionTag != dismissedUpdateTag) {
                AnnouncementBanner(
                    message = "TakeoutFix ${upd.versionTag} is available.",
                    actionLabel = "What's new & update",
                    onAction = { appState.otaDialogOpen = true },
                    onDismiss = { dismissedUpdateTag = upd.versionTag }
                )
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                NavigationSidebar(
                    state = appState,
                    userSync = userSync,
                    onOpenCommandPalette = { appState.commandPaletteOpen = true },
                    onOpenSignIn = {
                        if (userSync?.isSignedIn == true) {
                            appState.currentRoute = WorkspaceRoute.Settings
                        } else {
                            appState.signInDialogOpen = true
                        }
                    }
                )
                VerticalDivider(color = colors.border)
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    AnimatedContent(
                        targetState = appState.currentRoute,
                        transitionSpec = {
                            if (appState.reduceMotion) {
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            } else {
                                (fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 32 }) togetherWith fadeOut(tween(110))
                            }
                        }
                    ) { route ->
                        when (route) {
                            WorkspaceRoute.Overview -> OverviewWorkspace(
                                appState = appState,
                                statsService = statsService,
                                historyService = historyService,
                                onNavigate = { appState.currentRoute = it },
                                onOpenOperation = { id ->
                                    appState.selectedOperationId = id
                                    appState.currentRoute = WorkspaceRoute.Operations
                                }
                            )
                            WorkspaceRoute.Restore -> RestoreWorkspace(
                                appState = appState,
                                extractionService = extractionService,
                                statsService = statsService,
                                historyService = historyService,
                                userSync = userSync
                            )
                            WorkspaceRoute.MetadataEditor -> DynamicPluginHost("metadata-editor", "Edit metadata", appState) { appState.currentRoute = WorkspaceRoute.Extensions }
                            WorkspaceRoute.Duplicates -> DynamicPluginHost("duplicate-finder", "Find duplicates", appState) { appState.currentRoute = WorkspaceRoute.Extensions }
                            WorkspaceRoute.Compare -> DynamicPluginHost("folder-compare", "Compare folders", appState) { appState.currentRoute = WorkspaceRoute.Extensions }
                            WorkspaceRoute.ImageFixer -> DynamicPluginHost("image-fixer", "Image Fixer", appState) { appState.currentRoute = WorkspaceRoute.Extensions }
                            WorkspaceRoute.VideoEncoder -> DynamicPluginHost("video-encoder", "Video Encoder", appState) { appState.currentRoute = WorkspaceRoute.Extensions }
                            WorkspaceRoute.Operations -> OperationsWorkspace(
                                historyService = historyService,
                                initialSelectedId = appState.selectedOperationId,
                                onResumeRun = { run ->
                                    appState.pendingResumeRun = run
                                    appState.currentRoute = WorkspaceRoute.Restore
                                }
                            )
                            WorkspaceRoute.Extensions -> ExtensionsWorkspace(
                                appState = appState,
                                catalogService = pluginCatalogService,
                                userSync = userSync,
                                onNavigate = { appState.currentRoute = it }
                            )
                            WorkspaceRoute.Settings -> SettingsWorkspace(
                                appState = appState,
                                userSync = userSync,
                                updateChecker = updateChecker,
                                onOpenSignIn = { appState.signInDialogOpen = true }
                            )
                        }
                    }
                }
            }
            StatusBar(
                state = appState,
                onTasksClick = { appState.currentRoute = WorkspaceRoute.Operations }
            )
        }

        if (appState.commandPaletteOpen) {
            val commands = listOfNotNull(
                PaletteCommand("Overview", "Go to workspace overview", Icons.Outlined.Home, "Ctrl+1") {
                    appState.currentRoute = WorkspaceRoute.Overview
                },
                PaletteCommand("Restore metadata", "Open 4-stage Takeout restoration workflow", Icons.Outlined.AutoFixHigh, "Ctrl+2") {
                    appState.currentRoute = WorkspaceRoute.Restore
                },
                if (appState.metadataEditorInstalled) {
                    PaletteCommand("Edit metadata", "Inspect and edit EXIF/XMP tags in Solo or Batch mode", Icons.Outlined.EditNote, "Ctrl+3") {
                        appState.currentRoute = WorkspaceRoute.MetadataEditor
                    }
                } else null,
                if (appState.duplicatesInstalled) {
                    PaletteCommand("Find duplicates", "Scan folder for exact SHA-256 duplicates", Icons.Outlined.ContentCopy, "Ctrl+4") {
                        appState.currentRoute = WorkspaceRoute.Duplicates
                    }
                } else null,
                if (appState.compareInstalled) {
                    PaletteCommand("Compare folders", "Compare original and restored archives", Icons.AutoMirrored.Outlined.CompareArrows, "Ctrl+5") {
                        appState.currentRoute = WorkspaceRoute.Compare
                    }
                } else null,
                PaletteCommand("Operations", "Inspect past runs, files, and resume unfinished exports", Icons.Outlined.History, "Ctrl+6") {
                    appState.currentRoute = WorkspaceRoute.Operations
                },
                PaletteCommand("Extensions", "Browse marketplace and manage installed plugins", Icons.Outlined.Extension, "Ctrl+7") {
                    appState.currentRoute = WorkspaceRoute.Extensions
                },
                PaletteCommand("Settings", "Theme, display scale, account, and updates", Icons.Outlined.Settings, "Ctrl+,") {
                    appState.currentRoute = WorkspaceRoute.Settings
                },
                PaletteCommand("Check for updates", "Open software update & What's New dialog", Icons.Outlined.SystemUpdateAlt) {
                    appState.otaDialogOpen = true
                },
                PaletteCommand("Send feedback", "Share suggestions or report an issue", Icons.Outlined.Feedback) {
                    appState.feedbackDialogOpen = true
                },
                PaletteCommand("Toggle theme", "Switch between Dark and Light appearance", Icons.Outlined.DarkMode) {
                    appState.toggleTheme()
                },
                PaletteCommand("Open Website", "Visit takeoutfix.pages.dev", Icons.Outlined.Language) {
                    openExternalUrl(CANONICAL_WEBSITE)
                }
            )
            CommandPalette(
                commands = commands,
                onDismiss = { appState.commandPaletteOpen = false }
            )
        }

        if (appState.signInDialogOpen) {
            SignInDialog(
                userSync = userSync,
                onDismiss = { appState.signInDialogOpen = false }
            )
        }

        if (appState.otaDialogOpen) {
            OtaUpdateDialog(
                initialUpdate = availableUpdate,
                updateChecker = updateChecker,
                onDismiss = { appState.otaDialogOpen = false }
            )
        }

        if (appState.feedbackDialogOpen) {
            FeedbackDialog(
                feedbackService = feedbackService,
                defaultEmail = userSync?.currentEmail ?: "",
                onDismiss = { appState.feedbackDialogOpen = false }
            )
        }
    }
}
