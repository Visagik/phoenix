package com.phoenix.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ProcessBuilder.Redirect

/**
 * Выбор файла для копии. Порядок: портал → kdialog → zenity; дальше, если все недоступны, окно просит путь вручную (`UiFilePick.kt`).
 * «Отмена» на любом уровне — конец: следующий способ пробуется только при отказе (нет портала, ошибка D-Bus, нет программы, код выхода не 0 и не 1).
 * AWT `FileDialog` не используется: на KDE Plasma 6 / Wayland он чёрный.
 */
class FilePicker(
    private val settings: DesktopSettings,
    private val portal: PortalChooser,
    private val log: (String) -> Unit,
    private val pathEnv: () -> String = { System.getenv("PATH") ?: "" },
    private val home: () -> String = { System.getProperty("user.home") ?: "/" },
) {
    /** Папка, с которой открыть диалог: последняя удачная, если она ещё есть, иначе домашняя. */
    fun startDir(): String {
        val last = settings.lastBackupDir
        return if (last.isNotBlank() && File(last).isDirectory) last else home()
    }

    suspend fun pick(save: Boolean, title: String, defaultName: String): PickResult {
        val dir = startDir()
        val name = if (save) defaultName else ""
        val steps = mutableListOf<String>()

        fun done(r: PickResult, what: String): PickResult? = when (r) {
            is PickResult.Picked -> { steps += "$what: выбран"; remember(r.file); logChain(steps); r }
            PickResult.Cancelled -> { steps += "$what: отмена"; logChain(steps); r }
            is PickResult.Unavailable -> { steps += "$what недоступен (${oneLine(r.reason)})"; null }
        }

        done(portal.choose(save, title, name, dir), "портал")?.let { return it }

        val start = FilePick.startPath(dir, name, save)
        for ((tool, args) in listOf(
            "kdialog" to FilePick.kdialogArgs(save, title, start),
            "zenity" to FilePick.zenityArgs(save, title, start),
        )) {
            val exe = findInPath(tool, pathEnv())
            if (exe == null) { steps += "$tool: нет в PATH"; continue }
            done(runTool(exe, args), tool)?.let { return it }
        }
        steps += "ввод пути вручную"
        logChain(steps)
        return PickResult.Unavailable("системный диалог недоступен")
    }

    /** Путь введён в окне: запомнить папку и записать в журнал (сам путь не пишем). */
    fun manualPicked(file: File) {
        remember(file)
        log("PICK: выбор файла: путь введён вручную — выбран")
    }

    private fun remember(file: File) {
        val d = file.absoluteFile.parentFile
        if (d != null && d.isDirectory) settings.lastBackupDir = d.path
    }

    private fun logChain(steps: List<String>) = log("PICK: выбор файла: " + steps.joinToString(" → "))

    private fun oneLine(s: String) = s.replace('\n', ' ').replace('\r', ' ').trim().take(120)

    private suspend fun runTool(exe: File, args: List<String>): PickResult = withContext(Dispatchers.IO) {
        var p: Process? = null
        try {
            val pb = ProcessBuilder(listOf(exe.path) + args)
            pb.redirectError(Redirect.DISCARD)   // stderr отдельно от stdout и в журнал не идёт
            p = pb.start()
            p.outputStream.close()
            val out = String(p.inputStream.readBytes(), Charsets.UTF_8)
            FilePick.parseToolOutput(p.waitFor(), out)
        } catch (e: java.io.IOException) {
            PickResult.Unavailable("не запустился: ${e.javaClass.simpleName}")
        } finally {
            p?.let { if (it.isAlive) it.destroy() }
        }
    }

    companion object {
        /** Ищет исполняемый файл по `PATH` сам, без `which`. */
        fun findInPath(name: String, pathEnv: String, canExec: (File) -> Boolean = { it.isFile && it.canExecute() }): File? =
            pathEnv.split(':').filter { it.isNotEmpty() }.map { File(it, name) }.firstOrNull(canExec)
    }
}
