package com.phoenix.app

/**
 * Что и в каком порядке собирать и откуда качать (шаг 38, пп. 2 и 7). Чистая логика, без Android.
 */
object CollectPlan {
    /** Российские хостинги: при белых списках открываются, когда GitHub закрыт. Порядок внутри списка не важен. */
    val RU_HOSTS = listOf("hub.mos.ru", "gitverse.ru", "gitflic.ru", "translate.yandex.ru")

    /** Какие режимы собирать: сначала текущий, затем другой. В Lite режим один — «Чёрные списки». */
    fun modes(current: Mode, lite: Boolean): List<Mode> =
        if (lite) listOf(current) else listOf(current) + Mode.entries.filter { it != current }

    private fun host(url: String): String {
        val noScheme = url.substringAfter("://", url)
        return noScheme.substringBefore('/').substringBefore('?').substringAfterLast('@').substringBefore(':').lowercase()
    }

    fun isRussianHost(url: String): Boolean = host(url).let { h -> RU_HOSTS.any { h == it || h.endsWith(".$it") } }

    fun isGithub(url: String): Boolean = host(url).let { h ->
        h == "github.com" || h == "raw.githubusercontent.com" || h == "gist.githubusercontent.com" || h.endsWith(".github.io") || h.endsWith(".githubusercontent.com")
    }

    /** Очередь источников белых: сначала российские хостинги, затем остальные; порядок внутри групп сохраняется. Это единственное место сортировки. */
    fun whiteQueue(urls: List<String>): List<String> {
        val (ru, other) = urls.partition { isRussianHost(it) }
        return ru + other
    }

    /** Очередь для режима: белые — российские первыми, чёрные — как есть. */
    fun queue(mode: Mode, urls: List<String>): List<String> = if (mode == Mode.WHITELIST) whiteQueue(urls) else urls

    /**
     * GitHub при белых списках часто закрыт напрямую, но открывается через рабочий туннель: при белых и живом туннеле такие источники
     * идут сразу через него (прямая попытка — вторым путём). [vpnUsable] — туннель есть и сеть есть.
     */
    fun githubViaVpnFirst(mode: Mode, url: String, vpnUsable: Boolean): Boolean = mode == Mode.WHITELIST && vpnUsable && isGithub(url)
}

/** Запас белых, пока сеть открыта (пункт 7). */
object WhiteReserve {
    const val EVERY_MS = 24 * 60 * 60_000L
    const val WARN_GAP_MS = 60 * 60_000L

    /** Пора ли качать источники белых и делать лёгкую проверку: режим чёрных, не Lite, прошли сутки. */
    fun due(current: Mode, lite: Boolean, lastAt: Long, nowMs: Long): Boolean =
        !lite && current == Mode.BLACKLIST && (lastAt <= 0L || nowMs - lastAt >= EVERY_MS || nowMs < lastAt)

    /** Предупредить «в белых нет рабочих серверов»: режим белых, живых нет, не чаще раза в час. */
    fun shouldWarn(current: Mode, alive: Int, lastWarnAt: Long, nowMs: Long): Boolean =
        current == Mode.WHITELIST && alive <= 0 && (lastWarnAt <= 0L || nowMs - lastWarnAt >= WARN_GAP_MS || nowMs < lastWarnAt)

    /** «Проверенные в белых»: ключи, которые хоть раз работали в режиме белых; в пул они переносятся без ограничения по возрасту. Потолок размера. */
    const val PROVEN_CAP = 3000

    fun mergeProven(old: Set<String>, aliveNow: Collection<String>): Set<String> {
        val out = LinkedHashSet(old)
        out.addAll(aliveNow)
        // при переполнении старейшие (первые в порядке добавления) уходят
        return if (out.size <= PROVEN_CAP) out else out.toList().takeLast(PROVEN_CAP).toCollection(LinkedHashSet())
    }
}
