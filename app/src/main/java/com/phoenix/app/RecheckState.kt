package com.phoenix.app

import kotlinx.coroutines.flow.MutableStateFlow

// Состояние перепроверки для интерфейса (вынесено из Recheck.kt: общий файл, без WorkManager).

/** Состояние полной перепроверки для интерфейса. */
object RecheckState {
    val running = MutableStateFlow(false)
    val progress = MutableStateFlow("")

    /** Подробности хода: пусто, пока перепроверка не идёт или ещё не проверен ни один сервер. */
    val detail = MutableStateFlow<RecheckDetail?>(null)

    /** Последний запуск остановился по времени, не дойдя до конца круга (не из-за ошибки и не вами): стоит продолжить. */
    @Volatile var roundOpen = false

    /** Итог последнего запуска числами (шаг 39): по нему решается предупреждение «в белых нет рабочих серверов». */
    @Volatile var outcome: RecheckOutcome? = null
}
