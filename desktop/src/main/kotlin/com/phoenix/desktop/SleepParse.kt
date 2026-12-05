package com.phoenix.desktop

/** Что сообщил logind про сон. */
enum class SleepEvent { SLEEP, WAKE }

/** Итог разбора потока строк: засыпаем / проснулись (и сколько проспали, мс; -1 — неизвестно). */
sealed class SleepStep {
    object Slept : SleepStep()
    data class Woke(val sleptMs: Long) : SleepStep()
}

/**
 * Разбор вывода `gdbus monitor --system --dest org.freedesktop.login1 --object-path /org/freedesktop/login1` (чистые функции, без процессов).
 * Нужный сигнал `org.freedesktop.login1.Manager.PrepareForSleep(boolean)`: `true` — перед сном, `false` — после пробуждения.
 * Строка выглядит так: `/org/freedesktop/login1: org.freedesktop.login1.Manager.PrepareForSleep (true,)`.
 */
object SleepParse {
    private const val MEMBER = "org.freedesktop.login1.Manager.PrepareForSleep"
    /** Не позже стольки мс после пробуждения проверяем связь, даже если сети всё ещё нет. */
    const val WAKE_LIMIT_MS = 60_000L
    /** Через сколько после появления сети проверяем связь. */
    const val AFTER_NET_MS = 3_000L
    private const val POLL_MS = 1_000L

    /** Строка вывода → [SleepEvent] или null (другие сигналы logind, служебные строки, мусор). */
    fun parse(line: String): SleepEvent? {
        val i = line.indexOf(MEMBER)
        if (i < 0) return null
        val rest = line.substring(i + MEMBER.length)
        // после имени сигнала идёт «(true,)» / «(false,)»; PrepareForShutdown и прочие сюда не попадают: имя другое
        if (rest.isNotEmpty() && (rest[0].isLetterOrDigit() || rest[0] == '_')) return null
        val v = Regex("""\b(true|false)\b""").find(rest)?.value ?: return null
        return if (v == "true") SleepEvent.SLEEP else SleepEvent.WAKE
    }

    /** Строка журнала про пробуждение: «SLEEP: проснулся после N мин» (меньше минуты — «меньше минуты»). */
    fun wakeLine(sleptMs: Long): String = when {
        sleptMs < 0 -> "SLEEP: проснулся (сколько спал, не знаю)"
        sleptMs < 60_000 -> "SLEEP: проснулся после сна меньше минуты"
        else -> "SLEEP: проснулся после ${sleptMs / 60_000} мин"
    }

    /**
     * Сколько ждать сейчас после пробуждения, прежде чем проверять связь: сети нет — смотрим снова через секунду; сеть есть — ещё 3 с;
     * но не позже [WAKE_LIMIT_MS] с момента пробуждения (тогда 0 — проверять сразу).
     */
    fun wakeDelayMs(sinceWakeMs: Long, networkUp: Boolean): Long {
        val left = WAKE_LIMIT_MS - sinceWakeMs
        if (left <= 0) return 0L
        return minOf(if (networkUp) AFTER_NET_MS else POLL_MS, left)
    }
}

/** Состояние по потоку строк: помнит, когда уснули, чтобы при пробуждении назвать длительность; повторный «сон» без пробуждения не считается. */
class SleepTracker(private val clock: () -> Long = System::currentTimeMillis) {
    private var sleptAt = -1L

    fun feed(line: String): SleepStep? = when (SleepParse.parse(line)) {
        SleepEvent.SLEEP -> if (sleptAt >= 0) null else { sleptAt = clock(); SleepStep.Slept }
        SleepEvent.WAKE -> {
            val ms = if (sleptAt >= 0) clock() - sleptAt else -1L
            sleptAt = -1L
            SleepStep.Woke(ms)
        }
        null -> null
    }
}
