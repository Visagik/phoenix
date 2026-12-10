package com.phoenix.app

/**
 * Скорость серверов в конкретной сети (шаг «скорость», 3.9.71). Раньше скорость лежала в результатах проверки без сети и без
 * времени замера и мерилась только у трёх лучших, поэтому выбирать по скорости было не из чего. Здесь — чистые решения без Android:
 * хранилище (сервер + сеть → скорость и время), кого домерить, когда можно мерить в фоне, суточный лимит трафика,
 * пауза после неудачных поисков и суточная строка журнала.
 */
object SpeedBook {
    /** Замер свежий сутки. */
    const val FRESH_MS = 24L * 3_600_000
    /** Старше этого записи выбрасываются. */
    const val KEEP_MS = 3L * 24 * 3_600_000
    const val MAX_ENTRIES = 3_000

    data class Entry(val identity: String, val net: String, val mbps: Double, val atMs: Long)

    private fun key(identity: String, net: String) = identity + "\t" + net

    fun parse(text: String): Map<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        for (l in text.lines()) {
            val p = l.split('\t')
            if (p.size < 4) continue
            val mbps = p[2].toDoubleOrNull() ?: continue
            val at = p[3].toLongOrNull() ?: continue
            if (mbps < 0 || p[0].isEmpty()) continue
            out[key(p[0], p[1])] = Entry(p[0], p[1], mbps, at)
        }
        return out
    }

    /** Свежие и не слишком старые записи, не больше [MAX_ENTRIES] (самые новые). */
    fun encode(book: Map<String, Entry>, now: Long): String = book.values
        .filter { now - it.atMs <= KEEP_MS }
        .sortedByDescending { it.atMs }.take(MAX_ENTRIES)
        .joinToString("") { "${it.identity}\t${it.net}\t${"%.3f".format(java.util.Locale.US, it.mbps)}\t${it.atMs}\n" }

    fun put(book: Map<String, Entry>, identity: String, net: String, mbps: Double, now: Long): Map<String, Entry> = putAt(book, identity, net, mbps, now)

    /** Запись с заданным временем (неудавшийся замер ставится «почти устаревшим»: повтор через [RETRY_MS]). */
    fun putAt(book: Map<String, Entry>, identity: String, net: String, mbps: Double, atMs: Long): Map<String, Entry> {
        if (mbps < 0 || identity.isEmpty()) return book
        val m = LinkedHashMap(book)
        m[key(identity, net)] = Entry(identity, net, mbps, atMs)
        return m
    }

    /** Через сколько повторять замер, который не удался. */
    const val RETRY_MS = 2L * 3_600_000

    /** Свежие скорости в этой сети: сервер → Мбит/с. */
    fun view(book: Map<String, Entry>, net: String, now: Long): Map<String, Double> =
        book.values.filter { it.net == net && now - it.atMs in -60_000L..FRESH_MS }.associate { it.identity to it.mbps }

    /** То же из файла (без Android: так читает и поиск серверов); нет файла или он не читается — пусто. */
    fun viewFile(file: java.io.File, net: String, now: Long = System.currentTimeMillis()): Map<String, Double> =
        try { if (file.exists()) view(parse(file.readText()), net, now) else emptyMap() } catch (_: Exception) { emptyMap() }

    /** Кандидаты с подставленной скоростью этой сети; неизвестная становится «не мерили» (−1): скорость из другой сети не годится. */
    fun overlay(list: List<Candidate>, view: Map<String, Double>): List<Candidate> =
        list.map { c -> val v = view[c.identity]; if (v == null) { if (c.mbps == -1.0) c else c.copy(mbps = -1.0) } else c.copy(mbps = v) }

    // ------------------------------------------------------------- кого домерить

    /** Верх рейтинга, который реально может быть выбран: столько серверов (разных хостов) держим с известной скоростью. */
    const val TOP_N = 24
    /** За один заход фонового набора. */
    const val FILL_BATCH = 5
    /** Порция «Медленно» и авто-смены, когда измеренные не подошли. */
    const val MORE_BATCH = 4
    /** Сколько порций подряд по кнопке (потом честно «быстрее нет»). */
    const val MORE_ROUNDS = 3

    /**
     * Следующие к замеру: из [ranked] (порядок рейтинга, только живые кандидаты, кроме [exclude]) берём первые [TOP_N] разных хостов
     * и из них те, у кого нет свежей скорости в [known]; не больше [limit].
     */
    fun toMeasure(ranked: List<Candidate>, known: Map<String, Double>, limit: Int, exclude: Set<String> = emptySet()): List<Candidate> {
        val seen = HashSet<String>()
        val top = ArrayList<Candidate>()
        for (c in ranked) {
            if (c.identity in exclude) { if (c.host.isNotEmpty()) seen.add(c.host); continue } // тот же сервер под другим протоколом тоже не берём
            if (c.host.isNotEmpty() && !seen.add(c.host)) continue
            top += c
            if (top.size >= TOP_N) break
        }
        return top.filter { it.identity !in known }.take(limit)
    }

    // ------------------------------------------------------------- когда можно мерить в фоне

    /** Фон: только по дешёвой сети (Wi-Fi) и когда телефон заряжается или экран выключен; по нажатию ([forced]) — всегда. */
    fun fillAllowed(unmetered: Boolean, charging: Boolean, screenOn: Boolean, forced: Boolean): Boolean =
        forced || (unmetered && (charging || !screenOn))

    /** Лимит трафика на набор замеров за сутки (байт): на Wi-Fi/зарядке; по нажатию свой малый лимит не нужен. */
    const val DAY_BYTES = 40L * 1024 * 1024
    /** Один замер: не больше столько, чтобы набор не съел лимит. */
    const val ONE_MS = 5_000L
    const val ONE_BYTES = 2L * 1024 * 1024

    fun budgetLeft(spentToday: Long): Long = maxOf(0L, DAY_BYTES - spentToday)

    /** Сколько замеров ещё можно начать: по порции и по остатку суточного лимита (худший случай — [ONE_BYTES] на замер). */
    fun allowedCount(wanted: Int, spentToday: Long): Int = minOf(wanted, (budgetLeft(spentToday) / ONE_BYTES).toInt())

    /** Пауза между заходами фонового набора. */
    const val FILL_PAUSE_MS = 20L * 60_000

    // ------------------------------------------------------------- авто-смена по скорости

    /**
     * Пауза после поиска без результата: чтобы не искать каждую минуту (9 поисков подряд — один успех). 30 минут, потом 60, потом 120;
     * успешная смена или заметное ухудшение текущего сбрасывают счёт.
     */
    fun searchPause(failedInRow: Int): Long = when {
        failedInRow <= 0 -> 0L
        failedInRow == 1 -> 30L * 60_000
        failedInRow == 2 -> 60L * 60_000
        else -> 120L * 60_000
    }

    /**
     * Сначала берём лучшего из уже измеренных в этой сети (свежая скорость), и только потом ищем новых: поиск живых стоит трафика
     * и времени. @return лучший вариант, заметно быстрее текущего, иначе null.
     */
    fun knownFaster(ranked: List<Candidate>, known: Map<String, Double>, currentMbps: Double, minMbps: Double, exclude: Set<String>): Candidate? =
        ranked.filter { it.identity !in exclude && (known[it.identity] ?: -1.0) > 0.0 }
            .filter { SlowMonitor.betterEnough(known[it.identity]!!, currentMbps, minMbps) }
            .maxByOrNull { known[it.identity]!! }

    // ------------------------------------------------------------- суточная строка и трафик

    data class Day(val date: String, val bytes: Long, val logged: Boolean)

    fun parseDay(text: String): Day? {
        val p = text.trim().split('\t')
        if (p.size < 3) return null
        return Day(p[0], p[1].toLongOrNull() ?: return null, p[2] == "1")
    }

    fun encodeDay(d: Day): String = "${d.date}\t${d.bytes}\t${if (d.logged) 1 else 0}\n"

    /** Трафик замеров сегодня: на новую дату счёт начинается заново. */
    fun addBytes(prev: Day?, today: String, bytes: Long): Day =
        if (prev == null || prev.date != today) Day(today, bytes, false) else prev.copy(bytes = prev.bytes + bytes)

    fun spentToday(prev: Day?, today: String): Long = if (prev != null && prev.date == today) prev.bytes else 0L

    /** Раз в сутки: строку пишем, если сегодня ещё не писали. */
    fun dailyDue(prev: Day?, today: String): Boolean = prev == null || prev.date != today || !prev.logged

    fun median(v: List<Double>): Double {
        if (v.isEmpty()) return -1.0
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** `SPEED: живых N, скорость известна у K, медиана X Мбит/с, лучшие: …; на замеры ушло Y МБ`. */
    fun dailyLine(alive: Int, speeds: Map<String, Double>, names: Map<String, String>, bytes: Long): String {
        val f = { d: Double -> "%.1f".format(java.util.Locale.US, d) }
        val top = speeds.entries.sortedByDescending { it.value }.take(3).joinToString(", ") { "[${names[it.key] ?: it.key.take(24)}] ${f(it.value)}" }
        val med = if (speeds.isEmpty()) "—" else f(median(speeds.values.toList()))
        val mb = "%.1f".format(java.util.Locale.US, bytes / 1048576.0)
        return "SPEED: живых $alive, скорость известна у ${speeds.size}, медиана $med Мбит/с" + (if (speeds.isEmpty()) "" else ", лучшие: $top") + "; на замеры ушло $mb МБ за сутки"
    }
}
