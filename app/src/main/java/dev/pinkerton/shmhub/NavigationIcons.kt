package dev.pinkerton.shmhub

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource

@DrawableRes
fun iconForRoute(route: String): Int = when (route) {
    homePage -> R.drawable.ic_house
    "Аналитика" -> R.drawable.ic_chart_no_axes_combined
    usersPage -> R.drawable.ic_user_round
    profilesPage -> R.drawable.ic_contact_round
    accountsPage -> R.drawable.ic_at_sign
    "Пользователи/Группы" -> R.drawable.ic_users_round
    "Пользователи/Персональные данные" -> R.drawable.ic_book_user
    "Пользователи/Услуги пользователей" -> R.drawable.ic_user_round_cog
    "Пользователи/Списания" -> R.drawable.ic_receipt_text
    payPage -> R.drawable.ic_credit_card
    "Пользователи/Бонусы" -> R.drawable.ic_gift
    "Пользователи/Хранилище" -> R.drawable.ic_database
    "Пользователи/Промокоды" -> R.drawable.ic_ticket_percent
    "Услуги" -> R.drawable.ic_layers
    "Услуги/Каталог" -> R.drawable.ic_book_open
    "Услуги/События" -> R.drawable.ic_zap
    "Сервера" -> R.drawable.ic_server
    "Сервера/Список" -> R.drawable.ic_list
    "Сервера/Группы" -> R.drawable.ic_network
    "Сервера/Ключи" -> R.drawable.ic_key_round
    tasksPage -> R.drawable.ic_list_checks
    "Задачи/Очереди" -> R.drawable.ic_list_ordered
    "Задачи/Текущие задачи" -> R.drawable.ic_activity
    "Задачи/Архив задач" -> R.drawable.ic_history
    "Настройки" -> R.drawable.ic_settings
    "Настройки/Шаблоны" -> R.drawable.ic_file_code2
    "Настройки/Конфигурация" -> R.drawable.ic_sliders_horizontal
    "Настройки/Логи API" -> R.drawable.ic_scroll_text
    "Топология" -> R.drawable.ic_waypoints
    "SHM Cloud" -> R.drawable.ic_cloud
    "SHM Cloud/Подписка" -> R.drawable.ic_badge_check
    "SHM Cloud/Платежные системы" -> R.drawable.ic_wallet
    "SHM Cloud/Конвертер валют" -> R.drawable.ic_currency
    menuPage -> R.drawable.ic_menu
    panelPage -> R.drawable.ic_panel_bottom
    else -> error("Для маршрута $route не назначен значок")
}

@Composable
fun pageIcon(route: String) = ImageVector.vectorResource(iconForRoute(route))
