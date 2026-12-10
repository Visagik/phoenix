package com.phoenix.app

import android.content.Context
import androidx.work.WorkManager
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Полный снимок: создание и восстановление (замена, не слияние). Правила отбора, манифест, решение и настройки — в чистом [Snapshot].
 * Шифрования нет: в снимке ключи серверов и ссылки подписок. Автоснимков в общие папки нет, файл только через системный выбор.
 */
object SnapshotIO {
    private const val PREFS_NAME = "phoenix"
    private const val UNDO_NAME = "snapshot-before-restore.zip"
    /** Корень данных приложения для временных папок: рядом с filesDir, та же файловая система (переименование без копирования). */
    private fun parentOf(ctx: Context): File = ctx.filesDir.parentFile ?: ctx.filesDir

    class SnapshotException(message: String) : Exception(message)

    class Created(val bytes: Long, val files: Int)

    /** Тот, кого показываем на экране перед заменой. */
    class Pending(val zip: File, val manifest: Snapshot.Manifest, val decision: Snapshot.Decision)

    fun versionCode(ctx: Context): Long = try {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (_: Exception) { 0L }

    fun versionName(ctx: Context): String = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" } catch (_: Exception) { "?" }

    fun variant(): String = if (LiteProfile.ON) "lite" else "full"

    private fun relFiles(root: File): List<String> {
        val out = ArrayList<String>()
        fun walk(d: File, prefix: String) {
            val list = d.listFiles() ?: return
            for (f in list) {
                val rel = if (prefix.isEmpty()) f.name else prefix + "/" + f.name
                if (f.isDirectory) walk(f, rel) else out += rel
            }
        }
        walk(root, "")
        return out
    }

    private fun sha(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ создание

    /** Пишет снимок в [out] (закрывать будет вызывающий). */
    fun create(ctx: Context, out: OutputStream, withLog: Boolean): Created {
        val root = ctx.filesDir
        val chosen = Snapshot.select(relFiles(root), withLog)
        val entries = ArrayList<Snapshot.Entry>()
        val zip = ZipOutputStream(out.buffered())
        var total = 0L
        // сначала файлы данных (сумма считается на лету), манифест — последним: тогда он описывает ровно записанное
        for (rel in chosen) {
            val f = File(root, rel)
            if (!f.isFile) continue
            val md = MessageDigest.getInstance("SHA-256")
            var size = 0L
            zip.putNextEntry(ZipEntry(Snapshot.entryName(rel)))
            try {
                f.inputStream().use { ins -> size = copyHash(ins, zip, md) }
            } catch (_: java.io.FileNotFoundException) { zip.closeEntry(); continue }
            zip.closeEntry()
            entries += Snapshot.Entry(Snapshot.entryName(rel), size, sha(md))
            total += size
        }
        val prefs = Snapshot.encodePrefs(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).all).toByteArray(Charsets.UTF_8)
        zip.putNextEntry(ZipEntry(Snapshot.PREFS)); zip.write(prefs); zip.closeEntry()
        entries += Snapshot.Entry(Snapshot.PREFS, prefs.size.toLong(), sha(MessageDigest.getInstance("SHA-256").also { it.update(prefs) }))
        val m = Snapshot.Manifest(
            Snapshot.FORMAT, versionCode(ctx), versionName(ctx), variant(),
            java.time.OffsetDateTime.now().toString(), withLog, entries,
        )
        zip.putNextEntry(ZipEntry(Snapshot.MANIFEST)); zip.write(Snapshot.manifestText(m).toByteArray(Charsets.UTF_8)); zip.closeEntry()
        zip.finish(); zip.flush()
        return Created(total + prefs.size, entries.size)
    }

    private fun copyHash(ins: InputStream, out: OutputStream, md: MessageDigest): Long {
        val buf = ByteArray(32 * 1024)
        var n: Int
        var size = 0L
        while (ins.read(buf).also { n = it } > 0) { out.write(buf, 0, n); md.update(buf, 0, n); size += n }
        return size
    }

    // ------------------------------------------------------------------ чтение и проверка

    /** Копирует выбранный файл во временный и читает из него манифест. Не zip или нет манифеста — исключение с понятным текстом. */
    fun inspect(ctx: Context, ins: InputStream): Pending {
        val tmp = File(ctx.cacheDir, "snapshot-in.zip")
        tmp.delete()
        tmp.outputStream().use { o -> ins.copyTo(o) }
        val m = readManifest(tmp)
        return Pending(tmp, m, Snapshot.decide(m, versionCode(ctx), variant()))
    }

    fun readManifest(zipFile: File): Snapshot.Manifest {
        try {
            ZipFile(zipFile).use { z ->
                val e = z.getEntry(Snapshot.MANIFEST) ?: throw SnapshotException(tr("в файле нет манифеста снимка"))
                if (e.size > 4_000_000) throw SnapshotException(tr("манифест слишком большой"))
                return Snapshot.parseManifest(z.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) })
            }
        } catch (e: Snapshot.ManifestException) { throw SnapshotException(e.message ?: "?") }
        catch (e: java.util.zip.ZipException) { throw SnapshotException(tr("это не файл снимка Phoenix")) }
    }

    /** Файл начинается как zip (`PK`): отличает снимок от текстовой копии. */
    fun looksLikeZip(first: ByteArray): Boolean = first.size >= 2 && first[0] == 'P'.code.toByte() && first[1] == 'K'.code.toByte()

    /** Распаковывает во временную папку с проверкой путей, размеров и сумм. Возвращает папку `files` внутри и разобранные настройки. */
    private fun extractVerified(ctx: Context, zipFile: File, m: Snapshot.Manifest): Pair<File, List<Snapshot.Pref>> {
        val stage = File(parentOf(ctx), "snapshot_new")
        stage.deleteRecursively()
        val filesDir = File(stage, "files").also { it.mkdirs() }
        val actual = HashMap<String, Pair<Long, String>>()
        var prefsText = ""
        var total = 0L
        ZipFile(zipFile).use { z ->
            val names = HashSet<String>()
            for (e in z.entries()) {
                if (e.isDirectory) continue
                if (e.name == Snapshot.MANIFEST) continue
                if (!Snapshot.entryAllowed(e.name)) throw SnapshotException(tr("в снимке небезопасный путь: {}", e.name.take(80)))
                if (!names.add(e.name)) throw SnapshotException(tr("в снимке повтор записи: {}", e.name.take(80)))
                val md = MessageDigest.getInstance("SHA-256")
                var size = 0L
                if (e.name == Snapshot.PREFS) {
                    val bytes = z.getInputStream(e).use { it.readBytes() }
                    if (bytes.size > 8_000_000) throw SnapshotException(tr("настройки в снимке слишком велики"))
                    md.update(bytes); size = bytes.size.toLong(); prefsText = bytes.toString(Charsets.UTF_8)
                } else {
                    val rel = Snapshot.relFromEntry(e.name)!!
                    val dest = File(filesDir, rel)
                    if (!dest.canonicalPath.startsWith(filesDir.canonicalPath + File.separator)) throw SnapshotException(tr("в снимке небезопасный путь: {}", e.name.take(80)))
                    dest.parentFile?.mkdirs()
                    z.getInputStream(e).use { ins -> dest.outputStream().use { o ->
                        val buf = ByteArray(32 * 1024); var n: Int
                        while (ins.read(buf).also { n = it } > 0) {
                            size += n; total += n
                            if (size > Snapshot.MAX_FILE_BYTES || total > Snapshot.MAX_TOTAL_BYTES) throw SnapshotException(tr("снимок слишком велик"))
                            o.write(buf, 0, n); md.update(buf, 0, n)
                        }
                    } }
                }
                actual[e.name] = size to sha(md)
            }
        }
        val problems = Snapshot.verify(m, actual)
        if (problems.isNotEmpty()) throw SnapshotException(tr("снимок повреждён: {}", problems.first()))
        return filesDir to Snapshot.decodePrefs(prefsText)
    }

    // ------------------------------------------------------------------ восстановление

    class Restored(val configs: Int, val checked: Int)

    /**
     * Замена данных снимком. Порядок: распаковка и проверка → снимок текущего состояния в undo → остановка VPN и фоновой работы →
     * перенос на место (при ошибке всё возвращается) → настройки → перезапуск службы. Любая ошибка до переноса ничего не меняет.
     */
    fun restore(ctx: Context, p: Pending, storage: Storage): Restored {
        if (!p.decision.ok) throw SnapshotException(tr(p.decision.text, *p.decision.args.toTypedArray()))
        val (newFiles, prefs) = extractVerified(ctx, p.zip, p.manifest)
        val root = ctx.filesDir
        // откат на случай, если снимок окажется не тем: одна последняя копия текущего состояния
        try {
            val undo = File(root, "undo").also { it.mkdirs() }
            val tmp = File(undo, "$UNDO_NAME.tmp")
            tmp.outputStream().use { create(ctx, it, withLog = false) }
            val dst = File(undo, UNDO_NAME)
            dst.delete(); if (!tmp.renameTo(dst)) tmp.delete()
        } catch (e: Exception) { throw SnapshotException(tr("не удалось сохранить текущее состояние для отката: {}", e.message)) }

        val wasRunning = VpnState.status.value.phase != VpnPhase.IDLE
        try { PhoenixVpnService.stop(ctx) } catch (_: Throwable) { }
        try {
            val wm = WorkManager.getInstance(ctx)
            for (n in listOf("phoenix_recheck", "phoenix_recheck_cont", "phoenix_recheck_retry", "phoenix_targets_retry", Scheduler.NIGHTLY)) wm.cancelUniqueWork(n)
        } catch (_: Throwable) { }
        if (wasRunning) try { Thread.sleep(1500) } catch (_: InterruptedException) { }

        swapIn(ctx, root, newFiles, keepLog = !p.manifest.withLog)
        applyPrefs(ctx, prefs)
        try { Quarantine.attach(File(root, "quarantine.txt")) } catch (_: Throwable) { }
        try { PoolPolicyStore.load(ctx) } catch (_: Throwable) { }
        File(parentOf(ctx), "snapshot_new").deleteRecursively()
        p.zip.delete()
        val r = counts(root)
        storage.log("SNAPSHOT: восстановлен снимок от ${p.manifest.date.take(10)}, конфигов ${r.configs}, проверенных ${r.checked}")
        try { Scheduler.ensureScheduled(ctx) } catch (_: Throwable) { }
        if (wasRunning) try { PhoenixVpnService.start(ctx) } catch (_: Throwable) { }
        return r
    }

    /** Переносит данные: текущее уходит в `snapshot_old`, новое встаёт на место; при сбое всё возвращается. */
    private fun swapIn(ctx: Context, root: File, newFiles: File, keepLog: Boolean) {
        val old = File(parentOf(ctx), "snapshot_old")
        old.deleteRecursively(); old.mkdirs()
        val keep = HashSet<String>(Snapshot.EXCLUDED_FILES + "undo")
        if (keepLog) keep += "download.log"
        val moved = ArrayList<String>()
        val placed = ArrayList<String>()
        try {
            for (f in root.listFiles().orEmpty()) {
                if (f.name in keep || f.name.endsWith(".tmp")) continue
                if (!f.renameTo(File(old, f.name))) throw SnapshotException(tr("не удалось переместить {}", f.name))
                moved += f.name
            }
            for (f in newFiles.listFiles().orEmpty()) {
                val dst = File(root, f.name)
                if (dst.exists()) dst.deleteRecursively()
                if (!f.renameTo(dst)) throw SnapshotException(tr("не удалось поставить на место {}", f.name))
                placed += f.name
            }
        } catch (e: Exception) {
            for (n in placed) File(root, n).deleteRecursively()
            for (n in moved) File(old, n).renameTo(File(root, n))
            old.deleteRecursively()
            File(parentOf(ctx), "snapshot_new").deleteRecursively()
            throw if (e is SnapshotException) e else SnapshotException(e.message ?: "?")
        }
        old.deleteRecursively()
    }

    /** Настройки: всё прежнее, кроме привязанного к телефону, заменяется значениями снимка. */
    private fun applyPrefs(ctx: Context, prefs: List<Snapshot.Pref>) {
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ed = sp.edit()
        for (k in sp.all.keys) if (!Snapshot.prefSkipped(k)) ed.remove(k)
        for (p in prefs) {
            when (val v = Snapshot.prefValue(p)) {
                is Boolean -> ed.putBoolean(p.key, v)
                is Int -> ed.putInt(p.key, v)
                is Long -> ed.putLong(p.key, v)
                is Float -> ed.putFloat(p.key, v)
                is String -> ed.putString(p.key, v)
                is Set<*> -> ed.putStringSet(p.key, v.map { it.toString() }.toSet())
                else -> { }
            }
        }
        ed.commit()
    }

    /** Для журнала: конфигов в итоговых enriched-файлах и записей проверок сервисов. */
    private fun counts(root: File): Restored {
        var configs = 0; var checked = 0
        val dirs = listOf(root, File(root, "mode_bl"))
        for (d in dirs) {
            val dated = d.listFiles { f -> f.isDirectory && Regex("""\d{4}-\d{2}-\d{2}""").matches(f.name) }?.maxByOrNull { it.name }
            val f = dated?.let { File(it, Snapshot.ENRICHED) }
            if (f != null && f.isFile) try { f.useLines { s -> configs += s.count { "://" in it && !it.startsWith("#") } } } catch (_: Exception) { }
            val c = File(d, "service_checks.tsv")
            if (c.isFile) try { c.useLines { s -> checked += s.count { it.isNotBlank() && !it.startsWith("#") } } } catch (_: Exception) { }
        }
        return Restored(configs, checked)
    }
}
