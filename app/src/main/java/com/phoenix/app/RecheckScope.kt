package com.phoenix.app

/**
 * Перепроверка берёт конфиги только своего режима (шаг 38, п. 3). Журнал: «5739 белых» шли в перепроверку в режиме чёрных.
 * Конфиг режима — тот, что пришёл из источников этого режима; хранится в папке режима. Конфиг, пришедший из источников обоих режимов,
 * лежит в обеих папках и проверяется в каждом режиме как свой.
 */
object RecheckScope {
    data class Result<T>(val groups: List<Pair<Mode, List<T>>>, val skippedForeign: Int)

    /** Оставляет группы режима [mode]; чужие отбрасываются, их размер считается как пропущенные. */
    fun <T> apply(mode: Mode, groups: List<Pair<Mode, List<T>>>): Result<T> {
        val own = groups.filter { it.first == mode }
        val skipped = groups.filter { it.first != mode }.sumOf { it.second.size }
        return Result(own, skipped)
    }

    private fun genitive(m: Mode) = if (m == Mode.WHITELIST) "белых" else "чёрных"

    /** Строка журнала: «режим Чёрные списки, конфигов 1200 (белых 5739 пропущено)». */
    fun line(mode: Mode, count: Int, skippedForeign: Int): String {
        val other = Mode.entries.first { it != mode }
        return "режим ${mode.title}, конфигов $count" + (if (skippedForeign > 0) " (${genitive(other)} $skippedForeign пропущено)" else "")
    }
}
