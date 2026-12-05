package com.phoenix.app

/**
 * Итог сеанса VPN одной строкой перед `VPN: отключено`. Счётчики только в памяти процесса (без файлов и таймеров);
 * при гибели процесса итога нет. Трафик — счётчики приложения (`TrafficStats` по своему uid): у Phoenix это и есть туннель.
 */
class SessionStats {
    private var active = false
    private var startElapsed = 0L
    private var cpuStart = 0L
    private var rxStart = 0L
    private var txStart = 0L
    private var batteryStart = -1
    private var switches = 0
    private var byFailure = 0
    private var downs = 0
    private var downSec = 0L
    private var coreStarts = 0

    val isActive: Boolean get() = active

    @Synchronized fun begin(elapsedMs: Long, cpuMs: Long, rx: Long, tx: Long, battery: Int) {
        if (active) return
        active = true; startElapsed = elapsedMs; cpuStart = cpuMs; rxStart = rx; txStart = tx; batteryStart = battery
        switches = 0; byFailure = 0; downs = 0; downSec = 0; coreStarts = 0
    }

    @Synchronized fun onSwitch(byFailure: Boolean) { switches++; if (byFailure) this.byFailure++ }
    @Synchronized fun onDowntime(sec: Long) { downs++; downSec += sec.coerceAtLeast(0L) }
    @Synchronized fun onCoreStart() { coreStarts++ }

    /** Строка итога (без «SESSION: ») и конец сеанса; null — сеанс не начинался (повторное отключение). */
    @Synchronized fun finish(elapsedMs: Long, cpuMs: Long, rx: Long, tx: Long, battery: Int): String? {
        if (!active) return null
        active = false
        val restarts = (coreStarts - 1).coerceAtLeast(0)
        val bat = if (batteryStart >= 0 && battery >= 0) " · батарея $batteryStart → $battery %" else ""
        return "сеанс ${PauseVerdict.durText(elapsedMs - startElapsed)} · смен сервера $switches (из них по сбою $byFailure) · " +
            "простоев $downs, всего ${PauseVerdict.durText(downSec * 1000)} · перезапусков ядра $restarts · " +
            "процессор процесса ${(cpuMs - cpuStart).coerceAtLeast(0L) / 1000} с · трафик через VPN ↓${bytes(rx - rxStart)} ↑${bytes(tx - txStart)}$bat"
    }

    companion object {
        /** «1,2 ГБ», «85 МБ», «12 КБ»; неизвестное (−1 и меньше) — «?». */
        fun bytes(b: Long): String {
            if (b < 0) return "?"
            fun one(v: Double, unit: String) = (if (v >= 10) "${v.toLong()}" else "%.1f".format(java.util.Locale.US, v).replace('.', ',')) + " $unit"
            return when {
                b >= 1L shl 30 -> one(b / (1024.0 * 1024 * 1024), "ГБ")
                b >= 1L shl 20 -> one(b / (1024.0 * 1024), "МБ")
                else -> one(b / 1024.0, "КБ")
            }
        }
    }
}
