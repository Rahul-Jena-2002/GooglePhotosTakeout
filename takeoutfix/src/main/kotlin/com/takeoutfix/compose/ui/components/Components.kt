package com.takeoutfix.compose.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.takeoutfix.compose.theme.LocalTakeoutColors
import com.takeoutfix.compose.theme.TakeoutDimens
import com.takeoutfix.compose.theme.TakeoutSpacing
import com.takeoutfix.compose.theme.TakeoutTextStyles

@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    padding: Dp = TakeoutSpacing.lg,
    elevated: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalTakeoutColors.current
    val shape = RoundedCornerShape(TakeoutDimens.cardRadius)
    val bg = if (elevated) colors.elevated else colors.card
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val borderColor by animateColorAsState(
        targetValue = if (onClick != null && hovered) colors.accent.copy(alpha = 0.55f) else colors.border,
        animationSpec = tween(120)
    )
    val clickMod = if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick) else Modifier

    Column(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, borderColor, shape)
            .then(clickMod)
            .padding(padding),
        content = content
    )
}

@Composable
fun MetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    sublabel: String? = null
) {
    val colors = LocalTakeoutColors.current
    SurfaceCard(modifier = modifier, padding = TakeoutSpacing.lg) {
        Text(
            text = label,
            style = TakeoutTextStyles.secondary,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(TakeoutSpacing.xs))
        Text(
            text = value,
            style = TakeoutTextStyles.sectionHeading,
            color = accentColor ?: colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!sublabel.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = sublabel,
                style = TakeoutTextStyles.secondary,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    compact: Boolean = false
) {
    val colors = LocalTakeoutColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(if (compact) TakeoutDimens.buttonHeightCompact else TakeoutDimens.buttonHeight),
        shape = RoundedCornerShape(TakeoutDimens.buttonRadius),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            disabledContainerColor = colors.elevated,
            disabledContentColor = colors.textSecondary
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
        elevation = null
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(TakeoutSpacing.sm))
        }
        Text(text, style = TakeoutTextStyles.bodyMedium, maxLines = 1)
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    compact: Boolean = false
) {
    val colors = LocalTakeoutColors.current
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(if (compact) TakeoutDimens.buttonHeightCompact else TakeoutDimens.buttonHeight),
        shape = RoundedCornerShape(TakeoutDimens.buttonRadius),
        border = BorderStroke(1.dp, colors.border),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.elevated,
            contentColor = colors.textPrimary,
            disabledContentColor = colors.textSecondary
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(TakeoutSpacing.sm))
        }
        Text(text, style = TakeoutTextStyles.bodyMedium, maxLines = 1)
    }
}

@Composable
fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text, style = TakeoutTextStyles.secondaryMedium, color = color, maxLines = 1)
    }
}

@Composable
fun CompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null
) {
    val colors = LocalTakeoutColors.current
    val shape = RoundedCornerShape(TakeoutDimens.buttonRadius)
    Row(
        modifier = modifier
            .height(TakeoutDimens.inputHeight)
            .clip(shape)
            .background(colors.elevated)
            .border(1.dp, colors.border, shape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(TakeoutSpacing.sm))
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = TakeoutTextStyles.body, color = colors.textSecondary, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TakeoutTextStyles.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun FolderPickerField(
    label: String,
    path: String,
    placeholder: String,
    onPathChange: (String) -> Unit,
    onBrowse: () -> Unit,
    modifier: Modifier = Modifier,
    helperText: String? = null
) {
    val colors = LocalTakeoutColors.current
    Column(modifier = modifier) {
        Text(label, style = TakeoutTextStyles.secondaryMedium, color = colors.textPrimary)
        Spacer(Modifier.height(TakeoutSpacing.xs))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
        ) {
            CompactTextField(
                value = path,
                onValueChange = onPathChange,
                placeholder = placeholder,
                leadingIcon = Icons.Outlined.FolderOpen,
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(text = "Browse", onClick = onBrowse)
        }
        if (!helperText.isNullOrBlank()) {
            Spacer(Modifier.height(TakeoutSpacing.xs))
            Text(helperText, style = TakeoutTextStyles.secondary, color = colors.textSecondary)
        }
    }
}

@Composable
fun StepProgressBar(
    steps: List<String>,
    currentStepIndex: Int,
    onSelectStep: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.sm)
    ) {
        steps.forEachIndexed { index, title ->
            val isActive = index == currentStepIndex
            val isCompleted = index < currentStepIndex
            val pillColor = when {
                isActive -> colors.accent
                isCompleted -> colors.success
                else -> colors.elevated
            }
            val textColor = when {
                isActive -> colors.textPrimary
                isCompleted -> colors.success
                else -> colors.textSecondary
            }
            val clickMod = if (onSelectStep != null && index <= currentStepIndex) {
                Modifier.clickable { onSelectStep(index) }
            } else Modifier

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .then(clickMod)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(pillColor)
                        .border(1.dp, if (isActive || isCompleted) Color.Transparent else colors.border, RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (isCompleted) {
                        Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(14.dp))
                    } else {
                        Text(
                            "${index + 1}",
                            style = TakeoutTextStyles.secondaryMedium,
                            color = if (isActive) colors.onAccent else colors.textSecondary
                        )
                    }
                }
                Spacer(Modifier.width(TakeoutSpacing.sm))
                Text(title, style = TakeoutTextStyles.bodyMedium, color = textColor, maxLines = 1)
            }
            if (index < steps.lastIndex) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(if (isCompleted) colors.success.copy(alpha = 0.5f) else colors.border)
                )
            }
        }
    }
}

@Composable
fun DetailInspectorDrawer(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalTakeoutColors.current
    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.sidebar)
            .border(1.dp, colors.border)
            .padding(TakeoutSpacing.lg)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, style = TakeoutTextStyles.cardHeading, color = colors.textPrimary)
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Close inspector", tint = colors.textSecondary, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.height(TakeoutSpacing.md))
        HorizontalDivider(color = colors.border)
        Spacer(Modifier.height(TakeoutSpacing.md))
        Column(modifier = Modifier.fillMaxSize(), content = content)
    }
}

@Composable
fun ConfirmModal(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    isDestructive: Boolean = false
) {
    val colors = LocalTakeoutColors.current
    Dialog(onDismissRequest = onDismiss) {
        SurfaceCard(modifier = Modifier.width(420.dp), padding = TakeoutSpacing.xl) {
            Text(title, style = TakeoutTextStyles.sectionHeading, color = colors.textPrimary)
            Spacer(Modifier.height(TakeoutSpacing.sm))
            Text(message, style = TakeoutTextStyles.body, color = colors.textSecondary)
            Spacer(Modifier.height(TakeoutSpacing.xl))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SecondaryButton(text = "Cancel", onClick = onDismiss)
                Spacer(Modifier.width(TakeoutSpacing.sm))
                if (isDestructive) {
                    Button(
                        onClick = onConfirm,
                        modifier = Modifier.height(TakeoutDimens.buttonHeight),
                        shape = RoundedCornerShape(TakeoutDimens.buttonRadius),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = Color.White),
                        elevation = null
                    ) {
                        Text(confirmLabel, style = TakeoutTextStyles.bodyMedium)
                    }
                } else {
                    PrimaryButton(text = confirmLabel, onClick = onConfirm)
                }
            }
        }
    }
}

@Composable
fun SegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalTakeoutColors.current
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(colors.elevated)
            .border(1.dp, colors.border, shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (selected) colors.card else Color.Transparent)
                    .then(if (selected) Modifier.border(1.dp, colors.border, RoundedCornerShape(6.dp)) else Modifier)
                    .clickable { onSelect(idx) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    style = if (selected) TakeoutTextStyles.secondaryMedium else TakeoutTextStyles.secondary,
                    color = if (selected) colors.textPrimary else colors.textSecondary
                )
            }
        }
    }
}

@Composable
fun AnnouncementBanner(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(Color(0xFF111827))
            .padding(horizontal = TakeoutSpacing.lg)
    ) {
        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TakeoutSpacing.md)
        ) {
            Text(message, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color(0xFFF3F4F6))
            Text(
                actionLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFFBBF24),
                modifier = Modifier.clickable(onClick = onAction)
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.CenterEnd).size(24.dp)
        ) {
            Icon(Icons.Outlined.Close, contentDescription = "Dismiss banner", tint = Color(0xFF9CA3AF), modifier = Modifier.size(14.dp))
        }
    }
}
