package com.hyperkit.module.ui.components

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.graphics.drawable.toBitmap
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 应用图标（Drawable → Compose） */
@Composable
fun AppIcon(drawable: Drawable?, size: Dp = 48.dp, onClick: (() -> Unit)? = null) {
    val bmp = remember(drawable) { drawable?.let { d -> runCatching { d.toBitmap(128, 128).asImageBitmap() }.getOrNull() } }
    val modifier = Modifier
        .size(size)
        .clip(RoundedCornerShape(size / 4))
        .background(MiuixTheme.colorScheme.surfaceContainer)
        .let { m -> if (onClick != null) m.clickable(onClick = onClick) else m }
    if (bmp != null) {
        Image(bitmap = bmp, contentDescription = null, modifier = modifier)
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Text("APK", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

/** 带开关的偏好项 */
@Composable
fun PreferenceSwitch(
    title: String,
    summary: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SwitchPreference(
        title = title,
        summary = summary?.takeIf { it.isNotBlank() },
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
    )
}

/** 可点击的偏好项 */
@Composable
fun PreferenceItem(
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    startAction: (@Composable () -> Unit)? = null,
    endActions: @Composable RowScope.() -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    ArrowPreference(
        title = title,
        summary = summary?.takeIf { it.isNotBlank() },
        onClick = onClick,
        enabled = enabled,
        startAction = startAction,
        endActions = endActions,
    )
}

/**
 * 稳定版单项选择偏好项：使用标准 Compose Dialog + Miuix Card + RadioButtonPreference，
 * 彻底规避 Miuix 0.9.4 WindowDropdownPreference / WindowNavigationEventScope 在部分系统上的点击闪退。
 */
@Composable
fun <T> PreferenceDropdown(
    title: String,
    items: List<T>,
    selected: T,
    label: (T) -> String = { it.toString() },
    summary: String? = null,
    onSelected: (T) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    val currentLabel = remember(selected, items) { label(selected) }
    val displaySummary = if (summary.isNullOrBlank()) currentLabel else "$summary · $currentLabel"

    ArrowPreference(
        title = title,
        summary = displaySummary,
        onClick = { showPicker = true },
    )

    if (showPicker) {
        Dialog(onDismissRequest = { showPicker = false }) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp)),
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        items.forEach { item ->
                            RadioButtonPreference(
                                title = label(item),
                                selected = item == selected,
                                onClick = {
                                    onSelected(item)
                                    showPicker = false
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    TextButton(
                        text = "取消",
                        onClick = { showPicker = false },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** 分组卡片 */
@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

/** 带标题的设置卡片组 */
@Composable
fun SettingGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SmallTitle(text = title)
        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(content = content)
        }
        Spacer(Modifier.height(6.dp))
    }
}

/** 状态胶囊标签 */
@Composable
fun StatusPill(text: String, positive: Boolean, neutral: Boolean = false) {
    val bg = when {
        neutral -> MiuixTheme.colorScheme.secondaryContainer
        positive -> MiuixTheme.colorScheme.primaryContainer
        else -> MiuixTheme.colorScheme.errorContainer
    }
    val fg = when {
        neutral -> MiuixTheme.colorScheme.onSecondaryContainer
        positive -> MiuixTheme.colorScheme.onPrimaryContainer
        else -> MiuixTheme.colorScheme.onErrorContainer
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(text, color = fg, style = MiuixTheme.textStyles.footnote2, fontWeight = FontWeight.Medium)
    }
}

/** 提示/警告条 */
@Composable
fun WarningCallout(text: String, tone: String = "warn", modifier: Modifier = Modifier) {
    val color = when (tone) {
        "bad" -> MiuixTheme.colorScheme.errorContainer
        "good" -> MiuixTheme.colorScheme.primaryContainer
        else -> MiuixTheme.colorScheme.secondaryContainer
    }
    val onColor = when (tone) {
        "bad" -> MiuixTheme.colorScheme.onErrorContainer
        "good" -> MiuixTheme.colorScheme.onPrimaryContainer
        else -> MiuixTheme.colorScheme.onSecondaryContainer
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(color)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = onColor, style = MiuixTheme.textStyles.footnote1)
    }
}

/** 首页小指标卡片 */
@Composable
fun StatMetricCard(
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    Card(modifier = modifier.let { if (onClick != null) it.clickable(onClick = onClick) else it }) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(4.dp))
            Text(value, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1)
        }
    }
}

/** 稳定版 Miuix 文本输入弹窗（使用标准 Compose Dialog + Miuix Card，杜绝 WindowDialog 闪退） */
@Composable
fun MiuixInputDialog(
    show: Boolean,
    title: String,
    placeholder: String = "",
    initial: String = "",
    confirmText: String = "确定",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    if (!show) return
    var text by remember(initial) { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                TextField(value = text, onValueChange = { text = it }, label = placeholder, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                    Button(
                        onClick = { onConfirm(text.trim()); onDismiss() },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    ) { Text(confirmText, color = MiuixTheme.colorScheme.onPrimary) }
                }
            }
        }
    }
}

/** 稳定版 Miuix 确认弹窗（使用标准 Compose Dialog + Miuix Card，杜绝 WindowDialog 闪退） */
@Composable
fun MiuixConfirmDialog(
    show: Boolean,
    title: String,
    message: String,
    confirmText: String = "确定",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!show) return
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(message, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                    Button(
                        onClick = { onConfirm(); onDismiss() },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    ) { Text(confirmText, color = MiuixTheme.colorScheme.onPrimary) }
                }
            }
        }
    }
}

@Composable
fun RowSpacer(width: Dp = 12.dp) = Spacer(Modifier.width(width))
