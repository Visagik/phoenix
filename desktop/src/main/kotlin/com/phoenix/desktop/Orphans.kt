package com.phoenix.desktop

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Остановка ядер Xray, оставшихся от прошлого запуска (например, после `kill -9`: дочерний процесс JVM сам не умирает).
 * Решения принимает [OrphanPlan]; здесь — чтение файлов `xray-*.pid` в `run/`, `/proc/<pid>/exe` и сигналы.
 * Процесс останавливается только если его исполняемый файл — тот, что мы записали при запуске; чужие не трогаем.
 */
object Orphans {
    fun pidFiles(dir: File = Paths.runDir): List<File> = dir.listFiles { f -> f.name.startsWith("xray-") && f.name.endsWith(".pid") }?.sortedBy { it.name }.orEmpty()

    fun exeOfLive(pid: Long): String? {
        val h = ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive } ?: return null
        return try { Files.readSymbolicLink(Path.of("/proc/$pid/exe")).toString() } catch (_: Exception) { h.info().command().orElse(null) }
    }

    /** Возвращает строки для журнала. [wait] — пауза между SIGTERM и SIGKILL (мс). */
    fun sweep(dir: File = Paths.runDir, selfPid: Long = ProcessHandle.current().pid(), waitMs: Long = 2_000, log: (String) -> Unit): Int {
        var killed = 0
        val files = pidFiles(dir)
        val records = ArrayList<PidRecord>()
        for (f in files) {
            val rec = try { OrphanPlan.parse(f.name, f.readText()) } catch (_: Exception) { null }
            if (rec == null) f.delete() else records += rec
        }
        val verdicts = OrphanPlan.select(records, selfPid, ownerAlive = { ProcessHandle.of(it).map { h -> h.isAlive }.orElse(false) }, exeOf = ::exeOfLive)
        for (v in verdicts) {
            val file = File(dir, v.record.file)
            when (v.action) {
                OrphanAction.OWN, OrphanAction.OWNER_ALIVE -> Unit
                OrphanAction.GONE, OrphanAction.FOREIGN -> { file.delete(); File(dir, v.record.file.removeSuffix(".pid") + ".json").delete() }
                OrphanAction.KILL -> {
                    val h = ProcessHandle.of(v.record.xrayPid).orElse(null)
                    if (h != null) {
                        h.destroy()
                        val end = System.currentTimeMillis() + waitMs
                        while (h.isAlive && System.currentTimeMillis() < end) Thread.sleep(50)
                        // повторная проверка перед SIGKILL: за паузу pid мог достаться другой программе
                        if (h.isAlive && OrphanPlan.normalizeExe(exeOfLive(v.record.xrayPid).orEmpty()) == OrphanPlan.normalizeExe(v.record.exe)) h.destroyForcibly()
                        killed++
                        log("CORE: остановил ядро от прошлого запуска (pid ${v.record.xrayPid})")
                    }
                    file.delete()
                    File(dir, v.record.file.removeSuffix(".pid") + ".json").delete()
                }
            }
        }
        return killed
    }
}
