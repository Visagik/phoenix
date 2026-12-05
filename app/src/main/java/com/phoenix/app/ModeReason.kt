package com.phoenix.app

/**
 * Почему сменился режим, одной строкой для `MODE: режим «X» → «Y»`. Тот, кто пишет режим в файл, сообщает причину ([note]) —
 * в памяти, без таймеров; строка смены берёт последнюю причину не старше [FRESH_MS]. Число смен за 3 мин — для случая, когда сеть дёргается.
 */
object ModeReason {
    const val HINT = "подсказка по сети"
    const val MEASURE = "замер"
    const val RETURN = "возврат к привычному"
    const val MANUAL = "выбор в приложении"
    const val FRESH_MS = 60_000L
    const val WINDOW_MS = 3 * 60_000L

    private val lock = Any()
    private var reason = ""
    private var reasonAt = 0L
    private val times = ArrayList<Long>()

    fun note(why: String, now: Long) = synchronized(lock) {
        reason = why; reasonAt = now
        times += now
        while (times.size > 20) times.removeAt(0)
    }

    /** «подсказка по сети» или «замер, 3-я смена за 3 мин»; без свежей причины — «причина не указана». */
    fun describe(now: Long): String = synchronized(lock) {
        val base = if (reason.isNotEmpty() && now - reasonAt in 0..FRESH_MS) reason else "причина не указана"
        val n = times.count { now - it in 0..WINDOW_MS }
        if (n >= 2) "$base, $n-я смена за ${WINDOW_MS / 60_000} мин" else base
    }

    internal fun resetForTest() = synchronized(lock) { reason = ""; reasonAt = 0L; times.clear() }
}
