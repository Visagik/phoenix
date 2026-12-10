package com.phoenix.app

/**
 * Источники с низкой долей живых (шаг 38, п. 8): доля ниже 3 % [STREAK] проверок подряд — источник уходит в конец очереди
 * проверки (не удаляется); поднялась выше — отметка снимается.
 */
object LowShare {
    const val PERCENT = 3.0
    const val STREAK = 3

    /** Меньше стольки проверенных — доля ненадёжна, серия не меняется. */
    const val MIN_CHECKED = 30

    /** [stats]: источник → (живых, проверено). Источники, которых нет в [stats], из серий выпадают. */
    fun update(prev: Map<String, Int>, stats: Map<String, Pair<Int, Int>>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for ((url, s) in stats) {
            val (alive, checked) = s
            val before = prev[url] ?: 0
            out[url] = when {
                checked < MIN_CHECKED -> before
                alive * 100.0 / checked < PERCENT -> before + 1
                else -> 0
            }
        }
        return out.filterValues { it > 0 }
    }

    fun flagged(streaks: Map<String, Int>): Set<String> = streaks.filterValues { it >= STREAK }.keys

    /** Ключи конфигов, которые есть только в помеченных источниках (если есть и в нормальном — идёт как обычно). */
    fun lowIds(members: Map<String, Set<String>>, flagged: Set<String>): Set<String> {
        if (flagged.isEmpty()) return emptySet()
        val normal = HashSet<String>()
        for ((url, ids) in members) if (url !in flagged) normal += ids
        val out = HashSet<String>()
        for (url in flagged) for (id in members[url].orEmpty()) if (id !in normal) out += id
        return out
    }

    /** Помеченные уходят в конец очереди, порядок внутри групп сохраняется. */
    fun <T> reorder(list: List<T>, low: Set<String>, idOf: (T) -> String): List<T> =
        if (low.isEmpty()) list else list.filter { idOf(it) !in low } + list.filter { idOf(it) in low }

    fun encode(streaks: Map<String, Int>): String = streaks.entries.joinToString("\n") { "${it.key.replace('\t', ' ')}\t${it.value}" } + "\n"

    fun decode(text: String): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (line in text.lines()) {
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) continue
            val n = line.substring(tab + 1).trim().toIntOrNull() ?: continue
            out[line.substring(0, tab)] = n
        }
        return out
    }
}
