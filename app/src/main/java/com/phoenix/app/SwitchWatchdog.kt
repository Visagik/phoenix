package com.phoenix.app

/** Сторож смены сервера (разбор 3.9.68, П1): пора ли написать «смена идёт уже N с». */
object SwitchWatchdog {
    /** Запас сверх общего времени смены: этапы укладываются в него, зависший вызов — нет. */
    const val GRACE_MS = 60_000L

    fun due(startedAt: Long, now: Long, budget: Long): Boolean = now - startedAt > budget + GRACE_MS
}
