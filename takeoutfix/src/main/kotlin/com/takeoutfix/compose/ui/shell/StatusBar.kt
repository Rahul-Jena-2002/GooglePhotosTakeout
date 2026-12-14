package com.takeoutfix.compose.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sun.management.OperatingSystemMXBean
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import kotlinx.coroutines.delay
import java.lang.management.ManagementFactory
import java.util.Locale

data class SystemTelemetry(
    val cpuPercent: Int? = null,
    val appUsedMb: Long = 0L,
    val ramUsedGb: Double? = null,
    val ramTotalGb: Double = 0.0
) {
    fun summary(): String = listOfNotNull(
        cpuPercent?.let { "CPU $it%" },
        "Java heap $appUsedMb MiB",
        ramUsedGb?.let { String.format(Locale.US, "RAM %.1f/%.1f GiB", it, ramTotalGb) }
    ).joinToString(" · ")
}

fun readSystemTelemetry(): SystemTelemetry {
    val rt = Runtime.getRuntime()
    val appUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
    val osBean = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
    val cpuLoad = osBean?.cpuLoad ?: -1.0
    val cpuPercent = cpuLoad.takeIf { it in 0.0..1.0 }?.let { (it * 100).toInt() }
    val totalBytes = osBean?.totalMemorySize ?: 0L
    val freeBytes = osBean?.freeMemorySize ?: -1L
    val usedGb = if (totalBytes > 0 && freeBytes in 0L..totalBytes)
        (totalBytes - freeBytes) / (1024.0 * 1024.0 * 1024.0) else null
    val totalGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
    return SystemTelemetry(
        cpuPercent = cpuPercent,
        appUsedMb = appUsedMb,
        ramUsedGb = usedGb,
        ramTotalGb = totalGb
    )
}

@Composable
fun StatusBar(
    state: TakeoutAppState,
    onTasksClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    val settingsUnavailable = !state.restoreSettingsAvailable && state.activeTaskCount == 0

    Column(modifier = modifier.fillMaxWidth().background(colors.sidebar)) {
        HorizontalDivider(color = colors.border)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(TakeoutDimens.statusBarHeight)
                .padding(horizontal = TakeoutSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(when {
                                settingsUnavailable -> colors.warning
                                state.activeTaskCount > 0 -> colors.accent
                                else -> colors.success
                            }, androidx.compose.foundation.shape.CircleShape)
                    )
                    Text(if (settingsUnavailable && state.statusMessage == "Ready") "Restore settings unavailable" else state.statusMessage,
                        style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(12.dp))
                    Text("Local processing", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)) {
                if (state.showDiagnostics) {
                    val summary by produceState("") {
                        while (true) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                readSystemTelemetry().summary()
                            }
                            delay(1500)
                        }
                    }
                    Text(
                        summary,
                        style = TakeoutTextStyles.mono,
                        color = colors.textSecondary
                    )
                }
                Text(
                    text = if (state.activeTaskCount > 0) "Tasks (${state.activeTaskCount})" else "Tasks",
                    style = TakeoutTextStyles.secondaryMedium,
                    color = if (state.activeTaskCount > 0) colors.accent else colors.textSecondary,
                    modifier = Modifier.clickable(onClick = onTasksClick)
                )
            }
        }
    }
}
