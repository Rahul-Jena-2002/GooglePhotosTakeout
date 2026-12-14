package com.takeoutfix.compose.ui.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.takeoutfix.compose.theme.ContinuousCardShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.takeoutfix.auth.UserSyncBridgeService
import com.takeoutfix.auth.UserSyncBridgeService.RestoreSettingsStatus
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
    val restoreCompletionScope = rememberCoroutineScope()
    val extractionService = remember(springContext) {
        runCatching { springContext?.getBean(ExtractionService::class.java) }.getOrNull() ?: ExtractionService()
    }
    val updateChecker = remember(springContext) {
        runCatching { springContext?.getBean(UpdateCheckerService::class.java) }.getOrNull() ?: UpdateCheckerService()
    }
    val desktopSponsorService = remember(springContext) {
        runCatching { springContext?.getBean(DesktopSponsorService::class.java) }.getOrNull() ?: DesktopSponsorService()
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
    var activityDirectory by remember { mutableStateOf(com.takeoutfix.auth.UserController.activityDirectory()) }
    DisposableEffect(userSync) {
        val listener = java.util.function.Consumer<Map<String, Any>> {
            val owner = com.takeoutfix.auth.UserController.activityDirectory()
            if (owner != activityDirectory) {
                appState.selectedOperationId = null
                appState.pendingResumeRun = null
                activityDirectory = owner
            }
            appState.refreshProfile()
        }
        userSync?.addListener(listener)
        onDispose { userSync?.removeListener(listener) }
    }
    val historyService = remember(activityDirectory) {
        OperationHistoryService(activityDirectory.resolve("operations_history.json").toFile())
    }
    val statsService = remember(historyService) {
        SessionStatsService(activityDirectory.resolve("totals.json").toFile(), historyService)
    }

    var availableUpdate by remember { mutableStateOf<UpdateCheckerService.UpdateInfo?>(null) }
    var verifiedUpdate by remember { mutableStateOf<VerifiedUpdate?>(null) }
    var dismissedUpdateTag by remember { mutableStateOf<String?>(null) }
    var sponsorFeed by remember { mutableStateOf(DesktopSponsorService.DesktopSponsorFeed.empty()) }
    var dismissedSponsorKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        appState.syncPluginsFromCatalog(pluginCatalogService)
        desktopSponsorService.addListener { feed -> sponsorFeed = feed }
        desktopSponsorService.startPeriodicRefresh()

    }

    fun acceptUpdate(info: UpdateCheckerService.UpdateInfo) {
        if (verifiedUpdate?.matches(info) != true) verifiedUpdate = null
        availableUpdate = info
    }

    LaunchedEffect(updateChecker) {
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { updateChecker.checkForUpdates() }
        if (result != null && availableUpdate == null) acceptUpdate(result)
    }

    LaunchedEffect(userSync) {
        if (userSync != null) {
            userSync.verifyStartupSession(null)
            while (true) {
                val status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    userSync.checkRestoreSettings()
                }
                appState.restoreSettingsAvailable = status != RestoreSettingsStatus.UNAVAILABLE
                appState.refreshProfile()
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
            val upd = availableUpdate
            val ready = verifiedUpdate?.matches(upd) == true
            if (ready && upd != null && upd.versionTag != dismissedUpdateTag) {
                AnnouncementBanner(
                    message = "TakeoutFix ${upd.versionTag} is ready to install.",
                    actionLabel = "Restart to update…",
                    onAction = { appState.otaDialogOpen = true },
                    onDismiss = { dismissedUpdateTag = upd.versionTag }
                )
            } else if (upd != null && upd.isUpdateAvailable && upd.versionTag != dismissedUpdateTag) {
                AnnouncementBanner(
                    message = "TakeoutFix ${upd.versionTag} is available.",
                    actionLabel = "What's new & update",
                    onAction = { appState.otaDialogOpen = true },
                    onDismiss = { dismissedUpdateTag = upd.versionTag }
                )
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth().background(colors.sidebar)) {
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
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .background(colors.background)
                ) {
                    key(activityDirectory) {
                        val ease = remember { CubicBezierEasing(0.30f, 0.08f, 0.28f, 1f) }
                        val glide = tween<Float>(if (appState.reduceMotion) 0 else 260, easing = ease)
                        AnimatedContent(
                            targetState = appState.currentRoute,
                            transitionSpec = { fadeIn(glide) togetherWith fadeOut(glide) }
                        ) { route ->
                            val offset by transition.animateFloat(
                                transitionSpec = { glide }, label = "Workspace offset"
                            ) { phase ->
                                when (phase) {
                                    EnterExitState.PreEnter -> 8f
                                    EnterExitState.Visible -> 0f
                                    EnterExitState.PostExit -> -8f
                                }
                            }
                            Box(Modifier.fillMaxSize().graphicsLayer {
                                translationY = if (appState.reduceMotion) 0f else offset.dp.toPx()
                            }) {
                                when (route) {
                                    WorkspaceRoute.Overview -> OverviewWorkspace(
                                        appState = appState,
                                        statsService = statsService,
                                        historyService = historyService,
                                        sponsorFeed = sponsorFeed,
                                        dismissedSponsorKey = dismissedSponsorKey,
                                        onDismissSponsor = { dismissedSponsorKey = it },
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
                                        userSync = userSync,
                                        completionScope = restoreCompletionScope,
                                        workspaceOwner = activityDirectory,
                                        sponsorFeed = sponsorFeed,
                                        dismissedSponsorKey = dismissedSponsorKey,
                                        onDismissSponsor = { dismissedSponsorKey = it }
                                    )
                                    WorkspaceRoute.MetadataEditor -> DynamicPluginHost("metadata-editor", "Edit metadata", appState, pluginCatalogService) { appState.currentRoute = WorkspaceRoute.Extensions }
                                    WorkspaceRoute.Duplicates -> DynamicPluginHost("duplicate-finder", "Find duplicates", appState, pluginCatalogService) { appState.currentRoute = WorkspaceRoute.Extensions }
                                    WorkspaceRoute.Compare -> DynamicPluginHost("folder-compare", "Compare folders", appState, pluginCatalogService) { appState.currentRoute = WorkspaceRoute.Extensions }
                                    WorkspaceRoute.ImageFixer -> DynamicPluginHost("image-fixer", "Image Fixer", appState, pluginCatalogService) { appState.currentRoute = WorkspaceRoute.Extensions }
                                    WorkspaceRoute.VideoEncoder -> DynamicPluginHost("video-encoder", "Video Encoder", appState, pluginCatalogService) { appState.currentRoute = WorkspaceRoute.Extensions }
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
                PaletteCommand("Runs", "See past restores or continue an unfinished one", Icons.Outlined.History, "Ctrl+6") {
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

        OtaUpdateDialog(
                updateInfo = availableUpdate,
                onChecked = ::acceptUpdate,
                verified = verifiedUpdate,
                onVerified = { prepared ->
                    verifiedUpdate = prepared?.takeIf { it.matches(availableUpdate) }
                    if (verifiedUpdate != null) dismissedUpdateTag = null
                },
                updateChecker = updateChecker,
                visible = appState.otaDialogOpen,
                canRestart = { appState.canRestartForUpdate },
                onDismiss = { appState.otaDialogOpen = false }
            )

        if (appState.feedbackDialogOpen) {
            FeedbackDialog(
                feedbackService = feedbackService,
                defaultEmail = userSync?.currentEmail ?: "",
                owner = activityDirectory,
                onDismiss = { appState.feedbackDialogOpen = false }
            )
        }
    }
}
