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
    val cpuPercent: Int = 0,
    val appUsedMb: Long = 0L,
    val ramUsedGb: Double = 0.0,
    val ramTotalGb: Double = 0.0,
    val gpuBackend: String = detectGpuBackend()
)

fun detectGpuBackend(): String {
    val configured = System.getProperty("skiko.renderApi")?.uppercase()?.trim()
    if (!configured.isNullOrBlank()) {
        return when (configured) {
            "SOFTWARE", "SOFTWARE_COMPAT", "SOFTWARE_FAST" -> "Software (CPU)"
            else -> "$configured (Skia GPU)"
        }
    }
    val os = System.getProperty("os.name").lowercase()
    return when {
        os.contains("win") -> "Direct3D (Skia GPU)"
        os.contains("mac") -> "Metal (Skia GPU)"
        else -> "OpenGL (Skia GPU)"
    }
}

fun readSystemTelemetry(): SystemTelemetry {
    val rt = Runtime.getRuntime()
    val appUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
    val osBean = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
    val cpuLoad = osBean?.cpuLoad ?: -1.0
    val cpuPercent = if (cpuLoad >= 0.0) (cpuLoad * 100.0).toInt().coerceIn(0, 100) else 0
    val totalBytes = osBean?.totalMemorySize ?: 0L
    val freeBytes = osBean?.freeMemorySize ?: 0L
    val usedGb = (totalBytes - freeBytes).coerceAtLeast(0L) / (1024.0 * 1024.0 * 1024.0)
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
    var telemetry by remember { mutableStateOf(readSystemTelemetry()) }

    LaunchedEffect(state.showDiagnostics) {
        while (state.showDiagnostics) {
            telemetry = readSystemTelemetry()
            delay(1500)
        }
    }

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
                            .background(if (state.activeTaskCount > 0) colors.accent else colors.success, androidx.compose.foundation.shape.CircleShape)
                    )
                    Text(state.statusMessage, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(12.dp))
                    Text("Local processing", style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.lg)) {
                if (state.showDiagnostics) {
                    Text(
                        String.format(
                            Locale.US,
                            "CPU %d%% · App %d MB · RAM %.1f/%.1f GB · %s",
                            telemetry.cpuPercent,
                            telemetry.appUsedMb,
                            telemetry.ramUsedGb,
                            telemetry.ramTotalGb,
                            telemetry.gpuBackend
                        ),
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
