package dev.pinkerton.shmhub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun UserActionForm(
    connection: ShmConnection, user: UserProfile, kind: ProfileAction, close: () -> Unit,
    complete: (ProfileResult, CabinetAddress?) -> Unit
) {
    var amount by remember { mutableStateOf("") }
    var comment by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf("") }
    var force by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf<ProfileCommand?>(null) }
    var submitted by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf<CabinetAddress?>(null) }
    var error by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val sending = submitted && connection.busy
    val destructive = kind == ProfileAction.DELETE
    val isPay = kind == ProfileAction.PAY
    val financial = isPay || kind == ProfileAction.BONUS
    val ready = when (kind) {
        ProfileAction.DELETE -> confirmation == "delete" && (force || user.editBalanceIsZero())
        ProfileAction.CABINET -> address != null
        ProfileAction.PASSWORD -> password.isNotBlank() && repeated.isNotBlank()
        else -> amount.isNotBlank()
    }

    fun leave() {
        when {
            sending -> return
            submitted || command == null -> close()
            else -> {
                command = null
                if (destructive) confirmation = ""
            }
        }
    }

    fun review() {
        val sum = if (financial) manualAmount(amount) else null
        if (kind == ProfileAction.PASSWORD) {
            require(password.codePointCount(0,password.length) in 6..128) { "Пароль должен содержать от 6 до 128 символов" }
            require(password == repeated) { "Пароли не совпадают" }
            visible = false
        }
        error = ""
        command = ProfileCommand(kind,user.id,user.login,user.balance,sum,comment,password,force,address,confirmation)
    }

    HubOverlay(kind.title,::leave,bottom = false,secure = true,footer = {
        HorizontalDivider(color = colors.surfaceVariant)
        if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
        val issue = if (submitted && !sending) connection.error else error
        if (issue.isNotEmpty()) Text(issue,Modifier.padding(14.dp),color = colors.error)
        Row(Modifier.fillMaxWidth().padding(14.dp),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HubAction(::leave,Modifier.weight(1f),secondary = true,enabled = !sending) {
                Text(if (submitted) "Закрыть" else if (command == null) "Отмена" else "Назад")
            }
            if (!submitted || sending) HubAction({
                focus.clearFocus()
                val action = command
                if (action == null) {
                    try {
                        review()
                    } catch (e: IllegalArgumentException) {
                        error = e.message.orEmpty()
                    }
                } else if (!submitted) {
                    submitted = true
                    connection.profileAction(action) { complete(it,address) }
                }
            },Modifier.weight(1.45f),danger = destructive || command?.amount?.signum() == -1,
                enabled = ready && !connection.busy && !submitted) {
                Text(if (sending) "Отправка…" else if (command == null) "Проверить" else kind.confirm)
            }
        }
    }) {
        Caption(connection.server?.origin().orEmpty())
        Group {
            Item("Пользователь #${user.id}",user.name.ifBlank { user.login })
            if (user.login.isNotBlank()) FieldRow("Логин",user.login)
            if (isPay || destructive) FieldRow("Баланс",user.balance)
            if (kind == ProfileAction.BONUS || destructive) FieldRow("Бонусы",user.bonus)
        }
        val checked = command
        if (financial) {
            val label = if (isPay) "Сумма" else "Сумма бонуса"
            if (isPay) Group { FieldRow("Платёжная система","manual") }
            if (checked == null) {
                HubField(amount,{ amount = it.take(24); error = "" },label = "$label *",placeholder = { Text("0.00") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    trailingIcon = { TextButton({ amount = if (amount.startsWith("-")) amount.drop(1)
                        else "-" + amount.removePrefix("+") }) { Text("±") } })
                HubField(comment,{ comment = it },label = "Комментарий",singleLine = false)
            } else {
                val sum = requireNotNull(checked.amount)
                Group {
                    FieldRow(label, if (isPay) sum.rubles() else sum.toPlainString())
                    if (comment.isNotBlank()) Item("Комментарий",comment)
                }
                if (sum.signum() < 0) Text(if (isPay) "Сумма уменьшит баланс." else "Сумма уменьшит бонусы.",color = colors.error)
                if (isPay) Caption("SHM зарегистрирует ручной платеж и обработает связанные события.")
            }
        }
        if (kind == ProfileAction.PASSWORD) {
            if (checked == null) {
                val mask = if (visible) VisualTransformation.None else PasswordVisualTransformation()
                val options = KeyboardOptions(keyboardType = KeyboardType.Password,autoCorrectEnabled = false)
                HubField(password,{ password = it; error = "" },label = "Новый пароль *",
                    visualTransformation = mask,keyboardOptions = options)
                HubField(repeated,{ repeated = it; error = "" },label = "Подтвердите пароль *",
                    visualTransformation = mask,keyboardOptions = options)
                Flag("Показать пароль",visible) { visible = it }
                HubAction({
                    password = generateUserPassword()
                    repeated = password
                    visible = true
                    error = ""
                },secondary = true) { Text("Сгенерировать безопасный пароль") }
            }
            Text("При смене пароля SHM завершит сеансы этого пользователя.")
        }
        if (destructive) {
            Text("Удаление пользователя и связанных записей необратимо.",color = colors.error)
            if (checked == null) {
                Flag("Принудительно",force) { force = it; confirmation = "" }
                if (force) Text("Удалить даже при ненулевом балансе или наличии услуг.",color = colors.error)
                else Caption("Обычное удаление доступно при нулевом балансе и отсутствии услуг.")
                HubField(confirmation,{ confirmation = it },label = "Введите «delete» для подтверждения",
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            } else {
                Text(if (force) "Принудительно удалить пользователя #${user.id} вместе с услугами и историей?"
                    else "Удалить пользователя #${user.id}?",color = colors.error)
            }
        }
        if (kind == ProfileAction.CABINET) {
            if (!cabinetSupported()) Text("Для отдельного кабинета обновите Android System WebView.",color = colors.error)
            else {
                CardData(connection,user.id,0,fetch = { it.cabinetAddress() }) { destination ->
                    LaunchedEffect(destination) { address = destination }
                    Group { Item("Личный кабинет",destination.origin) }
                }
                Text("SHM создаст отдельный сеанс для этого пользователя. Проверьте адрес кабинета перед входом.")
            }
        }
    }
}

private fun UserProfile.editBalanceIsZero() = balance.filter { it.isDigit() }.let { digits ->
    digits.isNotEmpty() && digits.all { it == '0' }
}
