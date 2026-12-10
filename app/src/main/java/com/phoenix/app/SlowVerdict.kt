package com.phoenix.app

import java.util.concurrent.ConcurrentHashMap

/**
 * Кнопка «Медленно» (шаг 37, Б2). Чистое решение без Android и без новых замеров: только то, что уже измерено.
 * Порядок: сначала смотрим, не медленна ли сама сеть (тогда сервер ни при чём); иначе берём самый быстрый
 * из уже измеренных серверов; иначе честно говорим, что быстрее нет.
 *
 * Шаг 40, п. 2: «сеть медленная» решают только оценка Android ([NET_SLOW_LINK_KBPS]) и прямой замер без VPN ([directMbps], если он есть).
 * Замеры СЕРВЕРОВ на это решение не влияют: если все замеренные серверы медленные, это не значит, что медленна сеть.
 */
object SlowVerdict {
    enum class Kind { SLOW_NETWORK, SWITCH, NO_FASTER }

    /** [mbps] — уже известная скорость сервера в этой сети (меньше нуля — не мерили). */
    data class Option(val link: String, val identity: String, val mbps: Double)

    data class Result(val kind: Kind, val target: Option?, val text: String)

    /** Оценка системы для самой сети (Android: linkDownstreamBandwidthKbps). 2 Мбит/с и меньше — 2G/слабая 3G. */
    const val NET_SLOW_LINK_KBPS = 2_000

    /** Прямой замер без VPN ниже этого — сеть медленная. */
    const val NET_SLOW_MBPS = 2.0

    /** Новый сервер должен быть заметно быстрее текущего, иначе смена не стоит перезапуска ядра. */
    const val MIN_GAIN = 1.5

    /** Нет замеренных серверов: быстро замеряем столько лучших живых (3–5). */
    const val MEASURE_COUNT = 4
    /** Бюджет быстрого замера на всех: по времени и по объёму. */
    const val MEASURE_BUDGET_MS = 20_000L
    const val MEASURE_BYTES = 5L * 1024 * 1024

    /** Сколько серверов замерить перед выбором: 0, если замеры уже есть; иначе до [MEASURE_COUNT] лучших живых. */
    fun measurePlan(measuredOptions: Int, aliveCandidates: Int): Int = if (measuredOptions > 0) 0 else minOf(MEASURE_COUNT, maxOf(0, aliveCandidates))

    fun decide(linkKbps: Int, currentMbps: Double, options: List<Option>, minMbps: Double, directMbps: Double = -1.0): Result {
        val measured = options.filter { it.mbps > 0.0 }
        val slowByType = linkKbps in 1..NET_SLOW_LINK_KBPS
        val slowByDirect = directMbps > 0.0 && directMbps < NET_SLOW_MBPS
        if (slowByType || slowByDirect) {
            val why = if (slowByType) "система оценивает сеть в $linkKbps кбит/с" else "прямой замер без VPN ${"%.1f".format(java.util.Locale.US, directMbps)} Мбит/с"
            return Result(Kind.SLOW_NETWORK, null, "медленная сеть ($why) — сервер не меняю")
        }
        val better = measured
            .filter { it.mbps >= minMbps && (currentMbps <= 0.0 || it.mbps >= currentMbps * MIN_GAIN) }
            .maxByOrNull { it.mbps }
        if (better != null) {
            val cur = if (currentMbps > 0.0) "${"%.1f".format(java.util.Locale.US, currentMbps)} Мбит/с" else "не мерили"
            return Result(Kind.SWITCH, better, "быстрее есть: ${"%.1f".format(java.util.Locale.US, better.mbps)} Мбит/с против $cur")
        }
        return Result(Kind.NO_FASTER, null, "среди ${measured.size} измеренных серверов заметно быстрее нет")
    }
}

/** «Медленный в этой сети» на несколько часов: автоматическая смена не возвращается на такой сервер. Только в памяти службы. */
object SlowMarks {
    const val TTL_MS = 4 * 60 * 60_000L
    private val until = ConcurrentHashMap<String, Long>()

    private fun key(identity: String, net: String) = "$identity\t$net"

    fun mark(identity: String, net: String, nowMs: Long, ttlMs: Long = TTL_MS) {
        until[key(identity, net)] = nowMs + ttlMs
    }

    fun isMarked(identity: String, net: String, nowMs: Long): Boolean {
        val k = key(identity, net)
        val end = until[k] ?: return false
        if (nowMs >= end) { until.remove(k); return false }
        return true
    }

    fun clear() = until.clear()
}
