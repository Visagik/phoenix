package com.phoenix.app

/**
 * Счётчик собственных запросов приложения за час (шаг 40, п. 10): сколько байт и запросов ушло на перепроверку, проверку связи,
 * цели, определение режима, замеры и сбор — отдельно по мобильной сети и Wi-Fi. Чистая логика; запись в журнал — в [RadioLog].
 */
class RadioCounter {
    enum class Kind(val tag: String) { RECHECK("recheck"), HEALTH("health"), TARGETS("targets"), DETECT("detect"), SPEED("speed"), COLLECT("collect") }

    private val bytes = HashMap<Pair<Kind, Boolean>, Long>()
    private val requests = HashMap<Pair<Kind, Boolean>, Long>()
    private var screenOnMs = 0L
    private var screenOffMs = 0L
    private var chargingMs = 0L
    private var sinceMs = 0L

    @Synchronized fun add(kind: Kind, mobile: Boolean, byteCount: Long = 0L, requestCount: Int = 1) {
        val k = kind to mobile
        bytes[k] = (bytes[k] ?: 0L) + byteCount.coerceAtLeast(0L)
        requests[k] = (requests[k] ?: 0L) + requestCount.coerceAtLeast(0)
    }

    /** Добавить время состояния за прошедший отрезок. */
    @Synchronized fun addTime(screenOn: Boolean, charging: Boolean, ms: Long) {
        val m = ms.coerceAtLeast(0L)
        if (screenOn) screenOnMs += m else screenOffMs += m
        if (charging) chargingMs += m
    }

    class Snapshot(val mobileBytes: Long, val mobileRequests: Long, val wifiBytes: Long, val wifiRequests: Long,
                   val byKind: List<String>, val screenOnMin: Long, val screenOffMin: Long, val chargingMin: Long)

    @Synchronized fun snapshot(): Snapshot {
        fun sum(m: Map<Pair<Kind, Boolean>, Long>, mobile: Boolean) = m.filterKeys { it.second == mobile }.values.sum()
        val parts = Kind.entries.mapNotNull { k ->
            val mb = bytes[k to true] ?: 0L; val mr = requests[k to true] ?: 0L
            val wb = bytes[k to false] ?: 0L; val wr = requests[k to false] ?: 0L
            if (mb + mr + wb + wr == 0L) null else "${k.tag} ${mr}/${wr}"
        }
        return Snapshot(sum(bytes, true), sum(requests, true), sum(bytes, false), sum(requests, false), parts,
            (screenOnMs + 30_000L) / 60_000L, (screenOffMs + 30_000L) / 60_000L, (chargingMs + 30_000L) / 60_000L)
    }

    /** Взять итог часа и обнулить счётчики. */
    @Synchronized fun takeAndReset(nowMs: Long): Snapshot = snapshot().also {
        bytes.clear(); requests.clear(); screenOnMs = 0L; screenOffMs = 0L; chargingMs = 0L; sinceMs = nowMs
    }

    /** Прошёл ли час с последнего итога ([sinceMs] == 0 — счёт только начат). */
    @Synchronized fun due(nowMs: Long): Boolean {
        if (sinceMs == 0L) { sinceMs = nowMs; return false }
        return nowMs - sinceMs >= PERIOD_MS
    }

    companion object {
        const val PERIOD_MS = 3_600_000L

        private fun mb(b: Long) = String.format(java.util.Locale.US, "%.1f", b / 1048576.0)

        /** Строка журнала: «RADIO: за час: мобильная N запр / X МБ, Wi-Fi …; по видам (моб/wifi запросов): …; экран вкл N мин, выкл N мин, зарядка N мин». */
        fun line(s: Snapshot, tunnelMb: Double?, coreMb: Double?): String =
            "за час: мобильная ${s.mobileRequests} запр / ${mb(s.mobileBytes)} МБ, Wi-Fi ${s.wifiRequests} запр / ${mb(s.wifiBytes)} МБ" +
                (if (s.byKind.isNotEmpty()) "; по видам (моб/Wi-Fi): " + s.byKind.joinToString(", ") else "") +
                (if (tunnelMb != null) "; трафик приложения ${String.format(java.util.Locale.US, "%.1f", tunnelMb)} МБ" else "") +
                (if (coreMb != null) ", ядро ${String.format(java.util.Locale.US, "%.1f", coreMb)} МБ" else "") +
                "; экран вкл ${s.screenOnMin} мин, выкл ${s.screenOffMin} мин, зарядка ${s.chargingMin} мин"

        /** Строка BATT: заряд, зарядка, температура (десятые доли °C от системы). */
        fun battLine(percent: Int, charging: Boolean, tempTenthsC: Int): String =
            "заряд $percent %, ${if (charging) "заряжается" else "не заряжается"}" +
                (if (tempTenthsC > 0) ", температура ${String.format(java.util.Locale.US, "%.1f", tempTenthsC / 10.0)} °C" else "")
    }
}

/** Точка входа для чистых файлов (сбор): Android-часть ([RadioLog]) подключает приёмник при старте приложения. */
object RadioHook {
    @Volatile var sink: ((RadioCounter.Kind, Long, Int) -> Unit)? = null
    fun add(kind: RadioCounter.Kind, bytes: Long = 0L, requests: Int = 1) { try { sink?.invoke(kind, bytes, requests) } catch (_: Throwable) { } }
}
