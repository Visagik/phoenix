package com.phoenix.app

/** Процессор процесса за операцию для итоговых строк журнала. Чистая функция; значения берутся из Process.getElapsedCpuTime() до и после. */
object CpuUsage {
    /** « · процессор процесса 1,2 с (3 % за 40 с, считая параллельные операции)»; при нулевой длительности или отрицательной разнице — пустая строка. */
    fun suffix(cpuMs: Long, wallMs: Long): String {
        if (cpuMs < 0 || wallMs <= 0) return ""
        val tenths = (cpuMs + 50) / 100
        val s = "${tenths / 10},${tenths % 10}"
        val pct = (cpuMs * 100 + wallMs / 2) / wallMs
        return " · процессор процесса $s с ($pct % за ${wallMs / 1000} с, считая параллельные операции)"
    }
}
