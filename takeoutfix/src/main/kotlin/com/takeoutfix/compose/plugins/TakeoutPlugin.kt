package com.takeoutfix.compose.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.PrimaryButton
import com.takeoutfix.compose.ui.components.SurfaceCard
import com.takeoutfix.compose.ui.shell.TakeoutAppState
import com.takeoutfix.compose.ui.shell.WorkspaceRoute
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap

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
    private val pluginsDir: Path = Path.of(System.getProperty("user.home"), ".takeoutfix", "plugins")
    private val loaders = ConcurrentHashMap<String, URLClassLoader>()
    private val instances = ConcurrentHashMap<String, TakeoutPlugin>()

    fun load(pluginId: String): TakeoutPlugin? {
        instances[pluginId]?.let { return it }
        val safeId = pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val jarPath = pluginsDir.resolve("$safeId.jar")
        if (!Files.isRegularFile(jarPath)) return null

        return try {
            val loader = URLClassLoader(arrayOf(jarPath.toUri().toURL()), TakeoutPlugin::class.java.classLoader)
            val service = ServiceLoader.load(TakeoutPlugin::class.java, loader).firstOrNull { it.id == pluginId }
            if (service != null) {
                loaders[pluginId] = loader
                instances[pluginId] = service
                service
            } else {
                loader.close()
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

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
    onOpenExtensions: () -> Unit
) {
    val plugin = remember(pluginId) { DynamicPluginLoader.load(pluginId) }
    if (plugin != null) {
        plugin.Content(appState)
    } else {
        val colors = LocalTakeoutColors.current
        Column(
            modifier = Modifier.fillMaxSize().padding(TakeoutDimens.pagePadding),
            verticalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)
        ) {
            Text(title, style = TakeoutTextStyles.pageHeading, color = colors.textPrimary)
            SurfaceCard {
                Text(
                    "This plugin is not installed yet. Install it from Extensions to download and load the plugin package.",
                    style = TakeoutTextStyles.body,
                    color = colors.textSecondary
                )
                PrimaryButton("Open Extensions", onClick = onOpenExtensions)
            }
        }
    }
}
