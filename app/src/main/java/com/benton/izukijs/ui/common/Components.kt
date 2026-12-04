package com.benton.izukijs.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.benton.izukijs.R

/**
 * 固定底色的顶栏配色：把滚动后的容器色也设为页面底色，
 * 避免 pinned 顶栏在内容滚动时底色变亮 / 变暗，标题栏保持恒定。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun stableTopAppBarColors(): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
    containerColor = MaterialTheme.colorScheme.surface,
    scrolledContainerColor = MaterialTheme.colorScheme.surface,
)

/** 全局统一的间距令牌：区块之间 12dp，卡片内边距 16dp，卡片标题与内容之间 8dp。 */
val SectionGap: Dp = 12.dp
val SectionCardPadding: Dp = 16.dp
val SectionCardHeaderGap: Dp = 8.dp

/**
 * 设置类页面统一的卡片容器。
 * [title] 为 null 时不渲染标题行，适用于只包含单个输入框的卡片。
 * 标题右侧可通过 [trailing] 放置操作按钮。
 */
@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(SectionCardPadding)) {
            if (title != null || trailing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (title != null) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                    }
                    if (trailing != null) {
                        Spacer(Modifier.weight(1f))
                        trailing()
                    }
                }
                Spacer(Modifier.height(SectionCardHeaderGap))
            }
            content()
        }
    }
}

/**
 * 带标题的普通输入框，多个设置页共用；自带 8dp 上间距。
 *
 * [commitOnBlur] 为 true 时改为失焦 / 页面销毁后回写，用于回写会触发落盘或重建的字段，
 * 避免逐字符写入 SharedPreferences。
 */
@Composable
fun LabeledField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    commitOnBlur: Boolean = false,
    onChange: (String) -> Unit,
) {
    var text by remember { mutableStateOf(value) }
    var editing by remember { mutableStateOf(false) }
    val latestText by rememberUpdatedState(text)
    val latestValue by rememberUpdatedState(value)
    val latestEditing by rememberUpdatedState(editing)
    val latestOnChange by rememberUpdatedState(onChange)
    // commitOnBlur 下编辑期间的外部变化只可能来自代码（预设 / 导入 / 重置），必须以外因为准；
    // 非 commitOnBlur 的实时回写会把自身输入回灌成 value，不能用它覆盖用户正在输入的格式。
    LaunchedEffect(value) { if (!editing || commitOnBlur) text = value }
    DisposableEffect(commitOnBlur) {
        onDispose {
            if (commitOnBlur && latestEditing && latestText != latestValue) {
                latestOnChange(latestText)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            text = input
            if (!commitOnBlur) onChange(input)
        },
        label = { Text(label) },
        placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder) }),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { state ->
                if (editing && !state.isFocused && commitOnBlur && text != value) onChange(text)
                editing = state.isFocused
            },
    )
}

/** 带「显示 / 隐藏」切换的密钥输入框；自带 8dp 上间距。 */
@Composable
fun SecretField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    commitOnBlur: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    onDraftChange: ((String) -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(value) }
    var editing by remember { mutableStateOf(false) }
    val latestText by rememberUpdatedState(text)
    val latestValue by rememberUpdatedState(value)
    val latestEditing by rememberUpdatedState(editing)
    val latestOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(value) { if (!editing || commitOnBlur) text = value }
    // 页面/弹窗在输入框仍有焦点时销毁也要落盘，避免「输入了但没失焦」丢失。
    DisposableEffect(commitOnBlur) {
        onDispose {
            if (commitOnBlur && latestEditing && latestText != latestValue) {
                latestOnChange(latestText)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            text = input
            onDraftChange?.invoke(input)
            if (!commitOnBlur) onChange(input)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { state ->
                if (editing && !state.isFocused && commitOnBlur && text != value) onChange(text)
                editing = state.isFocused
            },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            TextButton(onClick = { visible = !visible }) {
                Text(stringResource(if (visible) R.string.common_hide else R.string.common_show))
            }
        },
    )
}

/**
 * 整数输入框：本地保留用户正在输入的文本，仅在能解析且落在 [range] 内时才回写，
 * 避免「清空 / 中间态」被外部值立刻回弹；失焦时把非法输入还原为当前值。
 *
 * [commitOnBlur] 为 true 时改为「失焦后才回写」，用于回写会触发重活（如重启监听）的字段，
 * 避免逐位输入时连发多次。
 */
@Composable
fun NumberField(
    label: String,
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    commitOnBlur: Boolean = false,
    onChange: (Int) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    var editing by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val latestText by rememberUpdatedState(text)
    val latestValue by rememberUpdatedState(value.toString())
    val latestEditing by rememberUpdatedState(editing)
    val latestOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(value) {
        // commitOnBlur 下编辑期间不会有本框的回写，外部变化必然来自代码，直接采用。
        if (!editing || commitOnBlur) {
            text = value.toString()
            invalid = false
        }
    }
    DisposableEffect(commitOnBlur) {
        onDispose {
            if (commitOnBlur && latestEditing && latestText != latestValue) {
                latestText.toIntOrNull()?.takeIf { it in range }?.let(latestOnChange)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            val filtered = buildString {
                input.forEachIndexed { index, c ->
                    when {
                        c.isDigit() -> append(c)
                        // 仅在允许负数时保留一个前导负号。
                        c == '-' && range.first < 0 && index == 0 -> append(c)
                    }
                }
            }
            text = filtered
            invalid = false
            if (!commitOnBlur) filtered.toIntOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder) }),
        singleLine = true,
        isError = invalid,
        supportingText = if (invalid) {
            { Text(stringResource(R.string.common_range_hint, range.first, range.last)) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier.fillMaxWidth().onFocusChanged { state ->
            if (editing && !state.isFocused) {
                val parsed = text.toIntOrNull()
                if (parsed != null && parsed in range) {
                    // 外部值已经同步过时不再重复回写，避免 commitOnBlur 字段多一次落盘。
                    if (parsed != value) onChange(parsed)
                    text = parsed.toString()
                    invalid = false
                } else {
                    // 失焦时保留可见的错误与范围提示，不再静默还原成旧值。
                    text = value.toString()
                    invalid = true
                }
            }
            editing = state.isFocused
        },
    )
}

/**
 * 小数输入框：保留单个小数点，仅在解析成功且落在 [range] 内时回写，失焦时归一化显示。
 */
@Composable
fun DecimalField(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    commitOnBlur: Boolean = false,
    onChange: (Double) -> Unit,
) {
    var text by remember { mutableStateOf(value.toString()) }
    var editing by remember { mutableStateOf(false) }
    val latestText by rememberUpdatedState(text)
    val latestValue by rememberUpdatedState(value.toString())
    val latestEditing by rememberUpdatedState(editing)
    val latestOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(value) { if (!editing || commitOnBlur) text = value.toString() }
    DisposableEffect(commitOnBlur) {
        onDispose {
            if (commitOnBlur && latestEditing && latestText != latestValue) {
                latestText.toDoubleOrNull()?.takeIf { it in range }?.let(latestOnChange)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            val builder = StringBuilder()
            var dotSeen = false
            input.forEachIndexed { index, c ->
                when {
                    c.isDigit() -> builder.append(c)
                    c == '.' && !dotSeen -> {
                        dotSeen = true
                        builder.append(c)
                    }
                    // 仅在允许负数时保留一个前导负号。
                    c == '-' && range.start < 0 && index == 0 -> builder.append(c)
                }
            }
            val filtered = builder.toString()
            text = filtered
            if (!commitOnBlur) filtered.toDoubleOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        placeholder = if (placeholder.isEmpty()) null else ({ Text(placeholder) }),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.fillMaxWidth().onFocusChanged { state ->
            if (editing && !state.isFocused) {
                val parsed = text.toDoubleOrNull()
                if (parsed != null && parsed in range) {
                    if (parsed != value) onChange(parsed)
                    text = parsed.toString()
                } else {
                    text = value.toString()
                }
            }
            editing = state.isFocused
        },
    )
}

/** 标题 + 可选说明 + 开关的整行。 */
@Composable
fun SwitchRow(
    label: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onChange,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val contentAlpha = if (enabled) 1f else 0.38f
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            )
            if (!description.isNullOrBlank()) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(4.dp))
            trailing()
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** 只读状态行：左侧名称、右侧状态值，用于跨页能力汇总。 */
@Composable
fun StatusRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Text(value, color = valueColor)
        if (trailing != null) {
            Spacer(Modifier.width(4.dp))
            trailing()
        }
    }
}

/**
 * 自动换行的选项组：小屏上把选项折到下一行，避免横向滚动把选项挤出屏幕。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipFlow(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** 自动换行的操作按钮行：窄屏上把按钮折到下一行，避免挤压文字。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActionButtons(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** 列表 / 控制台统一的空状态提示，可选图标与直接操作入口。 */
@Composable
fun EmptyState(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(40.dp),
                )
            }
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

/** 页面内容的最大宽度；宽屏下据此居中，避免单列被拉得过宽。 */
val PageMaxWidth: Dp = 840.dp

/**
 * 可纵向滚动的页面内容容器：限制最大宽度并居中，避免平板 / 折叠屏上单列被拉得过宽。
 * 调用方通过 [modifier] 传入 Scaffold 的 padding 与页面内边距。
 */
@Composable
fun PageColumn(
    modifier: Modifier = Modifier,
    maxWidth: Dp = PageMaxWidth,
    applyImePadding: Boolean = true,
    verticalArrangement: androidx.compose.foundation.layout.Arrangement.Vertical =
        androidx.compose.foundation.layout.Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .then(if (applyImePadding) Modifier.imePadding() else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = verticalArrangement,
    ) {
        Column(
            // 顺序不能反：fillMaxWidth 在前会把宽度锁死，widthIn 就再也收不回来了。
            modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}
