package com.phoenix.app

/**
 * Смена сервера в белых списках (шаг 42). Чистая логика, без Android.
 *
 * Журнал 09.12 (МегаФон, белые, экран выключен): 27 минут без связи. Текущий сервер умер, каждый поиск за 60 с перебирал 1200–2900 из 8491
 * заведомо закрытых зарубежных конфигов (TCP не открывался у 99,5 %), а рабочие белые серверы сидели в карантине («упал вскоре после выбора»).
 * Первый же сервер из карантина заработал за 8 с.
 */
object WhiteOrder {
    /** Группы поиска: 1 — работали в белых в этой сети за 24 ч или «проверенные в белых»; 2 — российские адреса и хостинги; 3 — остальное. */
    const val G_WORKED = 1
    const val G_RUSSIAN = 2
    const val G_REST = 3

    /** Окно «работал в этой сети». */
    const val WORKED_MS = 24 * 3_600_000L

    /** Российские хостинги источников: серверы оттуда в белых списках живут чаще. */
    val RU_HOSTS = listOf("hub.mos.ru", "gitverse.ru", "gitflic.ru")

    fun russianSource(sourceUrl: String?): Boolean {
        val h = sourceUrl?.substringAfter("://")?.substringBefore('/')?.lowercase() ?: return false
        return RU_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /** Адрес сервера в российской зоне. */
    fun russianHost(host: String): Boolean = host.lowercase().let { it.endsWith(".ru") || it.endsWith(".su") || it.endsWith(".xn--p1ai") }

    /**
     * Группа сервера. Карантин в белых понижает, а не исключает: одна неудача (strikes ≤ 1) группу не меняет;
     * суточный карантин после третьей неудачи ([longQuarantine]) уводит в группу 3.
     */
    fun group(workedHere: Boolean, provenWhite: Boolean, russian: Boolean, longQuarantine: Boolean): Int = when {
        longQuarantine -> G_REST
        workedHere || provenWhite -> G_WORKED
        russian -> G_RUSSIAN
        else -> G_REST
    }

    /** Работал ли в этой сети за последние сутки: были удачи, надёжность не ниже половины, последняя запись не старше [WORKED_MS]. */
    fun workedRecently(ok: Int, reliability: Double, lastAt: Long, now: Long): Boolean = ok > 0 && reliability >= 0.5 && now - lastAt in 0..WORKED_MS

    /**
     * Порядок поиска: группа 1, затем 2, затем 3; внутри группы — прежний порядок, но серверы из карантина после чистых.
     * Порядок устойчивый: рейтинг внутри группы сохраняется.
     */
    fun <T> order(list: List<T>, groupOf: (T) -> Int, quarantinedOf: (T) -> Boolean): List<T> =
        list.sortedWith(compareBy<T> { groupOf(it) }.thenBy { quarantinedOf(it) })

    /** Узкий поиск: только группа 1, не больше [NARROW_MAX] серверов. */
    const val NARROW_MAX = 30

    fun <T> narrow(ordered: List<T>, groupOf: (T) -> Int): List<T> = ordered.filter { groupOf(it) == G_WORKED }.take(NARROW_MAX)

    /** Строка журнала после смены: `WHITE: найден за N с, из группы <1|2|3>, проверено M`. */
    fun line(seconds: Long, group: Int, checked: Int): String = "найден за $seconds с, из группы $group, проверено $checked"
}

/** Ранний признак «закрыто всё зарубежное» (п. 2). */
object EarlySign {
    /** Столько проверок поиска подряд без единого открытого TCP — пора проверить российские сайты напрямую. */
    const val FAIL_N = 150

    /** Сколько российских сайтов пробовать. */
    const val RU_SITES = 3

    /** Достаточно столько открывшихся, чтобы считать, что интернет есть. */
    const val RU_OPEN_NEEDED = 1

    fun shouldProbe(failN: Int, tcpOk: Int, alreadyProbed: Boolean, at: Int = FAIL_N): Boolean = !alreadyProbed && tcpOk == 0 && failN >= at

    fun foreignBlocked(ruOpen: Int): Boolean = ruOpen >= RU_OPEN_NEEDED

    fun line(failN: Int, ruOpen: Int, ruTotal: Int): String =
        "первые $failN серверов подряд не открыли TCP, российские сайты открываются ($ruOpen из $ruTotal) — это белые списки: общий перебор прекращаю, иду по серверам, работавшим в белых"
}

/** Что делать после поиска, который ничего не нашёл (п. 3). */
object NarrowPlan {
    const val NARROW_DELAY_MS = 75_000L

    class Plan(val delayMs: Long, val nextNarrow: Boolean, val growBackoff: Boolean)

    /**
     * В белых, если сервер «упал вскоре после выбора» и прошедший поиск был полным, следующий — узкий и через [NARROW_DELAY_MS]
     * (60–90 с). Если и узкий ничего не нашёл — как прежде: пауза [backoffMs] и дальше растёт.
     */
    fun afterEmpty(white: Boolean, fellEarly: Boolean, wasNarrow: Boolean, backoffMs: Long): Plan =
        if (white && fellEarly && !wasNarrow) Plan(NARROW_DELAY_MS, nextNarrow = true, growBackoff = false)
        else Plan(backoffMs, nextNarrow = false, growBackoff = true)
}

/** Проверка связи на заведомо мёртвом сервере, пока ждём следующий поиск (п. 5). */
object DeadWait {
    const val INTERVAL_MS = 60_000L

    /** Ждём следующий поиск после пустого: тройки проверок не гоняем. */
    fun active(searchEmpty: Boolean, nextSearchAt: Long, now: Long): Boolean = searchEmpty && now < nextSearchAt

    /** Плановую проверку пропускаем, пока не прошла минута с прошлой (ручная и подтверждающая идут сразу). */
    fun skipCheck(force: Boolean, now: Long, quietUntil: Long): Boolean = !force && now < quietUntil
}

/** Полная перепроверка после неудачного поиска (п. 4). */
object SearchRecheck {
    /** На мобильной сети при выключенном экране не запускаем сразу: отмечаем «нужна» и ждём Wi-Fi или включения экрана. */
    fun runNow(mobile: Boolean, screenOn: Boolean): Boolean = !(mobile && !screenOn)

    /** Отложенная перепроверка: пора, если отмечена и условия сняты. */
    fun runDeferred(pending: Boolean, mobile: Boolean, screenOn: Boolean): Boolean = pending && runNow(mobile, screenOn)
}

/** Что считается фоновой проверкой в суточном лимите мобильного трафика (п. 6). Смена сервера при отсутствии связи — не фоновая работа. */
object BudgetPolicy {
    enum class Work { FAILOVER_SEARCH, NARROW_SEARCH, RECHECK, TARGETS, SPEED }

    fun limited(work: Work): Boolean = when (work) {
        Work.FAILOVER_SEARCH, Work.NARROW_SEARCH -> false
        Work.RECHECK, Work.TARGETS, Work.SPEED -> true
    }

    fun blocked(work: Work, exhausted: Boolean): Boolean = exhausted && limited(work)
}
