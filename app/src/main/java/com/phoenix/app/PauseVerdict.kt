package com.phoenix.app

/**
 * Опоздание цикла проверки связи: сон телефона или заморозка процесса. Числа (мс) → вывод и строка журнала.
 * Время берётся вокруг уже идущего `delay` в цикле проверки, таймеров нет. Сон = Δelapsed − Δuptime (uptime во сне стоит).
 */
object PauseVerdict {
    const val MIN_LATE_MS = 30_000L
    const val MIN_GAP_MS = 5 * 60_000L
    /** Доля опоздания, которую телефон проспал: от неё — «сон», до [FREEZE_SHARE] — «заморозка». */
    const val SLEEP_SHARE = 0.8
    const val FREEZE_SHARE = 0.1

    enum class Kind { NORM, SLEEP, FREEZE, MIXED }

    fun lateMs(plannedMs: Long, elapsedDeltaMs: Long): Long = (elapsedDeltaMs - plannedMs).coerceAtLeast(0L)
    fun sleepMs(elapsedDeltaMs: Long, uptimeDeltaMs: Long): Long = (elapsedDeltaMs - uptimeDeltaMs).coerceAtLeast(0L)

    fun kind(lateMs: Long, sleepMs: Long): Kind = when {
        lateMs <= MIN_LATE_MS -> Kind.NORM
        sleepMs >= lateMs * SLEEP_SHARE -> Kind.SLEEP
        sleepMs <= lateMs * FREEZE_SHARE -> Kind.FREEZE
        else -> Kind.MIXED
    }

    enum class Action { SKIP, WRITE, TALLY }

    /**
     * Писать ли строку. Сон при экране, выключенном и в начале, и в конце паузы, — норма (ночью почти каждая пауза): копить в [SleepTally].
     * Заморозка, смешанное и сон при включённом экране (странно) пишутся всегда (с лимитом [Limiter]).
     */
    fun action(kind: Kind, screenOnAtStart: Boolean, screenOnAtEnd: Boolean): Action = when (kind) {
        Kind.NORM -> Action.SKIP
        Kind.SLEEP -> if (!screenOnAtStart && !screenOnAtEnd) Action.TALLY else Action.WRITE
        else -> Action.WRITE
    }

    /** Накопленный «нормальный» сон: число пауз и сумма сна; хвост к следующей строке PAUSE и итог дня. */
    class SleepTally {
        var count = 0; private set
        var totalMs = 0L; private set
        /** За день (для итога DAY): не сбрасывается при выдаче хвоста. */
        var dayCount = 0; private set
        var dayMs = 0L; private set
        fun add(sleepMs: Long) { count++; totalMs += sleepMs.coerceAtLeast(0L); dayCount++; dayMs += sleepMs.coerceAtLeast(0L) }
        /** Итог за день и сброс дневных счётчиков. */
        fun takeDay(): Pair<Int, Long> { val r = dayCount to dayMs; dayCount = 0; dayMs = 0L; return r }
        /** «; до этого телефон спал 7 раз, всего 3 ч 10 мин» (и обнуляет); пусто, если копить было нечего. */
        fun takeTail(): String {
            if (count == 0) return ""
            val t = "; до этого телефон спал $count раз, всего ${durText(totalMs)}"
            count = 0; totalMs = 0L
            return t
        }
    }

    /** «3 ч 10 мин», «12 мин», «45 с». */
    fun durText(ms: Long): String {
        val s = ms / 1000
        return when {
            s >= 3600 -> "${s / 3600} ч ${(s % 3600) / 60} мин"
            s >= 60 -> "${s / 60} мин"
            else -> "$s с"
        }
    }

    private fun onOff(b: Boolean) = if (b) "вкл." else "нет"

    /** Строка журнала (без «PAUSE: ») или null, если опоздание не больше порога. [skipped] — сколько строк пропущено из-за лимита. */
    fun text(plannedMs: Long, elapsedDeltaMs: Long, uptimeDeltaMs: Long, screenOn: Boolean, doze: Boolean, saver: Boolean, skipped: Int = 0, tallyTail: String = ""): String? {
        val late = lateMs(plannedMs, elapsedDeltaMs)
        val sleep = sleepMs(elapsedDeltaMs, uptimeDeltaMs)
        val k = kind(late, sleep)
        if (k == Kind.NORM) return null
        val rest = (late - sleep).coerceAtLeast(0L)
        val verdict = when (k) {
            Kind.SLEEP -> "это сон телефона (doze), не заморозка"
            Kind.FREEZE -> "процесс держали без процессора — похоже на заморозку прошивкой"
            else -> "частично сон, частично остановка процесса"
        }
        val screen = if (screenOn) "экран вкл." else "экран выкл."
        val extra = if (skipped > 0) "; ещё $skipped раз(а) за последние 5 мин не записано" else ""
        return "цикл проверки опоздал на ${late / 1000} с — телефон спал ${sleep / 1000} с, остальное процесс стоял (${rest / 1000} с) → $verdict ($screen, doze ${onOff(doze)}, энергосбережение ${onOff(saver)})$extra$tallyTail"
    }

    /** Не чаще одной строки в 5 минут; пропущенные считаются и попадают в следующую. */
    class Limiter {
        private var lastAt = Long.MIN_VALUE
        private var skipped = 0
        /** null — писать нельзя (счёт +1); иначе число пропущенных до этой строки. */
        fun take(now: Long): Int? {
            if (lastAt != Long.MIN_VALUE && now - lastAt < MIN_GAP_MS) { skipped++; return null }
            lastAt = now
            val s = skipped; skipped = 0
            return s
        }
    }
}
