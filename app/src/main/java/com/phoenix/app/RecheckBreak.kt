package com.phoenix.app

/**
 * Перепроверка «на перелом» (шаг 38, п. 6): когда находки живых почти кончились, а живых уже достаточно, общую проверку
 * останавливают, проверяют цели на найденных живых и продолжают с того же места. Все пороги — здесь.
 */
object RecheckBreak {
    /** Окно: последние столько проверенных конфигов. */
    const val WINDOW = 300

    /** Меньше одного живого на 100 проверенных: в окне это меньше [WINDOW] / [PER_ALIVE] живых. */
    const val PER_ALIVE = 100

    /** Живых уже достаточно (от) — нижняя граница диапазона 50–100. Верхней границы нет: чем больше живых, тем меньше нужен остаток. */
    const val MIN_ALIVE = 50

    /** Перелом за круг не больше одного раза: после проверки целей общая проверка идёт до конца. */
    const val MAX_PER_ROUND = 1

    /** На первом запуске после перелома ещё столько ждём без изменения набора целей (человек выбирает цели на карточке). */
    const val FIRST_RUN_WAIT_MS = 30_000L

    /** [checked] — проверено в круге, [alive] — живых в круге, [checkedAtMark]/[aliveAtMark] — те же числа в начале окна, [breaksDone] — переломов уже было. */
    fun decide(checked: Int, alive: Int, checkedAtMark: Int, aliveAtMark: Int, breaksDone: Int): Boolean {
        if (breaksDone >= MAX_PER_ROUND) return false
        if (alive < MIN_ALIVE) return false
        val window = checked - checkedAtMark
        if (window < WINDOW) return false
        val found = alive - aliveAtMark
        return found * PER_ALIVE < window
    }

    /** Сколько ждать перед проверкой целей: на первом запуске 30 с, потом сразу. */
    fun waitMs(firstRun: Boolean): Long = if (firstRun) FIRST_RUN_WAIT_MS else 0L
}
