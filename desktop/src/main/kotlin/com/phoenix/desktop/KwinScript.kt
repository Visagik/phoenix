package com.phoenix.desktop

import java.io.File
import java.util.concurrent.TimeUnit

/** Итог внешней команды. */
data class CmdResult(val code: Int, val out: String)

/**
 * Скрипт KWin «phoenix-active»: установка, включение и удаление — только по кнопке в «Настройках». Команды в одном месте:
 * - копирование `metadata.json` и `contents/code/main.js` из ресурсов в `~/.local/share/kwin/scripts/phoenix-active/`;
 * - `kwriteconfig6 --file kwinrc --group Plugins --key phoenix-activeEnabled true` (при удалении `false`);
 * - `dbus-send --session --dest=org.kde.KWin /KWin org.kde.KWin.reconfigure` — KWin перечитывает настройки;
 * - `kreadconfig6 --file kwinrc --group Plugins --key phoenix-activeEnabled` — включён ли.
 * Каждое действие пишется в журнал строкой `KWIN: …`; ошибка возвращается текстом (для окна), исключений наружу не бросается.
 */
class KwinScript(
    private val home: File = File(System.getProperty("user.home")),
    private val run: (List<String>) -> CmdResult? = ::runCmd,
    private val resource: (String) -> ByteArray? = { name -> KwinScript::class.java.getResourceAsStream("/kwin/$ID/$name")?.use { it.readBytes() } },
) {
    companion object {
        const val ID = "phoenix-active"
        const val KEY = "${ID}Enabled"
        /** Файлы скрипта (путь в ресурсах и в папке установки совпадает). */
        val FILES = listOf("metadata.json", "contents/code/main.js")

        /** KDE ли рабочий стол: `XDG_CURRENT_DESKTOP` (например «KDE» или «ubuntu:KDE») содержит KDE. */
        fun isKde(currentDesktop: String?): Boolean = currentDesktop.orEmpty().split(':').any { it.trim().equals("KDE", ignoreCase = true) }

        fun runCmd(cmd: List<String>): CmdResult? = try {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else CmdResult(p.exitValue(), out)
        } catch (_: Exception) {
            null
        }

        fun enableCmd(on: Boolean) = listOf("kwriteconfig6", "--file", "kwinrc", "--group", "Plugins", "--key", KEY, if (on) "true" else "false")
        val READ_CMD = listOf("kreadconfig6", "--file", "kwinrc", "--group", "Plugins", "--key", KEY)
        val RECONFIGURE_CMD = listOf("dbus-send", "--session", "--dest=org.kde.KWin", "/KWin", "org.kde.KWin.reconfigure")
    }

    val dir: File get() = File(home, ".local/share/kwin/scripts/$ID")

    fun isInstalled(): Boolean = File(dir, "metadata.json").isFile

    fun isEnabled(): Boolean = run(READ_CMD)?.let { it.code == 0 && it.out.trim() == "true" } == true

    /** Одна команда с записью в журнал; текст ошибки или null. */
    private fun step(cmd: List<String>, what: String, log: (String) -> Unit): String? {
        val r = run(cmd)
        return when {
            r == null -> "$what: не удалось запустить ${cmd.first()} (нет такой программы?)".also { log("KWIN: ошибка — $it") }
            r.code != 0 -> "$what: ${cmd.first()} вернул код ${r.code}${if (r.out.isNotBlank()) " (${r.out.lines().first().take(120)})" else ""}".also { log("KWIN: ошибка — $it") }
            else -> { log("KWIN: $what — готово"); null }
        }
    }

    /** Ставит и включает скрипт. Возвращает текст ошибки или null. */
    fun install(log: (String) -> Unit): String? {
        try {
            for (f in FILES) {
                val bytes = resource(f) ?: return "Скрипт не найден в программе ($f)".also { log("KWIN: ошибка — $it") }
                val target = File(dir, f)
                target.parentFile.mkdirs()
                target.writeBytes(bytes)
            }
            log("KWIN: скрипт скопирован в ${dir.absolutePath}")
        } catch (e: Exception) {
            return "Не удалось скопировать скрипт: ${e.message ?: e.javaClass.simpleName}".also { log("KWIN: ошибка — $it") }
        }
        step(enableCmd(true), "включение скрипта", log)?.let { return it }
        step(RECONFIGURE_CMD, "перечитывание настроек KWin", log)?.let { return it }
        return null
    }

    /** Выключает и удаляет скрипт; каждый шаг делается, даже если предыдущий не удался. Возвращает первую ошибку или null. */
    fun uninstall(log: (String) -> Unit): String? {
        var err: String? = null
        step(enableCmd(false), "выключение скрипта", log)?.let { err = err ?: it }
        step(RECONFIGURE_CMD, "перечитывание настроек KWin", log)?.let { err = err ?: it }
        try {
            if (dir.exists()) {
                if (dir.deleteRecursively()) log("KWIN: скрипт удалён (${dir.absolutePath})")
                else throw java.io.IOException("не удалось удалить ${dir.absolutePath}")
            }
        } catch (e: Exception) {
            val m = "Не удалось удалить скрипт: ${e.message ?: e.javaClass.simpleName}"
            log("KWIN: ошибка — $m")
            err = err ?: m
        }
        return err
    }
}
