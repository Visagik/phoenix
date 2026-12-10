package com.phoenix.app

import android.content.Context
import android.os.PowerManager

/**
 * Хранилище и набор замеров скорости серверов по сетям (решения — чистый [SpeedBook]). Меряет через временный SOCKS ядра
 * ([SpeedRunner]), приложение из туннеля исключено, поэтому замеры не зависят от текущего VPN.
 */
object SpeedFill {
    private val lock = Any()

    private fun loadBook(st: Storage): Map<String, SpeedBook.Entry> = try {
        if (st.speedNetFile.exists()) SpeedBook.parse(st.speedNetFile.readText()) else emptyMap()
    } catch (_: Throwable) { emptyMap() }

    /** Свежие скорости серверов этой сети: сервер → Мбит/с. */
    fun view(st: Storage, net: String): Map<String, Double> = synchronized(lock) { SpeedBook.viewFile(st.speedNetFile, net) }

    /** Записать замер; [mbps] < 0 не пишется. Неудавшийся замер ([failed]) записывается нулём и пересматривается через пару часов. */
    fun record(st: Storage, identity: String, net: String, mbps: Double, bytes: Long, failed: Boolean = false) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            try {
                val book = loadBook(st)
                val at = if (failed) now - SpeedBook.FRESH_MS + SpeedBook.RETRY_MS else now
                val next = SpeedBook.putAt(book, identity, net, if (failed) 0.0 else mbps, at)
                st.speedNetFile.writeTextAtomic(SpeedBook.encode(next, now))
                if (bytes > 0) {
                    val today = java.time.LocalDate.now().toString()
                    val prev = if (st.speedDayFile.exists()) SpeedBook.parseDay(st.speedDayFile.readText()) else null
                    st.speedDayFile.writeTextAtomic(SpeedBook.encodeDay(SpeedBook.addBytes(prev, today, bytes)))
                }
            } catch (_: Throwable) { }
        }
    }

    fun spentToday(st: Storage): Long = synchronized(lock) {
        try { SpeedBook.spentToday(if (st.speedDayFile.exists()) SpeedBook.parseDay(st.speedDayFile.readText()) else null, java.time.LocalDate.now().toString()) } catch (_: Throwable) { 0L }
    }

    /** Замер одного сервера с записью в книгу. @return Мбит/с или null (замер не удался). */
    fun measure(context: Context, st: Storage, c: Candidate, net: String, maxMs: Long, maxBytes: Long): Double? {
        val r = try { SpeedRunner.run(context, c.link, maxMs, maxBytes) } catch (_: Throwable) { null }
        if (r != null) record(st, c.identity, net, r.mbps, r.bytes) else record(st, c.identity, net, 0.0, 0, failed = true)
        return r?.mbps
    }

    /** Живые кандидаты режима в порядке рейтинга (со скоростью этой сети). */
    fun ranked(context: Context, st: Storage): List<Candidate> =
        SearchPool.build(context, st, withForeign = false).filter { it.alive && XrayConfig.supports(it.link) }

    /**
     * Фоновый набор: домеряет до [SpeedBook.FILL_BATCH] серверов из верха рейтинга без свежей скорости.
     * Условия — [SpeedBook.fillAllowed]; на мобильной сети только по нажатию ([forced]) и в рамках суточного лимита мобильного трафика.
     * @return сколько серверов измерено
     */
    fun fill(context: Context, st: Storage, forced: Boolean = false): Int {
        val unmetered = NetInfo.isUnmetered(context)
        val pm = context.getSystemService(PowerManager::class.java)
        fun allowed(): Boolean = SpeedBook.fillAllowed(unmetered, PowerInfo.charging(context), pm?.isInteractive != false, forced) &&
            (unmetered || forced || !BackgroundBudgetGate.exhausted(context))
        if (!allowed()) return 0
        val net = NetInfo.label(context)
        val known = view(st, net)
        val ranked = ranked(context, st)
        val n = SpeedBook.allowedCount(SpeedBook.FILL_BATCH, spentToday(st))
        if (n <= 0) return 0
        val plan = SpeedBook.toMeasure(ranked, known, n)
        var done = 0
        for (c in plan) {
            if (!allowed()) break
            if (measure(context, st, c, net, SpeedBook.ONE_MS, SpeedBook.ONE_BYTES) != null) done++
        }
        if (plan.isNotEmpty()) st.log("SPEED: набор замеров — измерено $done из ${plan.size} (в этой сети известна скорость у ${known.size + done} из ${ranked.size} живых)")
        dailyLog(context, st)
        return done
    }

    /** Раз в сутки строка в журнал: сколько живых, у скольких известна скорость, медиана, лучшие 3, трафик замеров. */
    fun dailyLog(context: Context, st: Storage) {
        val today = java.time.LocalDate.now().toString()
        val prev = synchronized(lock) { try { if (st.speedDayFile.exists()) SpeedBook.parseDay(st.speedDayFile.readText()) else null } catch (_: Throwable) { null } }
        if (!SpeedBook.dailyDue(prev, today)) return
        try {
            val net = NetInfo.label(context)
            val alive = ranked(context, st)
            val v = view(st, net)
            val speeds = alive.filter { v.containsKey(it.identity) && v[it.identity]!! > 0.0 }.associate { it.identity to v[it.identity]!! }
            val names = ConfigRepository.load(st).associate { ConfigIdentity.key(it.raw) to it.displayName }
            val bytes = SpeedBook.spentToday(prev, today)
            st.log(SpeedBook.dailyLine(alive.size, speeds, names, bytes))
            synchronized(lock) { st.speedDayFile.writeTextAtomic(SpeedBook.encodeDay(SpeedBook.Day(today, bytes, true))) }
        } catch (_: Throwable) { }
    }
}
