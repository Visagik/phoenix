package com.phoenix.app

/**
 * Работа службы без сети (шаг 37, BATTERY_AUDIT №1 и №5). Чистая логика, без Android.
 *
 * «Нет сети» = [NetInfo.Kind.NONE]: у телефона нет ни одной сети с интернетом (без учёта самого VPN).
 * Признак VALIDATED намеренно не требуется: у сети с «порталом» или без выхода он снят, а туннель
 * там может работать; такие случаи разбирает прежняя проверка «нет интернета у сети».
 */
object NetGate {
    enum class Verdict { GO, NO_NETWORK, SCREEN_OFF }

    /**
     * Можно ли сейчас проверять связь, определять режим или менять сервер.
     * [manual] — действие владельца («Не работает», «Сменить сервер»): экран ему не мешает, а без сети оно
     * ничего не перебирает. [needsScreen] — проверка из тех, что идут только при включённом экране.
     */
    fun decide(netNone: Boolean, screenOn: Boolean, manual: Boolean, needsScreen: Boolean): Verdict = when {
        netNone -> Verdict.NO_NETWORK
        needsScreen && !screenOn && !manual -> Verdict.SCREEN_OFF
        else -> Verdict.GO
    }
}

/** Помнит, что проверки стоят на паузе из-за отсутствия сети: одна строка в журнале на вход и одна на выход. */
class NetPause {
    private var since = 0L
    val active: Boolean get() = since > 0L

    /** true только при первом входе в паузу (тогда пишем строку в журнал). */
    fun enter(nowMs: Long): Boolean {
        if (since > 0L) return false
        since = nowMs.coerceAtLeast(1L)
        return true
    }

    /** Минуты паузы (не меньше 1) при выходе; null — паузы не было (строку не пишем). */
    fun leave(nowMs: Long): Long? {
        if (since == 0L) return null
        val ms = (nowMs - since).coerceAtLeast(0L)
        since = 0L
        return ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
    }
}

/**
 * Интервал определения режима: 5 → 10 → 20 минут, пока два замера подряд в одной сети дают один и тот же
 * тип блокировок. Сброс на 5 минут — при смене сети, сбое связи и ручном действии ([reset]),
 * а смена типа сбрасывает сама.
 */
object DetectPace {
    const val BASE_MS = 5 * 60_000L
    const val MID_MS = 10 * 60_000L
    const val MAX_MS = 20 * 60_000L

    /** [repeats] — сколько раз подряд результат совпал с предыдущим замером в этой же сети. */
    fun interval(repeats: Int): Long = when {
        repeats <= 0 -> BASE_MS
        repeats == 1 -> MID_MS
        else -> MAX_MS
    }

    class State {
        private var place = ""
        private var type = ""
        private var repeats = 0

        /** Какой интервал получился бы после замера (ничего не запоминает: нужен для строки журнала). */
        fun peek(placeNow: String, typeNow: String): Long = interval(repeatsAfter(placeNow, typeNow))

        /** Записать замер и вернуть интервал до следующего. */
        fun record(placeNow: String, typeNow: String): Long {
            repeats = repeatsAfter(placeNow, typeNow)
            place = placeNow
            type = typeNow
            return interval(repeats)
        }

        fun reset() { place = ""; type = ""; repeats = 0 }

        /** Текущий интервал (до первого замера и после сброса — 5 минут). */
        fun current(): Long = interval(repeats)

        private fun repeatsAfter(placeNow: String, typeNow: String): Int =
            if (type.isNotEmpty() && placeNow == place && typeNow == type) repeats + 1 else 0
    }
}
