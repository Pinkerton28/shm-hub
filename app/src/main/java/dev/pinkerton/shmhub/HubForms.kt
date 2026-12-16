package dev.pinkerton.shmhub

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

private val fieldShape = RoundedCornerShape(13.dp)

@Composable
internal fun HubWindow(close: () -> Unit, secure: Boolean = false, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
    )) { content() }
}

@Composable
internal fun HubAction(
    onClick: () -> Unit, modifier: Modifier = Modifier,
    secondary: Boolean = false, danger: Boolean = false, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    val ink = when {
        !enabled -> colors.onSurfaceVariant.copy(alpha = .55f)
        secondary -> colors.primary
        danger -> colors.onError
        else -> colors.surface
    }
    Surface(
        modifier = modifier.heightIn(min = 48.dp), onClick = onClick, enabled = enabled,
        shape = fieldShape, color = when {
            secondary || !enabled -> colors.surfaceVariant
            danger -> colors.error
            else -> colors.primary
        }, contentColor = ink
    ) {
        Row(Modifier.padding(horizontal = 13.dp, vertical = 10.dp), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            ProvideTextStyle(TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp)) {
                content()
            }
        }
    }
}

@Composable
internal fun HubTab(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    Box(Modifier.heightIn(min = 48.dp).semantics { this.selected = selected }
        .clickable(role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.surfaceVariant else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            CompositionLocalProvider(LocalContentColor provides if (selected) colors.primary else colors.onSurfaceVariant) {
                leadingIcon?.invoke()
                ProvideTextStyle(TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp)) { label() }
            }
        }
    }
}

@Composable
internal fun Flag(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    val tint by animateColorAsState(
        if (!enabled) colors.surfaceVariant else if (checked) colors.primary else colors.onSurfaceVariant.copy(alpha = .34f),
        label = "Цвет переключателя")
    val offset by animateDpAsState(if (checked) 19.dp else 3.dp, label = "Положение переключателя")
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
        value = checked, enabled = enabled, role = Role.Switch, onValueChange = change
    ), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(label, Modifier.weight(1f).padding(vertical = 7.dp), fontSize = 15.sp,
            lineHeight = 20.sp, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
        Box(Modifier.size(42.dp, 26.dp).clip(CircleShape).background(tint)) {
            Box(Modifier.offset { IntOffset(offset.roundToPx(), 3.dp.roundToPx()) }.size(20.dp).clip(CircleShape).background(colors.surface))
        }
    }
}

@Composable
internal fun HubField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
    singleLine: Boolean = true, placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    label: String? = null, code: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None
) {
    var focus by remember { mutableStateOf(false) }
    val border by animateColorAsState(if (focus) colors.primary else colors.onSurfaceVariant.copy(alpha = .16f),
        label = "Фокус")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) Text(label, color = if (focus) colors.primary else colors.onSurfaceVariant,
            fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 17.sp)
        BasicTextField(
            value, onValueChange,
            modifier.fillMaxWidth().onFocusChanged { focus = it.isFocused }
                .semantics { if (label != null) contentDescription = label }
                .clip(fieldShape).background(colors.surface).border(if (focus) 1.5.dp else 1.dp, border, fieldShape),
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            visualTransformation = visualTransformation,
            cursorBrush = SolidColor(colors.primary), singleLine = singleLine,
            textStyle = TextStyle(color = colors.onSurface, fontSize = if (code) 14.sp else 16.sp,
                lineHeight = 22.sp, fontFamily = if (code) FontFamily.Monospace else FontFamily.Default),
            decorationBox = { inner ->
                Row(Modifier.heightIn(min = if (singleLine) 50.dp else 94.dp)
                    .padding(start = 14.dp, end = if (trailingIcon == null) 14.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top) {
                    CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) {
                        leadingIcon?.invoke()
                        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                            if (value.isEmpty()) placeholder?.invoke()
                            inner()
                        }
                        trailingIcon?.invoke()
                    }
                }
            }
        )
    }
}

@Composable
internal fun Field(title: String, value: String, number: Boolean = true, change: (String) -> Unit) {
    val decimal = title in listOf("Стоимость", "Цена", "Период услуги")
    val code = title in listOf("Settings", "Конфигурация", "Настройки", "Исходный код", "JSON", "Команда *")
    HubField(value, { if (decimal || !number || it.all(Char::isDigit)) change(it) },
        label = title, code = code, singleLine = !code && title != "Описание",
        keyboardOptions = KeyboardOptions(keyboardType = when {
            decimal -> KeyboardType.Decimal
            number -> KeyboardType.Number
            else -> KeyboardType.Text
        }))
}

@Composable
internal fun HubOverlay(
    title: String, close: () -> Unit, bottom: Boolean, secure: Boolean = false, footer: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    HubWindow(close, secure) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            if (bottom) Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClick = close
            ).clearAndSetSemantics {})
            val area = if (bottom) Modifier.fillMaxWidth().fillMaxHeight(.9f) else Modifier.fillMaxSize()
            Box(area, contentAlignment = Alignment.BottomCenter) {
                Surface(
                    modifier = if (bottom) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
                    color = colors.background,
                    shape = if (bottom) RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp) else RoundedCornerShape(0.dp)
                ) {
                    Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (!bottom) IconButton(onClick = close) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                            }
                            Text(title, Modifier.weight(1f).padding(horizontal = 8.dp),
                                fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 25.sp)
                            if (bottom) IconButton(onClick = close) { Icon(Icons.Default.Close, "Закрыть") }
                        }
                        Column(Modifier.weight(1f, fill = !bottom).verticalScroll(rememberScrollState())
                            .padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 22.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                        footer()
                    }
                }
            }
        }
    }
}

@Composable
internal fun Form(
    title: String, action: String, dismiss: () -> Unit,
    submit: () -> Unit, bottom: Boolean = false, content: @Composable ColumnScope.() -> Unit
) {
    var error by remember { mutableStateOf<String?>(null) }
    HubOverlay(title, dismiss, bottom, footer = {
        HorizontalDivider(color = colors.onSurfaceVariant.copy(alpha = .13f))
        error?.let { Text(it, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), color = colors.error) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HubAction(onClick = dismiss, modifier = Modifier.weight(.42f), secondary = true) { Text("Отмена") }
            HubAction(
                onClick = {
                    try {
                        submit()
                    } catch (e: IllegalArgumentException) {
                        error = e.message?.takeIf { it.any { c -> c in 'А'..'я' } } ?: "Проверьте значения полей"
                    } catch (_: java.time.DateTimeException) {
                        error = "Введите дату в формате ДД.ММ.ГГГГ"
                    }
                },
                modifier = Modifier.weight(.58f), danger = action == "Удалить"
            ) { Text(action) }
        }
    }, content = content)
}

@Composable
internal fun <T> ChoiceSheet(
    title: String, value: T, choices: List<T>, name: (T) -> String, close: () -> Unit,
    leading: (@Composable (T) -> Unit)? = null, choose: (T) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = choices.filter { name(it).contains(query.trim(), true) }
    HubOverlay(title, close, true) {
        if (choices.size > 7) HubField(query, { query = it }, placeholder = { Text("Фильтр...") },
            leadingIcon = { Icon(Icons.Default.Search, null) })
        if (shown.isEmpty()) Caption("Нет данных")
        Group {
            shown.forEach { option ->
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .semantics { selected = option == value }
                    .clickable { choose(option); close() }.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    leading?.invoke(option)
                    Text(name(option), Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp)
                    if (option == value) Icon(Icons.Default.Check, null, tint = colors.primary)
                }
            }
        }
    }
}

@Composable
internal fun <T> Pick(label: String, value: T, choices: List<T>, name: (T) -> String, choose: (T) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
        Surface(onClick = { expanded = true }, shape = fieldShape, color = colors.surface,
            border = BorderStroke(1.dp, colors.onSurfaceVariant.copy(alpha = .16f))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name(value), Modifier.weight(1f), fontSize = 15.sp, lineHeight = 21.sp)
                Icon(Icons.Default.KeyboardArrowDown, null, tint = colors.primary)
            }
        }
    }
    if (expanded) ChoiceSheet(label.removeSuffix(" *"), value, choices, name, { expanded = false }, choose = choose)
}
