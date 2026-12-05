package com.phoenix.app

/** Откуда пришла команда «Отключить» (для строки «VPN: отключено (…)»). Чистая логика. */
object DisconnectFrom {
    const val APP = "app"
    const val NOTIFICATION = "notification"
    const val TILE = "tile"
    const val SHORTCUT = "shortcut"
    const val SYSTEM = "system"

    /** Повторное отключение пишется в журнал не чаще раза в это время. */
    const val REPEAT_QUIET_MS = 10_000L

    fun label(code: String?): String = when (code) {
        APP -> "кнопка в окне"
        NOTIFICATION -> "кнопка в уведомлении"
        TILE -> "плитка"
        SHORTCUT -> "ярлык"
        SYSTEM -> "система отозвала VPN"
        else -> "источник не указан"
    }

    fun mayLogRepeat(lastLoggedAt: Long, now: Long): Boolean = lastLoggedAt <= 0L || now - lastLoggedAt >= REPEAT_QUIET_MS

    fun repeatLine(code: String?): String = "VPN: повторное отключение (${label(code)}) — уже отключено"
}
