package com.phoenix.app

import android.content.Context

// Итоги поиска серверов (шаг 4 этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения).

/**
 * Копит итоги поиска серверов и сохраняет их разом (чтобы не писать файл на каждый из сотен конфигов):
 * живые — в результаты проверок, ответившие на TCP, но не прошедшие через ядро — как мёртвые, недоступные по TCP — только в опыт сети
 * (в другой сети они могут быть живы, поэтому глобально мёртвыми не помечаются).
 */
class SearchSink(private val storage: Storage, private val context: android.content.Context) {
    internal val results = java.util.concurrent.ConcurrentLinkedQueue<Pair<Candidate, Long>>()
    internal val total = java.util.concurrent.atomic.AtomicInteger()

    /** Сколько проверок записано всего (в том числе уже сохранённых). */
    val count: Int get() = total.get()

    /** Сколько ещё ждёт сохранения. */
    val pending: Int get() = results.size

    internal val alive = java.util.concurrent.atomic.AtomicInteger()
    internal val tcpFail = java.util.concurrent.atomic.AtomicInteger()
    internal val coreFail = java.util.concurrent.atomic.AtomicInteger()
    internal val unsupported = java.util.concurrent.atomic.AtomicInteger()
    internal val hostSkipped = java.util.concurrent.atomic.AtomicInteger()

    /** Вызывается после записи пачки результатов (перепроверка запоминает по ней, какие конфиги круга уже проверены). */
    @Volatile var onFlushed: ((List<Pair<Candidate, Long>>) -> Unit)? = null

    fun add(c: Candidate, ms: Long) {
        results += c to ms
        total.incrementAndGet()
        when {
            ms >= 0 -> alive.incrementAndGet()
            ms == ServerSearch.TCP_FAIL -> tcpFail.incrementAndGet()
            ms == CheckServices.UNSUPPORTED -> unsupported.incrementAndGet()
            ms == ServerSearch.HOST_SKIPPED -> hostSkipped.incrementAndGet()
            else -> coreFail.incrementAndGet()
        }
    }

    /** «рабочих 3, TCP не открылся 40, ядро не получило ответ 12, не поддерживается 1» — для журнала. */
    fun statsText(): String =
        "рабочих ${alive.get()}, TCP не открылся ${tcpFail.get()}, ядро не получило ответ ${coreFail.get()}, не поддерживается ${unsupported.get()}" + (if (hostSkipped.get() > 0) ", пропущено по адресу ${hostSkipped.get()}" else "")

    fun flush() {
        val items = ArrayList<Pair<Candidate, Long>>()
        while (true) items += results.poll() ?: break
        if (items.isEmpty()) return
        val date = java.time.LocalDate.now().toString()
        // пачка отказов TCP без единого ответа (или интернета недавно не было) — это скорее сеть, чем серверы: ни «мёртв» на 2 дня, ни опыт не записываем
        val netDown = FailoverGate.offlineRecently(ModeDetector.offlineAt, System.currentTimeMillis()) ||
            (items.none { it.second >= 0 } && items.count { it.second == ServerSearch.TCP_FAIL } >= 20)
        try {
            val store = CheckStore(storage.checksFile)
            store.modify { old ->
                val updates = HashMap<String, CheckResult>()
                for ((c, ms) in items) {
                    val key = CheckStore.keyOf(c.link)
                    val prev = old[key]
                    when {
                        ms >= 0 -> CheckUpdate.forLive(prev, ms, date, ConfigIdentity.address(c.link))?.let { updates[key] = it }
                        ms == ServerSearch.TCP_FAIL || ms == CheckServices.UNSUPPORTED || ms == ServerSearch.HOST_SKIPPED -> {}
                        else -> if (!netDown) updates[key] = CheckResult(date, CheckServices.FAILED, emptyMap(), host = ConfigIdentity.address(c.link))
                    }
                }
                updates
            }
            val ctx = NetInfo.label(context)
            try { onFlushed?.invoke(items) } catch (_: Throwable) { }
            storage.history().record(items.filter { it.second != CheckServices.UNSUPPORTED && it.second != ServerSearch.HOST_SKIPPED && !(netDown && it.second == ServerSearch.TCP_FAIL) }.map { (c, ms) -> HistEvent(c.identity, ctx, ms >= 0, -1.0) })
        } catch (_: Throwable) {
        }
    }
}
