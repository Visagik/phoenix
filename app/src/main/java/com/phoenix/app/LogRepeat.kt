package com.phoenix.app

/**
 * Сжатие повторов в журнале: одинаковые строки подряд не пишутся, а считаются; потом одна строка `… (повторилось N раз за M с)`.
 * Без таймеров: итог пишется, когда приходит другая строка или проходит [WINDOW_MS] со времени первой записи этой строки.
 * Состояние общее на файл журнала и живёт под тем же замком, что запись ([Storage.log]). Счётчик, оставшийся в памяти при гибели процесса, теряется.
 */
/** Строка к записи: время (мс) и текст без времени. */
data class TimedLine(val at: Long, val text: String)

class LogRepeat(private val remember: Int = REMEMBER, private val windowMs: Long = WINDOW_MS) {
    private class Entry(val text: String, var firstAt: Long) {
        var extra = 0
        var lastAt = firstAt
    }

    private val recent = ArrayList<Entry>()

    /**
     * Что записать вместо [text] (уже после LogMask), по порядку, каждая строка со своим временем: итогу повторов — время последнего повтора. Пустой список — строку не писать (повтор посчитан).
     * @param now время в миллисекундах (любые часы, главное — возрастающие)
     */
    fun accept(text: String, now: Long): List<TimedLine> {
        val out = ArrayList<TimedLine>()
        if (exempt(text)) {
            flushAll(out)
            out += TimedLine(now, text)
            return out
        }
        val hit = recent.firstOrNull { it.text == text }
        if (hit != null && now - hit.firstAt < windowMs) {
            hit.extra++
            hit.lastAt = now
            return out
        }
        // другая строка (или срок вышел): сначала итоги накопленных повторов, потом новая
        flushAll(out)
        if (hit != null) recent.remove(hit)
        recent += Entry(text, now)
        while (recent.size > remember) recent.removeAt(0)
        out += TimedLine(now, text)
        return out
    }

    private fun flushAll(out: MutableList<TimedLine>) {
        for (e in recent) {
            if (e.extra > 0) {
                out += TimedLine(e.lastAt, "${e.text} (повторилось ${e.extra} раз за ${(e.lastAt - e.firstAt + 500) / 1000} с)")
                e.extra = 0
                e.firstAt = e.lastAt
            }
        }
    }

    companion object {
        const val REMEMBER = 4
        const val WINDOW_MS = 60_000L

        private val EXEMPT_PREFIX = listOf("EXIT:", "ENV:", "VPN:", "DOWNTIME:", "CRASH")

        /** Не сжимаются: EXIT, ENV, VPN:, DOWNTIME, CRASH, любые ошибки. */
        fun exempt(text: String): Boolean =
            EXEMPT_PREFIX.any { text.startsWith(it) } || text.contains("ERROR") || text.contains("ошибк", ignoreCase = true)
    }
}
