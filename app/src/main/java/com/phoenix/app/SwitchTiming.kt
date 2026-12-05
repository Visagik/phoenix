package com.phoenix.app

/** Строки журнала о времени смены сервера (У4): кто просил, сколько ждала очереди, подготовка и поиск отдельно. Нулевые и малые значения не пишутся. */
object SwitchTiming {
    const val MIN_WAIT_MS = 1_000L
    const val MIN_PREP_LINE_MS = 3_000L

    private fun sec(ms: Long) = ms / 1000

    /** «начинаю (просит: …, ждал очереди N с)»; без очереди — «начинаю (просит: …)». */
    fun startText(who: String, waitMs: Long): String {
        val w = if (waitMs >= MIN_WAIT_MS) ", ждал очереди ${sec(waitMs)} с" else ""
        return "начинаю (просит: ${who.ifBlank { "не указано" }}$w)"
    }

    /** Строка о подготовке (загрузка и рейтинг конфигов), только если она заметна (≥ 3 с); иначе null. */
    fun prepText(prepMs: Long, configs: Int): String? =
        if (prepMs >= MIN_PREP_LINE_MS) "подготовка ${sec(prepMs)} с (конфигов $configs)" else null

    private val PREP_STAGES = listOf("загрузка", "очередь", "порядок", "разнообразие", "оценка")

    /**
     * Строка о подготовке с разбивкой по этапам. [marks] — пять моментов начала этапов в мс от начала смены (`started`):
     * загрузка конфигов, сбор очереди, порядок под приложение, разнообразие очереди, оценка порядка. Этап длится до следующей
     * метки, последний («оценка») — до [prepMs] (метка конца не нужна). Этап короче секунды не пишется. «Прочее» — время до
     * первой метки (то, что идёт до загрузки), оно не пересекается с этапами и не бывает отрицательным. Короче 3 с — null.
     */
    fun prepText(prepMs: Long, configs: Int, marks: List<Long>, sleptMs: Long = 0L): String? {
        if (prepMs < MIN_PREP_LINE_MS) return null
        val parts = ArrayList<String>()
        var covered = 0L
        for (i in PREP_STAGES.indices) {
            if (i >= marks.size) break
            val end = if (i + 1 < marks.size) marks[i + 1] else prepMs
            val d = (end - marks[i]).coerceAtLeast(0L)
            covered += d
            if (d >= MIN_WAIT_MS) parts += "${PREP_STAGES[i]} ${sec(d)} с"
        }
        val rest = (prepMs - covered).coerceAtLeast(0L)
        if (rest >= MIN_WAIT_MS) parts += "прочее ${sec(rest)} с"
        val tail = if (parts.isEmpty()) "" else "; " + parts.joinToString(", ")
        val slept = if (sleptMs >= MIN_WAIT_MS) " (из них телефон спал ${sec(sleptMs)} с)" else ""
        return "подготовка ${sec(prepMs)} с (конфигов $configs$tail)$slept"
    }

    /** «подготовка A с, поиск B с, всего C с»; части короче секунды пропускаются, «всего» пишется всегда. */
    fun text(prepMs: Long, searchMs: Long): String {
        val parts = ArrayList<String>()
        if (prepMs >= MIN_WAIT_MS) parts += "подготовка ${sec(prepMs)} с"
        if (searchMs >= MIN_WAIT_MS) parts += "поиск ${sec(searchMs)} с"
        parts += "всего ${sec(prepMs + searchMs)} с"
        return parts.joinToString(", ")
    }

    private fun netKind(label: String) = label.substringBefore('#').substringBefore(':').ifEmpty { "?" }

    /** « (замер начат в сети mobile, сейчас wifi)», если сеть сменилась за время замера; иначе пусто. Только пометка. */
    fun netShiftNote(startLabel: String, nowLabel: String): String =
        if (startLabel == nowLabel) "" else " (замер начат в сети ${netKind(startLabel)}, сейчас ${netKind(nowLabel)})"

    /** « (сбой с 12:24:09, неудач в эпизоде 7)»; пусто, если начала эпизода нет. */
    fun episodeText(since: Long, fails: Int): String =
        if (since <= 0L) "" else " (сбой с ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(since))}, неудач в эпизоде $fails)"

    /** Строка о сработавшем правиле «нет интернета»: порог, сеть и факты, по которым оно сработало. */
    fun offlineText(limit: Int, mobile: Boolean, hosts: Int, failN: Int, tried: Int, sec: Long): String =
        "$limit серверов подряд не открыли TCP (${if (mobile) "мобильная сеть" else "не мобильная сеть"}; разных адресов $hosts, неудач подряд $failN, всего проверено $tried за $sec с) — похоже, у телефона нет интернета; поиск остановлен, повторю при появлении сети"
}
