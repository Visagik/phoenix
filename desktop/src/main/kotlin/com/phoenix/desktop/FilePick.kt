package com.phoenix.desktop

import java.io.File

/** Итог выбора файла: выбрали, отменили (дальше не идём) или способ недоступен (идём на следующий). */
sealed class PickResult {
    class Picked(val file: File) : PickResult()
    object Cancelled : PickResult()
    class Unavailable(val reason: String) : PickResult()
}

/** Системный диалог выбора файла через портал; реализация — [PortalFileChooser] (dbus-java), в стенде её нет. */
interface PortalChooser {
    /** @param startDir папка, с которой открыть диалог; @param defaultName имя файла по умолчанию (для сохранения). */
    suspend fun choose(save: Boolean, title: String, defaultName: String, startDir: String): PickResult
}

/**
 * Чистая логика выбора файла: разбор ответов портала, kdialog и zenity, проверка пути, введённого вручную.
 * Процессы и D-Bus здесь не трогаются: они в [FilePicker] и [PortalFileChooser].
 */
object FilePick {
    /** Адрес из ответа портала → файл. Только `file://` (и `file://localhost/`); остальное — null. */
    fun uriToFile(uri: String): File? {
        val u = uri.trim()
        if (u.length < 7 || !u.regionMatches(0, "file://", 0, 7, ignoreCase = true)) return null
        var rest = u.substring(7)
        if (rest.startsWith("localhost/", ignoreCase = true)) rest = rest.substring(9)
        if (!rest.startsWith("/")) return null
        val path = percentDecode(rest) ?: return null
        if (path.isEmpty() || path.contains('\u0000')) return null
        return File(path)
    }

    /** `%XX` → байты, байты → UTF-8. Плюс остаётся плюсом (это путь, а не форма). Плохой `%` — null. */
    internal fun percentDecode(s: String): String? {
        val out = java.io.ByteArrayOutputStream()
        val lit = StringBuilder()
        fun flush() { if (lit.isNotEmpty()) { out.write(lit.toString().toByteArray(Charsets.UTF_8)); lit.setLength(0) } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                val h = s.substring(i + 1, minOf(i + 3, s.length))
                if (h.length < 2 || !h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                flush()
                out.write(h.toInt(16))
                i += 3
            } else {
                lit.append(c)
                i++
            }
        }
        flush()
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Путь объекта запроса, на который портал пришлёт ответ: `/org/freedesktop/portal/desktop/request/<ОТПРАВИТЕЛЬ>/<токен>`. */
    fun predictRequestPath(uniqueName: String, token: String): String {
        val sender = uniqueName.removePrefix(":").replace('.', '_')
        return "/org/freedesktop/portal/desktop/request/$sender/$token"
    }

    private const val TOKEN_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

    /** Токен запроса: `phoenix_` + случайные [a-z0-9] (портал допускает только [A-Za-z0-9_]). */
    fun newToken(rnd: kotlin.random.Random = kotlin.random.Random.Default): String =
        "phoenix_" + (1..12).map { TOKEN_CHARS[rnd.nextInt(TOKEN_CHARS.length)] }.joinToString("")

    /** С чего начать: для сохранения «папка/имя», для загрузки «папка/». */
    fun startPath(dir: String, name: String, save: Boolean): String {
        val d = dir.trimEnd('/')
        return if (save && name.isNotEmpty()) "$d/$name" else "$d/"
    }

    const val FILTER_NAME = "Копия Phoenix"

    /** Аргументы kdialog (без имени программы). */
    fun kdialogArgs(save: Boolean, title: String, startPath: String): List<String> =
        listOf("--title", title, if (save) "--getsavefilename" else "--getopenfilename", startPath, "*.txt|$FILTER_NAME (*.txt)")

    /** Аргументы zenity (без имени программы). */
    fun zenityArgs(save: Boolean, title: String, startPath: String): List<String> = buildList {
        add("--file-selection")
        add("--title=$title")
        if (save) { add("--save"); add("--confirm-overwrite") }
        add("--filename=$startPath")
        add("--file-filter=$FILTER_NAME | *.txt")
        add("--file-filter=Все файлы | *")
    }

    /** Ответ kdialog/zenity: 0 и путь — выбрано; 1 — отмена; всё остальное — программа не сработала. */
    fun parseToolOutput(exit: Int, stdout: String): PickResult = when (exit) {
        0 -> {
            val line = stdout.lineSequence().map { it.trim('\r', '\n') }.firstOrNull { it.isNotBlank() }
            when {
                line == null -> PickResult.Unavailable("пустой ответ")
                !line.startsWith("/") -> PickResult.Unavailable("ответ не похож на путь")
                else -> PickResult.Picked(File(line))
            }
        }
        1 -> PickResult.Cancelled
        else -> PickResult.Unavailable("код выхода $exit")
    }

    /** `~` и `~/…` → домашняя папка; остальное как есть. */
    fun expandPath(text: String, home: String = System.getProperty("user.home") ?: ""): String {
        val t = text.trim()
        return when {
            t == "~" -> home
            t.startsWith("~/") -> home.trimEnd('/') + t.substring(1)
            else -> t
        }
    }

    /**
     * Проверка пути, введённого вручную. Текст ошибки или null.
     * Загрузка: файл должен быть. Сохранение: должна быть папка (вопрос о перезаписи задаёт окно).
     */
    fun checkManualPath(
        text: String, save: Boolean, exists: (String) -> Boolean, parentExists: (String) -> Boolean,
        home: String = System.getProperty("user.home") ?: "",
    ): String? {
        if (text.isBlank()) return "Введите путь к файлу"
        val p = expandPath(text, home)
        if (!p.startsWith("/")) return "Нужен полный путь: он начинается с / или с ~"
        if (p.endsWith("/")) return "Это папка, укажите имя файла"
        if (save) {
            val parent = p.substringBeforeLast('/', "").ifEmpty { "/" }
            if (!parentExists(parent)) return "Такой папки нет: $parent"
        } else if (!exists(p)) {
            return "Файла нет: $p"
        }
        return null
    }

    /** При сохранении без расширения добавляет `.txt`; с расширением имя не меняется. */
    fun ensureTxt(name: String): String {
        val base = name.substringAfterLast('/')
        return if (base.isNotEmpty() && !base.trimStart('.').contains('.')) "$name.txt" else name
    }
}
