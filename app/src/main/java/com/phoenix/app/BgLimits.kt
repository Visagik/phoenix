package com.phoenix.app

/**
 * Ограничения фона для строки `ENV` и для строки об изменении: группа ожидания, «ограничение фона», оптимизация батареи, «Постоянный VPN».
 * Чистая часть: числа → текст и список отличий. Значение −1 — «неизвестно» (не сравнивается и не пишется).
 */
object BgLimits {
    data class State(val bucket: Int = -1, val restricted: Int = -1, val ignoringBattery: Int = -1, val alwaysOn: Int = -1)

    fun bucketName(b: Int): String = when {
        b < 0 -> "неизвестно"
        b <= 5 -> "exempted"
        b <= 10 -> "active"
        b <= 20 -> "working set"
        b <= 30 -> "frequent"
        b <= 40 -> "rare"
        b <= 45 -> "restricted"
        else -> "never"
    }

    private fun yn(v: Int) = if (v == 1) "да" else "нет"

    /** Для `ENV`: « · фон: группа ожидания frequent, ограничение фона нет, …». Пусто, если ничего не известно. */
    fun envText(s: State): String {
        val p = ArrayList<String>()
        if (s.bucket >= 0) p += "группа ожидания ${bucketName(s.bucket)}"
        if (s.restricted >= 0) p += "ограничение фона ${yn(s.restricted)}"
        if (s.ignoringBattery >= 0) p += "оптимизация батареи ${if (s.ignoringBattery == 1) "отключена" else "действует"}"
        if (s.alwaysOn >= 0) p += "«Постоянный VPN» ${if (s.alwaysOn == 1) "включён" else "выключен"}"
        return if (p.isEmpty()) "" else " · фон: " + p.joinToString(", ")
    }

    /** Отличия старого и нового, по одной строке («группа ожидания frequent → rare»); неизвестные поля пропускаются. [old] = null — сравнивать не с чем. */
    fun changes(old: State?, new: State): List<String> {
        if (old == null) return emptyList()
        val out = ArrayList<String>()
        if (old.bucket >= 0 && new.bucket >= 0 && bucketName(old.bucket) != bucketName(new.bucket)) out += "группа ожидания ${bucketName(old.bucket)} → ${bucketName(new.bucket)}"
        if (old.restricted >= 0 && new.restricted >= 0 && old.restricted != new.restricted) out += "ограничение фона ${yn(old.restricted)} → ${yn(new.restricted)}"
        if (old.ignoringBattery >= 0 && new.ignoringBattery >= 0 && old.ignoringBattery != new.ignoringBattery) out += "оптимизация батареи ${if (old.ignoringBattery == 1) "отключена" else "действует"} → ${if (new.ignoringBattery == 1) "отключена" else "действует"}"
        if (old.alwaysOn >= 0 && new.alwaysOn >= 0 && old.alwaysOn != new.alwaysOn) out += "«Постоянный VPN» ${if (old.alwaysOn == 1) "включён" else "выключен"} → ${if (new.alwaysOn == 1) "включён" else "выключен"}"
        return out
    }
}
