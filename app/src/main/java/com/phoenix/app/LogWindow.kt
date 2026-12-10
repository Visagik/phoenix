package com.phoenix.app

/** Окно журнала на экране (шаг 40, п. 8): последние строки, расширяется по кнопке «Старее». Чистая логика. */
object LogWindow {
    const val FIRST = 4_000
    const val MAX = 40_000
    private const val STEP = 3

    fun next(current: Int): Int = (current * STEP).coerceAtMost(MAX)

    /** Кнопка нужна, пока окно заполнено целиком (строк столько же, сколько просили) и не достигнут предел. */
    fun canGrow(window: Int, loaded: Int): Boolean = window < MAX && loaded >= window
}
