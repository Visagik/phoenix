package com.phoenix.app

/**
 * Какие тяжёлые операции идут сейчас (перепроверка, сбор, проверка целей и сервисов, смена сервера) и их короткие номера `#N`.
 * Всё в памяти процесса, без таймеров и файлов: операции сами сообщают о начале и конце. Номер общий на все виды и после перезапуска процесса начинается с 1.
 */
object OpTracker {
    const val RECHECK = "recheck"
    const val COLLECT = "collect"
    const val TARGETS = "targets"
    const val SERVICES = "services"
    const val SWITCH = "switch"

    private val lock = Any()
    private var counter = 0
    private val active = LinkedHashMap<Int, String>()

    /** Вызывается после каждого начала и конца операции: публикатор состояния процесса отправляет новую строку (только если она изменилась). */
    @Volatile var onChange: (() -> Unit)? = null

    /** Начало операции: возвращает её номер. */
    fun begin(kind: String): Int {
        val n = synchronized(lock) { counter += 1; active[counter] = kind; counter }
        try { onChange?.invoke() } catch (_: Throwable) { }
        return n
    }

    fun end(n: Int) {
        val had = synchronized(lock) { active.remove(n) != null }
        if (had) try { onChange?.invoke() } catch (_: Throwable) { }
    }

    /** Идущие операции через «+» без повторов (для [ExitState]); пусто, если ничего не идёт. */
    fun current(): String = synchronized(lock) { active.values.distinct().sorted().joinToString("+") }

    fun isActive(kind: String): Boolean = synchronized(lock) { active.values.any { it == kind } }

    /** Для строк журнала: `FAILOVER #12` вместо `FAILOVER`. */
    fun tag(base: String, n: Int): String = if (n > 0) "$base #$n" else base

    internal fun resetForTest() = synchronized(lock) { counter = 0; active.clear() }
}
