package com.takeoutfix.compose.ui.workspaces

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.takeoutfix.compose.plugins.DynamicPluginLoader
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SecondaryButton
import com.takeoutfix.compose.ui.components.StatusBadge
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import com.takeoutfix.updates.PluginCatalogService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

@Composable
fun ExtensionsWorkspace(
    appState: TakeoutAppState,
    catalogService: PluginCatalogService,
    onNavigate: (WorkspaceRoute) -> Unit
) {
    val colors = LocalTakeoutColors.current
    val scope = rememberCoroutineScope()

    var plugins by remember { mutableStateOf(catalogService.getCachedOrDefaultCatalog()) }
    var isRefreshing by remember { mutableStateOf(true) }
    var installingId by remember { mutableStateOf<String?>(null) }
    var installProgress by remember { mutableStateOf(0) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun reloadLocal() {
        plugins = catalogService.getCachedOrDefaultCatalog()
        appState.syncPluginsFromCatalog(catalogService)
    }

    fun install(plugin: PluginCatalogService.PluginDescriptor) {
        if (installingId != null) return
        installingId = plugin.id()
        installProgress = 0
        errorText = null
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) {
                    DynamicPluginLoader.unload(plugin.id())
                    catalogService.installPlugin(plugin) { pct -> scope.launch { installProgress = pct } }
                }
                reloadLocal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorText = "Couldn’t install this extension. Please try again."
            } finally {
                installingId = null
            }
        }
    }

    fun refreshMarketplace() {
        isRefreshing = true
        errorText = null
        scope.launch {
            plugins = withContext(Dispatchers.IO) { catalogService.fetchCatalog() }
            appState.syncPluginsFromCatalog(catalogService)
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) {
        refreshMarketplace()
    }

    fun routeForKey(key: String): WorkspaceRoute? = when (key.lowercase()) {
        "restore" -> WorkspaceRoute.Restore
        "metadata-editor" -> WorkspaceRoute.MetadataEditor
        "duplicates" -> WorkspaceRoute.Duplicates
        "compare" -> WorkspaceRoute.Compare
        "image-fixer" -> WorkspaceRoute.ImageFixer
        "video-encoder" -> WorkspaceRoute.VideoEncoder
        else -> null
    }

    val installed = plugins.filter { !it.core() && it.installed() }
    val marketplace = plugins.filter { !it.core() && !it.installed() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(TakeoutDimens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xl)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.xs)) {
            Text("Plugins", style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            Text(
                "Repair, edit, deduplicate, and compare your photo archives with modular tools.",
                style = TakeoutTextStyles.body,
                color = colors.textSecondary
            )
            errorText?.let { Text(it, style = TakeoutTextStyles.secondary, color = colors.error) }
        }

        // Installed section
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
            Text("Installed (${installed.size})", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
            if (installed.isEmpty()) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text("No optional plugins installed.", style = TakeoutTextStyles.body, color = colors.textSecondary)
                }
            } else {
                installed.forEach { plugin ->
                    val target = routeForKey(plugin.routeKey())
                    val installing = installingId == plugin.id()
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = TakeoutSpacing.md)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                    Text(plugin.name(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                                    StatusBadge(plugin.badge().ifBlank { "v${plugin.version()}" }, if (plugin.core()) colors.accent else colors.success)
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(plugin.description(), style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                                if (!plugin.core()) {
                                    Switch(
                                        checked = plugin.enabled(),
                                        enabled = !installing,
                                        onCheckedChange = { enabled ->
                                            catalogService.setEnabled(plugin.id(), enabled)
                                            reloadLocal()
                                        }
                                    )
                                }
                                if (target != null && plugin.enabled()) {
                                    SecondaryButton("Open", compact = true, enabled = !installing, onClick = { onNavigate(target) })
                                }
                                if (!plugin.core()) {
                                    SecondaryButton("Uninstall", compact = true, enabled = !installing, onClick = {
                                        DynamicPluginLoader.unload(plugin.id())
                                        catalogService.uninstallPlugin(plugin.id())
                                        reloadLocal()
                                    })
                                }
                            }
                        }
                        if (installing) {
                            LinearProgressIndicator(progress = { installProgress / 100f }, modifier = Modifier.fillMaxWidth())
                        } else if (catalogService.hasDownload(plugin.id())) {
                            SecondaryButton(
                                text = "Install version ${plugin.version()}",
                                compact = true,
                                enabled = installingId == null,
                                onClick = { install(plugin) }
                            )
                        }
                    }
                }
            }
        }

        // Marketplace section
        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Marketplace", style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
                SecondaryButton(
                    text = if (isRefreshing) "Refreshing..." else "Refresh",
                    icon = Icons.Outlined.Refresh,
                    compact = true,
                    enabled = !isRefreshing,
                    onClick = { refreshMarketplace() }
                )
            }

            if (marketplace.isEmpty()) {
                if (isRefreshing) {
                    Text(
                        "Loading available plugins",
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = TakeoutTextStyles.secondary,
                        color = colors.textSecondary
                    )
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)) {
                            Spacer(Modifier.fillMaxWidth(0.4f).height(14.dp).background(colors.border, RoundedCornerShape(4.dp)))
                            Spacer(Modifier.fillMaxWidth(0.25f).height(10.dp).background(colors.border, RoundedCornerShape(4.dp)))
                        }
                    }
                } else {
                    Text("No additional plugins are available.", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
            }

            // Card grid (3 across)
            val rows = marketplace.chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                rows.forEach { rowItems ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)) {
                        rowItems.forEach { plugin ->
                            SurfaceCard(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(plugin.name(), style = TakeoutTextStyles.cardHeading, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                    Text("v${plugin.version()}", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                                }
                                Spacer(Modifier.height(TakeoutSpacing.xs))
                                Text(plugin.description(), style = TakeoutTextStyles.secondary, color = colors.textSecondary, minLines = 2)
                                Spacer(Modifier.height(TakeoutSpacing.sm))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.clickable { openExternalUrl(plugin.learnMoreUrl()) }
                                ) {
                                    Text("Learn More", style = TakeoutTextStyles.secondaryMedium, color = colors.accent)
                                    androidx.compose.material3.Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = colors.accent, modifier = Modifier.size(13.dp))
                                }
                                Spacer(Modifier.height(TakeoutSpacing.md))
                                if (installingId == plugin.id()) {
                                    LinearProgressIndicator(
                                        progress = { installProgress / 100f },
                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                        color = colors.accent,
                                        trackColor = colors.elevated
                                    )
                                } else {
                                    PrimaryButton(
                                        text = "Install",
                                        compact = true,
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = installingId == null,
                                        onClick = { install(plugin) }
                                    )
                                }
                            }
                        }
                        repeat(3 - rowItems.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
