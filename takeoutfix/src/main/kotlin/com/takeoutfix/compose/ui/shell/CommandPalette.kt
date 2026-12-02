package com.takeoutfix.compose.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles
import com.takeoutfix.compose.ui.components.CompactTextField

data class PaletteCommand(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val shortcut: String = "",
    val action: () -> Unit
)

@Composable
fun CommandPalette(
    commands: List<PaletteCommand>,
    onDismiss: () -> Unit
) {
    val colors = LocalTakeoutColors.current
    var query by remember { mutableStateOf("") }
    var selectedIndex by remember { mutableStateOf(0) }
    val focusRequester = remember { FocusRequester() }

    val filtered = remember(query, commands) {
        if (query.isBlank()) commands
        else commands.filter {
            it.title.contains(query, ignoreCase = true) || it.subtitle.contains(query, ignoreCase = true)
        }
    }

    LaunchedEffect(filtered.size) {
        if (selectedIndex >= filtered.size) selectedIndex = 0
    }

    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(TakeoutDimens.cardRadius)
        Column(
            modifier = Modifier
                .width(500.dp)
                .clip(shape)
                .background(colors.card)
                .border(1.dp, colors.border, shape)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) {
                        when (event.key) {
                            Key.Escape -> { onDismiss(); true }
                            Key.DirectionDown -> {
                                if (filtered.isNotEmpty()) selectedIndex = (selectedIndex + 1) % filtered.size
                                true
                            }
                            Key.DirectionUp -> {
                                if (filtered.isNotEmpty()) selectedIndex = (selectedIndex - 1 + filtered.size) % filtered.size
                                true
                            }
                            Key.Enter -> {
                                filtered.getOrNull(selectedIndex)?.let {
                                    onDismiss()
                                    it.action()
                                }
                                true
                            }
                            else -> false
                        }
                    } else false
                }
        ) {
            Box(modifier = Modifier.padding(TakeoutSpacing.md)) {
                CompactTextField(
                    value = query,
                    onValueChange = { query = it; selectedIndex = 0 },
                    placeholder = "Type a command or workspace name...",
                    leadingIcon = Icons.Outlined.Search,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                )
            }
            HorizontalDivider(color = colors.border)
            Column(modifier = Modifier.heightIn(max = 320.dp).padding(TakeoutSpacing.xs)) {
                if (filtered.isEmpty()) {
                    Text(
                        "No matching tools or commands.",
                        style = TakeoutTextStyles.body,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(TakeoutSpacing.lg)
                    )
                } else {
                    filtered.forEachIndexed { idx, cmd ->
                        val active = idx == selectedIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) colors.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable {
                                    onDismiss()
                                    cmd.action()
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(cmd.icon, contentDescription = null, tint = if (active) colors.accent else colors.textSecondary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(cmd.title, style = TakeoutTextStyles.bodyMedium, color = colors.textPrimary)
                                    Text(cmd.subtitle, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                                }
                            }
                            if (cmd.shortcut.isNotEmpty()) {
                                Text(cmd.shortcut, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
                            }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
}
