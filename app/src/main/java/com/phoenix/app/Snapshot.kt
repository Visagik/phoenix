package com.phoenix.app

/**
 * Полный снимок (шаг 44): zip с папкой данных приложения целиком и настройками, чтобы перенос на другой телефон или переустановка
 * не требовали заново скачивать и проверять серверы. Это замена, а не слияние — в отличие от текстовой копии `PHOENIX-BACKUP`,
 * которая не меняется. Чистая логика (отбор файлов, пути, манифест, решение, настройки) без Android.
 */
object Snapshot {
    const val FORMAT = 1
    const val MANIFEST = "manifest.txt"
    const val PREFS = "prefs.txt"
    const val FILES_DIR = "files/"
    const val HEADER = "PHOENIX-SNAPSHOT"

    /** Лимиты при распаковке (защита от «бомбы»): общий размер и размер одного файла. */
    const val MAX_TOTAL_BYTES = 600L * 1024 * 1024
    const val MAX_FILE_BYTES = 300L * 1024 * 1024

    private val DATE_DIR = Regex("""\d{4}-\d{2}-\d{2}""")
    const val ENRICHED = "all-vpn-configs-enriched.txt"
    const val CLEAN = "all-vpn-configs.txt"

    /** Папки, которые в снимок не входят (и при восстановлении остаются на месте): копии для отката и сырые ответы источников. */
    val EXCLUDED_DIRS = setOf("undo", "source_cache")
    val EXCLUDED_FILES = setOf("phoenix-update.apk")

    // ---------------------------------------------------------------- отбор файлов

    /**
     * Отбор файлов для снимка из относительных путей (с `/`). Входят все файлы режимов и корня, кроме [EXCLUDED_DIRS],
     * [EXCLUDED_FILES], `*.tmp`, `download.log` (если не [withLog]) и старых папок дат: из папок дат остаётся только последняя
     * (в корне и в каждой папке режима отдельно), и в ней — только итоговые enriched и clean.
     */
    fun select(paths: List<String>, withLog: Boolean): List<String> {
        val base = paths.filter { p -> isCandidate(p, withLog) }
        // последняя папка даты — отдельно в каждой папке режима (префикс до папки даты)
        val dateDirs = HashMap<String, String>() // префикс → самая поздняя дата, где есть итоговый файл
        for (p in base) {
            val (prefix, date, name) = splitDate(p) ?: continue
            if (name != ENRICHED && name != CLEAN) continue
            val cur = dateDirs[prefix]
            if (cur == null || date > cur) dateDirs[prefix] = date
        }
        return base.filter { p ->
            val sd = splitDate(p) ?: return@filter true
            val (prefix, date, name) = sd
            date == dateDirs[prefix] && (name == ENRICHED || name == CLEAN)
        }.sorted()
    }

    private fun isCandidate(p: String, withLog: Boolean): Boolean {
        if (!safePath(p)) return false
        val segs = p.split('/')
        if (segs.dropLast(1).any { it in EXCLUDED_DIRS }) return false
        val name = segs.last()
        if (name in EXCLUDED_FILES || name.endsWith(".tmp")) return false
        if (name == "download.log" && !withLog) return false
        return true
    }

    /** (префикс-папка, дата, имя файла), если путь лежит в папке даты `ГГГГ-ММ-ДД`. */
    private fun splitDate(p: String): Triple<String, String, String>? {
        val segs = p.split('/')
        val i = segs.indexOfFirst { DATE_DIR.matches(it) }
        if (i < 0) return null
        return Triple(segs.take(i).joinToString("/"), segs[i], segs.drop(i + 1).joinToString("/"))
    }

    // ---------------------------------------------------------------- пути

    /** Путь внутри zip безопасен: относительный, без `..`, `.`, пустых частей, обратных косых, диска и управляющих символов. */
    fun safePath(p: String): Boolean {
        if (p.isEmpty() || p.length > 300) return false
        if (p.startsWith("/") || p.contains('\\') || p.contains(':') || p.any { it < ' ' }) return false
        return p.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    /** Имя записи zip для файла данных. */
    fun entryName(rel: String): String = FILES_DIR + rel

    /** Относительный путь файла данных из имени записи; null — запись не файл данных или путь небезопасен. */
    fun relFromEntry(entry: String): String? = entry.takeIf { it.startsWith(FILES_DIR) }?.removePrefix(FILES_DIR)?.takeIf { safePath(it) }

    /** Запись zip допустима: manifest, prefs или безопасный файл данных. */
    fun entryAllowed(entry: String): Boolean = entry == MANIFEST || entry == PREFS || relFromEntry(entry) != null

    // ---------------------------------------------------------------- манифест

    data class Entry(val path: String, val size: Long, val sha256: String)

    data class Manifest(val format: Int, val versionCode: Long, val versionName: String, val variant: String, val date: String, val withLog: Boolean, val files: List<Entry>)

    fun manifestText(m: Manifest): String {
        val sb = StringBuilder()
        sb.append(HEADER).append(' ').append(m.format).append('\n')
        sb.append("versionCode=").append(m.versionCode).append('\n')
        sb.append("versionName=").append(m.versionName.replace('\n', ' ')).append('\n')
        sb.append("variant=").append(m.variant).append('\n')
        sb.append("date=").append(m.date).append('\n')
        sb.append("withLog=").append(if (m.withLog) 1 else 0).append('\n')
        sb.append("files=").append(m.files.size).append('\n')
        for (f in m.files) sb.append(f.sha256).append('\t').append(f.size).append('\t').append(f.path).append('\n')
        return sb.toString()
    }

    class ManifestException(message: String) : Exception(message)

    fun parseManifest(text: String): Manifest {
        val lines = text.removePrefix("\uFEFF").lines().map { it.trimEnd('\r') }
        val first = lines.firstOrNull()?.trim() ?: throw ManifestException("манифест пустой")
        if (!first.startsWith(HEADER)) throw ManifestException("это не снимок Phoenix")
        val format = first.removePrefix(HEADER).trim().toIntOrNull() ?: throw ManifestException("не удалось прочитать формат снимка")
        val kv = HashMap<String, String>()
        val files = ArrayList<Entry>()
        for (l in lines.drop(1)) {
            if (l.isBlank()) continue
            val tab = l.split('\t')
            if (tab.size == 3 && tab[0].length == 64) {
                val size = tab[1].toLongOrNull() ?: throw ManifestException("в манифесте неверный размер: ${tab[2]}")
                files += Entry(tab[2], size, tab[0].lowercase())
            } else {
                val eq = l.indexOf('=')
                if (eq > 0) kv[l.substring(0, eq)] = l.substring(eq + 1)
            }
        }
        val declared = kv["files"]?.toIntOrNull()
        if (declared != null && declared != files.size) throw ManifestException("в манифесте заявлено файлов $declared, записано ${files.size}")
        return Manifest(
            format, kv["versionCode"]?.toLongOrNull() ?: 0L, kv["versionName"].orEmpty(), kv["variant"] ?: "full",
            kv["date"].orEmpty(), kv["withLog"] == "1", files,
        )
    }

    /**
     * Сверка манифеста с тем, что реально лежит в zip: [actual] — путь → (размер, SHA-256). Возвращает список проблем (пусто — всё верно).
     * Лишние файлы вне манифеста и небезопасные пути тоже проблема.
     */
    fun verify(m: Manifest, actual: Map<String, Pair<Long, String>>): List<String> {
        val problems = ArrayList<String>()
        if (m.format > FORMAT) problems += "снимок создан более новой версией Phoenix (формат ${m.format})"
        if (m.format < 1) problems += "неизвестный формат снимка ${m.format}"
        val declared = HashSet<String>()
        for (f in m.files) {
            if (!safePath(f.path)) { problems += "небезопасный путь в манифесте: ${f.path.take(80)}"; continue }
            if (!declared.add(f.path)) { problems += "путь указан дважды: ${f.path}"; continue }
            val a = actual[f.path]
            when {
                a == null -> problems += "нет файла: ${f.path}"
                a.first != f.size -> problems += "размер не совпал: ${f.path}"
                !a.second.equals(f.sha256, ignoreCase = true) -> problems += "сумма не совпала: ${f.path}"
            }
        }
        for (p in actual.keys) if (p !in declared) problems += "лишний файл вне манифеста: $p"
        return problems
    }

    // ---------------------------------------------------------------- решение «принять / отказать»

    enum class Kind { ACCEPT, ACCEPT_NOTE, REFUSE_NEWER_APP, REFUSE_FORMAT }

    class Decision(val kind: Kind, val text: String, val args: List<String> = emptyList()) { val ok: Boolean get() = kind == Kind.ACCEPT || kind == Kind.ACCEPT_NOTE }

    /**
     * Принять ли снимок. Новее приложения (versionCode больше) — отказ; формат новее — отказ; старше — принять.
     * Full ↔ Lite — принять с примечанием (Lite часть данных не использует).
     */
    fun decide(m: Manifest, appVersionCode: Long, appVariant: String): Decision {
        if (m.format > FORMAT) return Decision(Kind.REFUSE_FORMAT, "Снимок создан более новой версией Phoenix (формат {}). Обновите приложение.", listOf(m.format.toString()))
        if (m.versionCode > appVersionCode) return Decision(Kind.REFUSE_NEWER_APP, "Снимок сделан в более новой сборке ({}), чем установленная. Сначала обновите Phoenix.", listOf(m.versionName))
        if (m.variant != appVariant) {
            val note = if (appVariant == "lite") "Снимок сделан в полной версии, а у вас Lite: часть данных Lite не использует."
            else "Снимок сделан в Lite, а у вас полная версия: часть данных (проверки сервисов, выходы) может быть неполной."
            return Decision(Kind.ACCEPT_NOTE, note)
        }
        return Decision(Kind.ACCEPT, "")
    }

    // ---------------------------------------------------------------- настройки (prefs.txt)

    /** Одноразовые отметки и привязанные к телефону значения: в снимок не попадают и при восстановлении остаются прежними. */
    val PREFS_SKIP: Set<String> = setOf(
        "battery_exempt_ever", "battery_notice_at", // исключение батареи и время уведомления — свойство телефона
        "alarm_at", "alarm_exact", "dns_trial_at", "dns_trial_prev",
        "update_apk_sha", "update_apk_size", "update_apk_url", "update_checked_at", "update_notified", "update_reinstall",
        "snapshot_resume_vpn",
    )

    fun prefSkipped(key: String): Boolean = key in PREFS_SKIP || key.endsWith("_notice_at") || key.endsWith("_notified_at")

    data class Pref(val type: Char, val key: String, val value: String)

    /** Экранирование значения: обратная косая, табуляция, переводы строк и разделитель элементов множества. */
    fun esc(s: String): String {
        val sb = StringBuilder()
        for (c in s) when (c) {
            '\\' -> sb.append("\\\\")
            '\t' -> sb.append("\\t")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\u001F' -> sb.append("\\u")
            else -> sb.append(c)
        }
        return sb.toString()
    }

    fun unesc(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\'); 't' -> sb.append('\t'); 'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 'u' -> sb.append('\u001F')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    /** Типы: s — строка, i — Int, l — Long, f — Float, b — Boolean, S — множество строк. */
    fun encodePrefs(all: Map<String, Any?>): String {
        val sb = StringBuilder()
        for (k in all.keys.sorted()) {
            if (prefSkipped(k)) continue
            val line = when (val v = all[k]) {
                is Boolean -> "b" to v.toString()
                is Int -> "i" to v.toString()
                is Long -> "l" to v.toString()
                is Float -> "f" to v.toString()
                is String -> "s" to esc(v)
                is Set<*> -> "S" to v.map { esc(it.toString()) }.sorted().joinToString("\u001F")
                else -> null
            } ?: continue
            sb.append(line.first).append('\t').append(esc(k)).append('\t').append(line.second).append('\n')
        }
        return sb.toString()
    }

    fun decodePrefs(text: String): List<Pref> = text.lines().mapNotNull { l ->
        if (l.isBlank()) return@mapNotNull null
        val p = l.split('\t', limit = 3)
        if (p.size < 3 || p[0].length != 1 || p[0][0] !in "bilfsS") return@mapNotNull null
        val key = unesc(p[1])
        if (prefSkipped(key)) return@mapNotNull null
        Pref(p[0][0], key, p[2])
    }

    /** Значение настройки нужного типа, либо null, если значение не разбирается. */
    fun prefValue(p: Pref): Any? = when (p.type) {
        'b' -> p.value.toBooleanStrictOrNull()
        'i' -> p.value.toIntOrNull()
        'l' -> p.value.toLongOrNull()
        'f' -> p.value.toFloatOrNull()
        's' -> unesc(p.value)
        'S' -> if (p.value.isEmpty()) emptySet<String>() else p.value.split('\u001F').map { unesc(it) }.toSet()
        else -> null
    }
}
