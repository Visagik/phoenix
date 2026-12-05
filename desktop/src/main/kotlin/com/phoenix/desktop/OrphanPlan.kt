package com.phoenix.desktop

/** Запись о запущенном ядре: кто запустил (наш процесс), pid ядра и какой исполняемый файл мы запускали. */
data class PidRecord(val file: String, val ownerPid: Long, val xrayPid: Long, val exe: String)

enum class OrphanAction {
    /** Запустил этот же процесс: не трогать. */
    OWN,
    /** Запустивший процесс ещё жив (параллельный `--collect`, другой экземпляр): не трогать. */
    OWNER_ALIVE,
    /** Ядра уже нет: удалить только файл. */
    GONE,
    /** Под этим pid теперь другая программа: **не трогать процесс**, удалить только файл. */
    FOREIGN,
    /** Наше ядро без хозяина: остановить. */
    KILL,
}

data class OrphanVerdict(val record: PidRecord, val action: OrphanAction)

/** Чистый выбор «кого остановить» по файлам pid. Процессы и файлы — в [Orphans]. */
object OrphanPlan {
    fun format(ownerPid: Long, xrayPid: Long, exe: String): String = "owner=$ownerPid\nxray=$xrayPid\nexe=$exe\n"

    /** Испорченный файл — null (его просто удалят). Путь с переводом строки не принимается. */
    fun parse(file: String, text: String): PidRecord? {
        val m = text.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        val owner = m["owner"]?.toLongOrNull() ?: return null
        val xray = m["xray"]?.toLongOrNull() ?: return null
        val exe = m["exe"]?.takeIf { it.isNotBlank() } ?: return null
        return PidRecord(file, owner, xray, exe)
    }

    /** `/proc/<pid>/exe` у переименованного или заменённого файла кончается « (deleted)»: это тот же файл, что мы запускали. */
    fun normalizeExe(path: String): String = path.removeSuffix(" (deleted)")

    /**
     * [ownerAlive] — жив ли процесс, записавший файл; [exeOf] — путь исполняемого файла живого процесса или null, если процесса нет.
     * Остановка только если ядро живо, хозяина нет **и** путь совпал с записанным: чужие процессы не трогаем никогда.
     */
    fun select(records: List<PidRecord>, selfPid: Long, ownerAlive: (Long) -> Boolean, exeOf: (Long) -> String?): List<OrphanVerdict> =
        records.map { r ->
            val action = when {
                r.ownerPid == selfPid -> OrphanAction.OWN
                ownerAlive(r.ownerPid) -> OrphanAction.OWNER_ALIVE
                else -> {
                    val exe = exeOf(r.xrayPid)
                    when {
                        exe == null -> OrphanAction.GONE
                        normalizeExe(exe) == normalizeExe(r.exe) -> OrphanAction.KILL
                        else -> OrphanAction.FOREIGN
                    }
                }
            }
            OrphanVerdict(r, action)
        }
}
