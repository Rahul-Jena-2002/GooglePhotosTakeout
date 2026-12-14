package com.takeoutfix.compose.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.updates.PluginCatalogService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLClassLoader
import java.util.ServiceLoader

/**
 * Contract implemented by external downloadable TakeoutFix plugin JARs.
 */
interface TakeoutPlugin {
    val id: String

    @Composable
    fun Content(appState: TakeoutAppState)
}

/**
 * Dynamically loads and caches external plugin JARs from ~/.takeoutfix/plugins/<id>.jar.
 */
object DynamicPluginLoader {
    private val loaders = mutableMapOf<String, URLClassLoader>()
    private val instances = mutableMapOf<String, TakeoutPlugin>()

    @Synchronized
    fun load(pluginId: String, catalog: PluginCatalogService): TakeoutPlugin? {
        val jarPath = catalog.verifiedPluginPackage(pluginId) ?: return null
        instances[pluginId]?.let { return it }

        val loader = URLClassLoader(arrayOf(jarPath.toUri().toURL()), TakeoutPlugin::class.java.classLoader)
        return try {
            val service = ServiceLoader.load(TakeoutPlugin::class.java, loader).firstOrNull { it.id == pluginId }
            if (service != null) {
                loaders[pluginId] = loader
                instances[pluginId] = service
                service
            } else null
        } catch (_: Throwable) {
            null
        } finally {
            if (loaders[pluginId] !== loader) runCatching { loader.close() }
        }
    }

    @Synchronized
    fun unload(pluginId: String) {
        instances.remove(pluginId)
        loaders.remove(pluginId)?.let {
            runCatching { it.close() }
        }
    }
}

@Composable
fun DynamicPluginHost(
    pluginId: String,
    title: String,
    appState: TakeoutAppState,
    catalog: PluginCatalogService,
    onOpenExtensions: () -> Unit
) {
    var plugin by remember(pluginId, catalog) { mutableStateOf<TakeoutPlugin?>(null) }
    var loading by remember(pluginId, catalog) { mutableStateOf(true) }
    LaunchedEffect(pluginId, catalog) {
        plugin = withContext(Dispatchers.IO) { DynamicPluginLoader.load(pluginId, catalog) }
        loading = false
    }
    val loadedPlugin = plugin
    if (loadedPlugin != null) {
        loadedPlugin.Content(appState)
    } else {
        val colors = LocalTakeoutColors.current
        Column(
            modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
        ) {
            Text(title, style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            SurfaceCard {
                Text(
                    if (loading) "Checking plugin…" else "Open Plugins to check that this plugin is enabled or reinstall it.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
                if (!loading) PrimaryButton("Open Plugins", onClick = onOpenExtensions)
            }
        }
    }
}
