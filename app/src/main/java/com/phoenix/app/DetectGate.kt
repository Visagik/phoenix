package com.phoenix.app

/**
 * Можно ли сейчас начинать определение режима (шаг 40, п. 6). Чистая логика, без Android.
 *
 * Журнал 05–06.12: на плохом Wi-Fi определения запускались одно за другим («замер устарел (запущен новый) — не засчитываю»),
 * а после предупреждения «сеть пропадёт» и «Wi-Fi без интернета» замеры шли впустую и сбрасывали рост интервала.
 * Правила: идёт определение — новое не начинаем; после предупреждения ждём смены сети или [QUIET_MS] без новых предупреждений.
 */
object DetectGate {
    /** Сколько без новых предупреждений должно пройти, чтобы определять снова в той же сети. */
    const val QUIET_MS = 2 * 60_000L

    enum class Verdict { GO, ALREADY_RUNNING, WARNED }

    /**
     * [running] — предыдущее определение ещё идёт; [warnAt] — когда было последнее предупреждение (0 — не было), [warnPlace] — сеть тогда;
     * [placeNow] — сеть сейчас (смена сети снимает паузу).
     */
    fun decide(running: Boolean, nowMs: Long, warnAt: Long, warnPlace: String, placeNow: String): Verdict = when {
        running -> Verdict.ALREADY_RUNNING
        warned(nowMs, warnAt, warnPlace, placeNow) -> Verdict.WARNED
        else -> Verdict.GO
    }

    /** Предупреждение действует: оно было не раньше [QUIET_MS] назад и сеть с тех пор не менялась. */
    fun warned(nowMs: Long, warnAt: Long, warnPlace: String, placeNow: String): Boolean =
        warnAt > 0L && nowMs - warnAt < QUIET_MS && placeNow == warnPlace

    /** Сбой связи сбрасывает рост интервала определения, только если это не следствие предупреждения о сети. */
    fun resetsPace(nowMs: Long, warnAt: Long, warnPlace: String, placeNow: String): Boolean = !warned(nowMs, warnAt, warnPlace, placeNow)
}
