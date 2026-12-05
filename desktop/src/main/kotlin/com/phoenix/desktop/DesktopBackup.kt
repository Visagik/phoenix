package com.phoenix.desktop

import com.phoenix.app.AutoBackupPolicy
import com.phoenix.app.Backup
import com.phoenix.app.ImportReport
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Резервная копия на ПК: тот же файл, что у телефона (`Backup.export/import`), с корнем данных ПК. Сопоставление настроек —
 * в [DesktopBackupSettings]; ключи «только телефон» лежат в [storeFile] и возвращаются в следующий экспорт.
 */
object DesktopBackup {
    /** Имя файла, как у телефона при сохранении перед переустановкой: `phoenix-backup-20261203-1530.txt`. */
    fun defaultName(now: LocalDateTime): String = "phoenix-backup-" + now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".txt"

    /** Настройки ПК, которые участвуют в копии, строками. */
    fun pcMap(s: DesktopSettings): Map<String, String> = linkedMapOf(
        "intervalHours" to s.intervalHours.toString(),
        "lang" to s.lang,
        "autoFailover" to s.autoFailover.toString(),
        "checkServices" to s.checkServices.toString(),
        "autoBackup" to s.autoBackup.toString(),
    )

    fun applyPc(s: DesktopSettings, m: Map<String, String>) {
        m["intervalHours"]?.toIntOrNull()?.let { s.intervalHours = it }
        m["lang"]?.let { s.lang = it }
        m["autoFailover"]?.let { s.autoFailover = it == "true" }
        m["checkServices"]?.let { s.checkServices = it == "true" }
        m["autoBackup"]?.let { s.autoBackup = it == "true" }
    }

    private fun loadStore(f: File): DesktopBackupSettings.PhoneOnly =
        try { if (f.exists()) DesktopBackupSettings.PhoneOnly.decode(f.readText(Charsets.UTF_8)) else DesktopBackupSettings.PhoneOnly() } catch (_: Exception) { DesktopBackupSettings.PhoneOnly() }

    /** Текст копии. [root] — корень данных ПК (папка режимов `mode_bl` и файлы режимов лежат там же, где у телефона). */
    fun export(root: File, s: DesktopSettings, storeFile: File, stamp: String = OffsetDateTime.now().toString(), withLog: Boolean = true): String {
        val store = loadStore(storeFile)
        return Backup.export(root, DesktopBackupSettings.export(pcMap(s), store), stamp, withLog, DesktopBackupSettings.exportLists(store))
    }

    /** Загрузка: файлы режимов — через `Backup.import`, общие настройки — в [s], «только телефон» — в [storeFile]. */
    fun import(root: File, text: String, s: DesktopSettings, storeFile: File): ImportReport {
        if (text.length > Backup.MAX_IMPORT_CHARS) throw IOException("файл слишком большой для копии Phoenix")
        val report = Backup.import(root, text)
        val imp = DesktopBackupSettings.import(report.settings, report.lists, loadStore(storeFile), pcMap(s))
        applyPc(s, imp.pc)
        try {
            write0600(storeFile, imp.store.encode())
        } catch (e: Exception) {
            return ImportReport(report.settings, report.notes + imp.notes + "Настройки «только телефон» не сохранены: ${e.message}", report.lists)
        }
        return ImportReport(report.settings, report.notes + imp.notes, report.lists)
    }

    /** Запись файла с правами 0600 (в копии ключи серверов): временный файл создаётся уже с этими правами, затем переименование. */
    fun write0600(f: File, text: String) {
        val dir = (f.absoluteFile.parentFile ?: File(".")).also { it.mkdirs() }
        val attr = try { PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")) } catch (_: Exception) { null }
        val tmp = try {
            if (attr != null) Files.createTempFile(dir.toPath(), ".phoenix-", ".tmp", attr) else Files.createTempFile(dir.toPath(), ".phoenix-", ".tmp")
        } catch (_: UnsupportedOperationException) {
            Files.createTempFile(dir.toPath(), ".phoenix-", ".tmp")
        }
        try {
            Files.write(tmp, text.toByteArray(Charsets.UTF_8))
            try {
                Files.move(tmp, f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp, f.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            try { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------")) } catch (_: UnsupportedOperationException) { }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    /** Читает файл копии; слишком большой — ошибка до чтения всего. */
    fun readFile(f: File): String {
        if (f.length() > Backup.MAX_IMPORT_CHARS.toLong() * 4) throw IOException("файл слишком большой для копии Phoenix")
        return f.readText(Charsets.UTF_8)
    }

    /**
     * Автокопия (политика общая с телефоном: раз в неделю, хранятся 3 последние, без журнала загрузок).
     * @return true, если копия сделана
     */
    fun autoRunIfDue(root: File, s: DesktopSettings, storeFile: File, dir: File, now: Long, log: (String) -> Unit): Boolean {
        try {
            if (!s.autoBackup || !AutoBackupPolicy.due(s.lastAutoBackupMs, now)) return false
            val text = export(root, s, storeFile, withLog = false)
            dir.mkdirs()
            write0600(File(dir, AutoBackupPolicy.fileName(LocalDate.now().toString())), text)
            AutoBackupPolicy.toDelete(dir.list()?.toList().orEmpty()).forEach { File(dir, it).delete() }
            s.lastAutoBackupMs = now
            log("BACKUP: автокопия сохранена (${text.length / 1024} КБ), хранятся последние ${AutoBackupPolicy.KEEP}")
            return true
        } catch (e: Throwable) {
            try { log("BACKUP: автокопия не удалась: ${e.message}") } catch (_: Throwable) { }
            return false
        }
    }
}
