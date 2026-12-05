package com.phoenix.app

/** Результат проверки обхода относится к сети, где она началась. Сменилась сеть (в т.ч. wifi#ab12 → wifi#cd34 — разные сети) — ничего не записываем. */
object BypassGuard {
    fun drop(startNet: String, nowNet: String): Boolean = startNet != nowNet

    fun line(startNet: String, nowNet: String): String {
        val a = NetWhy.kind(startNet); val b = NetWhy.kind(nowNet)
        val (x, y) = if (a == b) startNet to nowNet else a to b
        return "BYPASS: сеть сменилась во время проверки ($x → $y) — результат отбрасываю"
    }
}
