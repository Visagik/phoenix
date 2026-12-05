package com.phoenix.app

/**
 * Почему система завершила процесс приложения (ApplicationExitInfo, Android 11+). Нужно для случаев «приложение закрылось само»:
 * падение, ANR, нехватка памяти или новый лимит памяти Android 17 («MemoryLimiter»).
 * Чистая логика: коды причин — числа из ApplicationExitInfo.REASON_*.
 */
object ExitReasons {
    fun reason(code: Int): String = when (code) {
        1 -> "приложение вышло само"
        2 -> "убито сигналом"
        3 -> "системе не хватило памяти"
        4 -> "ПАДЕНИЕ (необработанное исключение)"
        5 -> "ПАДЕНИЕ в нативном коде (ядро)"
        6 -> "ANR: приложение зависло"
        7 -> "ошибка запуска процесса"
        8 -> "изменено разрешение"
        9 -> "чрезмерное использование ресурсов"
        10 -> "закрыто пользователем"
        11 -> "остановлено пользователем (принудительно)"
        12 -> "завершился связанный процесс"
        13 -> "иная причина"
        14 -> "заморожено системой"
        15 -> "изменено состояние пакета"
        16 -> "приложение обновлено"
        else -> "код $code"
    }

    /** Завершения, о которых стоит сообщить в журнале (обычные выходы пользователя и обновления — нет). */
    fun notable(code: Int): Boolean = code in setOf(2, 3, 4, 5, 6, 7, 9, 12, 13, 14)

    /** Лимит памяти Android 17: описание содержит «MemoryLimiter». */
    fun memoryLimiter(description: String): Boolean = description.contains("MemoryLimiter", ignoreCase = true)

    private val cpuRe = Regex("""excessive cpu\s+(\d+)\s+during\s+(\d+)\s+dur=(\d+)\s+limit=(\d+)""", RegexOption.IGNORE_CASE)

    /** «excessive cpu 6540 during 300071 dur=1075384 limit=2» → «процессор 6,5 с за 300 с в фоне (2 %), служба работала 18 мин, предел 2 %». Нет совпадения — null. */
    fun cpuText(description: String): String? {
        val m = cpuRe.find(description) ?: return null
        val cpuMs = m.groupValues[1].toLongOrNull() ?: return null
        val duringMs = m.groupValues[2].toLongOrNull() ?: return null
        val durMs = m.groupValues[3].toLongOrNull() ?: return null
        val limit = m.groupValues[4]
        val share = if (duringMs > 0) Math.round(cpuMs * 100.0 / duringMs) else 0L
        return "процессор ${dec1(cpuMs)} с за ${Math.round(duringMs / 1000.0)} с в фоне ($share %), служба работала ${spanText(durMs)}, предел $limit %"
    }

    private fun dec1(ms: Long): String { val t = Math.round(ms / 100.0); return "${t / 10},${t % 10}" }

    private fun spanText(ms: Long): String {
        val min = Math.round(ms / 60000.0)
        return when {
            ms < 60_000 -> "${Math.round(ms / 1000.0)} с"
            min < 60 -> "$min мин"
            else -> "${min / 60} ч ${min % 60} мин"
        }
    }

    /** [stateSummary] — то, что процесс сам записал о себе перед гибелью ([ExitState]); null — записи нет. */
    fun line(code: Int, description: String, importance: Int, rssKb: Long, stateSummary: ByteArray? = null, withState: Boolean = false): String {
        val tail = buildString {
            val cpu = cpuText(description)
            if (cpu != null) append(" · ").append(cpu)
            else if (description.isNotBlank()) append(" · ").append(description.take(160))
            if (memoryLimiter(description)) append(" · ЛИМИТ ПАМЯТИ Android 17: приложению ограничили память")
            if (rssKb > 0) append(" · память ${rssKb / 1024} МБ")
            append(" · важность ").append(importance)
            if (withState) append(" · в момент завершения: ").append(ExitState.decode(stateSummary))
        }
        return "EXIT: прошлый процесс завершён: ${reason(code)}$tail"
    }

    /** Из трассы ANR: что делал главный поток («main» и первые кадры стека нашего пакета) — одной строкой. */
    fun anrSummary(trace: String, max: Int = 600): String {
        val lines = trace.lines()
        val start = lines.indexOfFirst { it.startsWith("\"main\"") }
        if (start < 0) return "трасса получена, главный поток не найден"
        val frames = lines.drop(start + 1).takeWhile { it.isNotBlank() }.filter { it.trim().startsWith("at ") }.map { it.trim().removePrefix("at ") }
        val ours = frames.filter { it.startsWith("com.phoenix") || it.startsWith("com.v2ray") }.take(4)
        val top = frames.take(3)
        return ("главный поток: " + top.joinToString(" ← ") + if (ours.isNotEmpty()) " | наш код: " + ours.joinToString(" ← ") else "").take(max)
    }
}
