package com.phoenix.app

/**
 * Итог дня без таймера: счётчики в памяти процесса; при первой записи журнала в новую дату перед ней пишется `DAY: …` за прошлый день.
 * Если процесс запущен посреди того дня, часть счётчиков потеряна — это помечается. Всё, что пропало при гибели процесса, не восстанавливается.
 */
object DayStats {
    private val lock = Any()
    private var day: String? = null
    private var startedMidDay = false
    private var cpuBase = 0L
    private var switches = 0
    private var rechecks = 0
    private var downs = 0
    private var downSec = 0L
    private var exits = 0
    private var sleeps = 0
    private var sleepMs = 0L

    fun onSwitch() = synchronized(lock) { switches++; Unit }
    fun onRecheck() = synchronized(lock) { rechecks++; Unit }
    fun onDowntime(sec: Long) = synchronized(lock) { downs++; downSec += sec.coerceAtLeast(0L); Unit }
    fun onExit() = synchronized(lock) { exits++; Unit }
    fun onSleep(ms: Long) = synchronized(lock) { sleeps++; sleepMs += ms.coerceAtLeast(0L); Unit }

    /**
     * Вызывается при каждой записи в журнал: сравнение строки даты (бесплатно). Возвращает строку итога прошлого дня (без «DAY: »),
     * если дата сменилась; иначе null. [cpuNowMs] — процессорное время процесса с его старта.
     */
    fun check(today: String, cpuNowMs: Long): String? = synchronized(lock) {
        val d = day
        if (d == null) { day = today; startedMidDay = true; cpuBase = 0L; return null }
        if (d == today) return null
        val text = "${label(d)} — простоев $downs, всего ${durSec(downSec)} · смен сервера $switches · перепроверок $rechecks · " +
            "процессор процесса ${PauseVerdict.durText((cpuNowMs - cpuBase).coerceAtLeast(0L))} · завершений процесса $exits" +
            (if (sleeps > 0) " · ночной сон телефона $sleeps раз, всего ${PauseVerdict.durText(sleepMs)}" else "") +
            (if (startedMidDay) " (часть дня без данных: процесс перезапускался)" else "")
        day = today; startedMidDay = false; cpuBase = cpuNowMs
        switches = 0; rechecks = 0; downs = 0; downSec = 0; exits = 0; sleeps = 0; sleepMs = 0
        text
    }

    /** «2026-12-03» → «03.12». */
    fun label(isoDay: String): String = if (isoDay.length >= 10) "${isoDay.substring(8, 10)}.${isoDay.substring(5, 7)}" else isoDay

    private fun durSec(s: Long): String = when {
        s >= 3600 -> "${s / 3600} ч ${(s % 3600) / 60} мин ${s % 60} с"
        s >= 60 -> "${s / 60} мин ${s % 60} с"
        else -> "$s с"
    }

    internal fun resetForTest() = synchronized(lock) {
        day = null; startedMidDay = false; cpuBase = 0L; switches = 0; rechecks = 0; downs = 0; downSec = 0; exits = 0; sleeps = 0; sleepMs = 0
    }
}
