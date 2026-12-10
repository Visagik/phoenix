package com.phoenix.app

/**
 * Экономия батареи на мобильной сети с выключенным экраном (шаг 40, п. 9). Чистые решения, без Android.
 *
 * Правила (skill android-background-work: фоновая работа редкая и собранная вместе, без циклов повторов):
 *  - автоматическая перепроверка при «мобильная сеть + экран выключен + не заряжается» — не больше [RECHECK_CAP] лучших по рейтингу
 *    за круг; полная — на Wi-Fi или на зарядке; ручная не меняется;
 *  - повторная проверка связи после неудачи в тех же условиях — через [CONFIRM_SLOW_MS], а не через 4 с. Решение о смене сервера
 *    по числу неудач не меняется, только позже по времени.
 */
object MobileEconomy {
    const val RECHECK_CAP = 50
    const val CONFIRM_FAST_MS = 4_000L
    const val CONFIRM_SLOW_MS = 20_000L

    /** Телефон «экономит»: мобильная сеть, экран выключен, не на зарядке. */
    fun saving(mobile: Boolean, screenOn: Boolean, charging: Boolean): Boolean = mobile && !screenOn && !charging

    /** Сколько серверов за круг автоматической перепроверки (Int.MAX_VALUE — без ограничения). */
    fun recheckCap(manual: Boolean, mobile: Boolean, screenOn: Boolean, charging: Boolean): Int =
        if (!manual && saving(mobile, screenOn, charging)) RECHECK_CAP else Int.MAX_VALUE

    /** Пауза перед повторной проверкой связи после неудачи (которая подтверждает неудачу, а не ждёт календарный срок). */
    fun confirmDelayMs(mobile: Boolean, screenOn: Boolean, charging: Boolean = false): Long =
        if (saving(mobile, screenOn, charging)) CONFIRM_SLOW_MS else CONFIRM_FAST_MS

    /** Своим фоновым запросам (цели, определение режима, замеры) лучше идти сразу после проверки связи, пока радио уже включено. */
    fun batchWithHealth(mobile: Boolean, screenOn: Boolean, charging: Boolean): Boolean = saving(mobile, screenOn, charging)
}
