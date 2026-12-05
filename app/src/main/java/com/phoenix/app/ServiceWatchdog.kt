package com.phoenix.app

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Сторож смены сервера (шаг 8 этапа 1 версии 3.9.69; разбор 3.9.68, П1: смена зависла на 8 минут, `opLock` был занят, в журнале тишина).
 * Если смена идёт дольше общего времени и минуты (`SwitchWatchdog.due`), один раз пишет, сколько она идёт и на каком этапе (`switchStage`).
 * Только пишет: вызовы ядра не прерывает. Отменяется в `finally` смены.
 */
internal fun PhoenixVpnService.startSwitchWatchdog(forced: Boolean): Job {
    val startedAt = System.currentTimeMillis()
    val budget = FailoverBudget.totalMs(forced, NetInfo.kind(this) == NetInfo.Kind.MOBILE)
    val tag = if (forced) "SWITCH" else "FAILOVER"
    switchStage = ""
    return scope.launch {
        while (true) {
            delay(5_000L)
            val now = System.currentTimeMillis()
            if (SwitchWatchdog.due(startedAt, now, budget)) {
                storage.log("$tag: смена идёт уже ${(now - startedAt) / 1000} с, последний этап: ${switchStage.ifEmpty { "подготовка" }}")
                break
            }
        }
    }
}
