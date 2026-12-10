package com.phoenix.app

/**
 * Очередь загрузок по хосту (шаг 40, п. 4): gitverse.ru отвечал 429 при одновременной загрузке пяти источников.
 * Для «капризных» хостов — не больше 1 загрузки одновременно, пауза между запросами; при 429 один повтор через Retry-After.
 * Все константы здесь.
 */
object HostPacing {
    /** Хосты, на которых очередь включена с самого начала сбора; остальные попадают сюда после первого 429. */
    val PACED_HOSTS: Set<String> = setOf("gitverse.ru")

    /** Пауза между запросами к одному хосту. */
    const val GAP_MS = 1_500L

    /** Если Retry-After нет или не число секунд. */
    const val DEFAULT_RETRY_MS = 5_000L

    /** Не ждём дольше (сбор ограничен по времени). */
    const val MAX_RETRY_MS = 30_000L

    /** Повтор после 429: ровно один. */
    const val RETRIES_AFTER_429 = 1

    fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').lowercase()

    /** Хост или его поддомен входит в [hosts]. */
    fun matches(host: String, hosts: Set<String>): Boolean = hosts.any { host == it || host.endsWith(".$it") }

    /** Сколько ждать перед запросом: [lastEndAt] — когда закончился прошлый запрос к хосту (0 — не было). */
    fun delayMs(lastEndAt: Long, nowMs: Long, gapMs: Long = GAP_MS): Long = if (lastEndAt <= 0L) 0L else maxOf(0L, lastEndAt + gapMs - nowMs)

    /** Retry-After в секундах → мс (не короче 1 с и не длиннее [MAX_RETRY_MS]); нет или дата — [DEFAULT_RETRY_MS]. */
    fun retryAfterMs(header: String?): Long {
        val sec = header?.trim()?.toLongOrNull() ?: return DEFAULT_RETRY_MS
        return (sec * 1000).coerceIn(1_000L, MAX_RETRY_MS)
    }

    /**
     * Модель очереди для проверки: запросы [requests] (хост → длительность) идут в заданном порядке, по одному на хост,
     * хосты независимы. Возвращает моменты начала каждого запроса.
     */
    fun schedule(requests: List<Pair<String, Long>>, gapMs: Long = GAP_MS): List<Long> {
        val freeAt = HashMap<String, Long>()
        return requests.map { (host, dur) ->
            val start = freeAt[host]?.let { it + gapMs } ?: 0L
            freeAt[host] = start + dur
            start
        }
    }
}
