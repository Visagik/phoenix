package com.phoenix.app

import java.io.File

/**
 * Ручная поправка: «на этом сервере сервис не открывается» (страница «не поддерживается в вашей стране» и т. п., которую приложение
 * не распознало само). Запоминается по связке сервер + сайт на несколько дней; перепроверки такие связки не засчитывают.
 */
class ServiceVeto private constructor(private val file: File) {
    companion object {
        const val TTL_MS = 3 * 24 * 60 * 60_000L

        private val cache = java.util.concurrent.ConcurrentHashMap<String, ServiceVeto>()
        operator fun invoke(file: File): ServiceVeto = cache.getOrPut(file.absolutePath) { ServiceVeto(file) }

        fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').lowercase()

        /** У NotebookLM три адреса (notebooklm.google.com, notebooklm.google, notebook.google): для пометок и сервисов это один сайт (журнал 19.11: «Не работает» ставилось на один адрес, а сервис «Notebook» был задан другим — галочка оставалась). */
        fun canon(host: String): String = when (host.lowercase()) {
            "notebooklm.google.com", "notebooklm.google", "notebook.google" -> "notebooklm.google.com"
            else -> host.lowercase()
        }

        fun sameSite(a: String, b: String): Boolean {
            val x = canon(a)
            val y = canon(b)
            return x == y || x.endsWith(".$y") || y.endsWith(".$x")
        }
    }

    private class Entry(val key: String, val host: String, val until: Long)

    // Записи держим в памяти и читаем файл заново, только если он изменился (длина или время правки) или мы сами его записали.
    // Раньше каждый вызов active() читал и разбирал файл целиком: appAwareOrder зовёт её по нескольку раз на каждый из 8–11 тысяч серверов
    // (журнал 24h_15, 04.12: «порядок под приложение» 21 с и «открыто Claude» 19 с; 03.12 14:13 после записи в veto подготовка 212 с).
    private var all: List<Entry> = emptyList()
    private var byKey: Map<String, List<Entry>> = emptyMap()
    private var loaded = false
    private var stampMod = 0L
    private var stampLen = -1L

    /** Сколько раз файл читался (для теста: N вызовов подряд — одно чтение). */
    @Volatile internal var reads = 0

    private fun index(list: List<Entry>) {
        all = list
        byKey = list.groupBy { it.key }
    }

    /** Файл не менялся с прошлого чтения — записи в памяти актуальны. */
    private fun unchanged(): Boolean {
        if (!loaded) return false
        return if (file.exists()) file.lastModified() == stampMod && file.length() == stampLen else stampLen == -1L
    }

    private fun refresh() {
        if (unchanged()) return
        val list = if (!file.exists()) {
            stampMod = 0L; stampLen = -1L
            emptyList()
        } else {
            val mod = file.lastModified()
            val len = file.length()
            val rows = try {
                reads++
                file.readLines().mapNotNull { l ->
                    val p = l.split('\t')
                    val until = p.getOrNull(2)?.toLongOrNull()
                    if (p.size >= 3 && until != null) Entry(p[0], p[1], until) else null
                }
            } catch (_: Exception) {
                emptyList()
            }
            stampMod = mod; stampLen = len
            rows
        }
        index(list)
        loaded = true
    }

    /** Записи, срок которых ещё не вышел (срок проверяется при запросе, не при чтении). */
    @Synchronized
    private fun live(now: Long): List<Entry> {
        refresh()
        return all.filter { it.until > now }
    }

    @Synchronized
    fun add(link: String, urlOrHost: String, now: Long = System.currentTimeMillis()) {
        val host = if (urlOrHost.contains("://")) hostOf(urlOrHost) else urlOrHost.lowercase()
        val key = CheckStore.keyOf(link)
        val keep = live(now).filter { !(it.key == key && sameSite(it.host, host)) }
        val next = keep + Entry(key, host, now + TTL_MS)
        try {
            file.parentFile?.mkdirs()
            file.writeTextAtomic(next.joinToString("") { "${it.key}\t${it.host}\t${it.until}\n" })
            // запомнить то, что записали, вместе с отпечатком нового файла: следующее чтение файла не понадобится
            index(next)
            stampMod = file.lastModified(); stampLen = file.length()
            loaded = true
        } catch (_: Exception) {
            loaded = false
        }
    }

    @Synchronized
    fun active(link: String, urlOrHost: String, now: Long = System.currentTimeMillis()): Boolean {
        val host = if (urlOrHost.contains("://")) hostOf(urlOrHost) else urlOrHost.lowercase()
        val key = CheckStore.keyOf(link)
        refresh()
        val list = byKey[key] ?: return false
        return list.any { it.until > now && sameSite(it.host, host) }
    }
}
