package com.phoenix.app

/** Из чего состоит сбор очереди смены сервера: время по шагам и режимам. Пишется в журнал, только если очередь заняла ≥ 3 с. Логику не меняет. */
class QueueTiming {
    class Part(val label: String) {
        var configsMs = 0L
        var checksMs = 0L
        var historyMs = 0L
        var rankMs = 0L
        var size = 0
    }

    private val parts = ArrayList<Part>()

    fun part(label: String): Part = Part(label).also { parts += it }

    /** «очередь 13 с — свой режим: конфиги 2 с, замеры 1 с, история 0 с, рейтинг 6 с (8352); белые: … (5773)»; null, если очередь короче 3 с. */
    fun text(totalMs: Long): String? {
        if (totalMs < MIN_MS || parts.isEmpty()) return null
        val body = parts.joinToString("; ") { p ->
            "${p.label}: конфиги ${p.configsMs / 1000} с, замеры ${p.checksMs / 1000} с, история ${p.historyMs / 1000} с, рейтинг ${p.rankMs / 1000} с (${p.size})"
        }
        return "очередь ${totalMs / 1000} с — $body"
    }

    companion object {
        const val MIN_MS = 3_000L
        fun label(own: Boolean, mode: Mode): String = if (own) "свой режим" else if (mode == Mode.WHITELIST) "белые" else "чёрные"
    }
}
