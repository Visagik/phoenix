package com.phoenix.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Как идёт скачивание и установка новой версии (по кнопке пользователя). */
data class InstallProgress(val stage: Stage = Stage.IDLE, val percent: Int = 0, val error: String = "", val file: String = "") {
    /** REINSTALL_READY — файл сохранён в Загрузки, но поверх не встанет: пользователю нужно удалить Phoenix и поставить его вручную. */
    enum class Stage { IDLE, DOWNLOADING, VERIFYING, INSTALLING, NEED_PERMISSION, FAILED, REINSTALL_READY }
}

/**
 * Скачивание и установка новой версии по выбору пользователя. Берётся только файл из релиза на GitHub; перед установкой проверяются
 * контрольная сумма (если GitHub её отдал), имя пакета и номер версии. Подпись проверяет сам Android: обновление, подписанное другим ключом,
 * не встанет поверх этого приложения.
 */
object UpdateInstaller {
    private const val MAX_BYTES = 200L * 1024 * 1024
    const val ACTION_RESULT = "com.phoenix.app.INSTALL_RESULT"

    /** Итог от приёмника системного установщика (отмена, ошибка): экран подхватывает его и снова включает кнопку. */
    val external = kotlinx.coroutines.flow.MutableStateFlow(InstallProgress())

    fun canInstall(context: Context): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Открыть системное окно «Установка из этого источника», чтобы пользователь разрешил установку из Phoenix. */
    fun openPermissionSettings(context: Context) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
        }
    }

    /** Скачать, проверить и передать системе на установку. Блокирующий: вызывать не с главного потока. */
    fun downloadAndInstall(context: Context, onProgress: (InstallProgress) -> Unit) {
        val settings = AppSettings(context)
        val url = settings.updateApkUrl
        fun fail(msg: String) { onProgress(InstallProgress(InstallProgress.Stage.FAILED, error = msg)); try { Storage(context).log("UPDATE: $msg") } catch (_: Throwable) { } }
        if (url.isEmpty() || !UpdateCheck.trustedDownloadUrl(url)) return fail("в релизе нет файла APK")
        // без контрольной суммы устанавливать нельзя: ответ GitHub могли подменить
        if (settings.updateApkSha.isEmpty()) return fail("в релизе нет контрольной суммы — скачайте файл со страницы релиза")
        if (!canInstall(context)) { onProgress(InstallProgress(InstallProgress.Stage.NEED_PERMISSION)); return }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        if (dir.usableSpace < UpdateCheck.neededBytes(settings.updateApkSize)) return fail("не хватает свободного места (нужно около ${UpdateCheck.neededBytes(settings.updateApkSize) / 1_000_000} МБ)")
        val file = File(dir, "phoenix-update.apk")
        try {
            onProgress(InstallProgress(InstallProgress.Stage.DOWNLOADING, 0))
            val digest = MessageDigest.getInstance("SHA-256")
            download(context, url, file, settings.updateApkSize, digest) { onProgress(InstallProgress(InstallProgress.Stage.DOWNLOADING, it)) }
            onProgress(InstallProgress(InstallProgress.Stage.VERIFYING))
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!UpdateCheck.digestMatches(settings.updateApkSha, actual)) { file.delete(); return fail("контрольная сумма скачанного файла не совпала") }
            val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            if (info == null || info.packageName != context.packageName) { file.delete(); return fail("скачанный файл — не Phoenix") }
            val have = context.packageManager.getPackageInfo(context.packageName, 0)
            val newCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
            val haveCode = if (Build.VERSION.SDK_INT >= 28) have.longVersionCode else @Suppress("DEPRECATION") have.versionCode.toLong()
            // тот же номер допускается только при переходе на другой вариант (отладочная ↔ обычная сборка): иначе при ошибке в именах файлов выпуска получился бы бесконечный круг
            val variantSwitch = ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE != 0) != ((have.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            if (!UpdateInstall.codeAllowed(newCode, haveCode, variantSwitch)) { file.delete(); return fail(UpdateInstall.refusal(newCode, haveCode)) }
            // ключ подписи скачанного файла — надёжнее строки в описании релиза: если он другой, Android откажет, поэтому не пытаемся ставить
            if (ReinstallPlan.neededByFile(AppSigning.ownCerts(context), AppSigning.fileCerts(context, file.absolutePath))) {
                settings.updateReinstall = true
                val name = ReinstallPlan.apkFileName(settings.updateTag)
                val saved = Exporter.saveFileToDownloads(context, name, "application/vnd.android.package-archive", file)
                file.delete()
                if (!saved) return fail("не удалось сохранить файл в Загрузки")
                try { Storage(context).log("UPDATE: новая версия подписана другим ключом — поверх не встанет, файл сохранён в Загрузки/Phoenix/$name, нужна переустановка") } catch (_: Throwable) { }
                onProgress(InstallProgress(InstallProgress.Stage.REINSTALL_READY, 100, file = name))
                return
            }
            onProgress(InstallProgress(InstallProgress.Stage.INSTALLING))
            install(context, file)
        } catch (e: Exception) {
            file.delete()
            fail("не удалось скачать: " + (e.message ?: e.javaClass.simpleName).take(120))
        }
    }

    /**
     * Страница приложения Phoenix в системных настройках: кнопка «Удалить» там. Окно удаления напрямую (ACTION_DELETE) требует разрешения
     * REQUEST_DELETE_PACKAGES; оно убрано в 3.9.68, потому что Play Protect блокировал сборку 3.9.67 как вредоносную (причина не подтверждена).
     */
    fun requestUninstall(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }

    private fun download(context: Context, url: String, out: File, expectedSize: Long, digest: MessageDigest, progress: (Int) -> Unit) {
        var current = url
        var hops = 0
        val ua = "Phoenix/" + UpdateChecker.currentVersion(context)
        while (true) {
            if (!UpdateCheck.trustedDownloadUrl(current)) throw java.io.IOException("адрес загрузки не на GitHub")
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", ua)
            try {
                val code = c.responseCode
                if (code in 301..308 && code != 304 && hops < 5) {
                    current = URL(URL(current), c.getHeaderField("Location") ?: throw java.io.IOException("перенаправление без адреса")).toString()
                    hops++
                    continue
                }
                if (code != 200) throw java.io.IOException("ответ $code")
                val total = (if (android.os.Build.VERSION.SDK_INT >= 24) c.contentLengthLong else c.contentLength.toLong()).takeIf { it > 0 } ?: expectedSize // contentLengthLong — API 24
                if (total > MAX_BYTES) throw java.io.IOException("файл слишком большой")
                var done = 0L
                var last = -1
                c.inputStream.use { ins ->
                    out.outputStream().use { os ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            if (done > MAX_BYTES) throw java.io.IOException("файл слишком большой")
                            if (total > 0) { val p = (done * 100 / total).toInt().coerceIn(0, 100); if (p != last) { last = p; progress(p) } }
                        }
                    }
                }
                if (total > 0 && done != total) throw java.io.IOException("файл скачан не полностью")
                return
            } finally {
                c.disconnect()
            }
        }
    }

    private fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { ins -> session.openWrite("phoenix.apk", 0, file.length()).use { os -> ins.copyTo(os); session.fsync(os) } }
            val intent = Intent(context, InstallResultReceiver::class.java).setAction(ACTION_RESULT)
            val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
            session.commit(android.app.PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }
}

/** Ответ установщика Android: при необходимости показывает окно подтверждения, ошибки пишет в журнал и показывает коротким сообщением. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) try { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
            }
            PackageInstaller.STATUS_SUCCESS -> try { Storage(context).log("UPDATE: новая версия установлена") } catch (_: Throwable) { }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                // пользователь закрыл окно подтверждения: кнопка снова доступна
                UpdateInstaller.external.value = InstallProgress()
            }
            else -> {
                UpdateInstaller.external.value = InstallProgress(InstallProgress.Stage.FAILED, error = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(160))
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(160)
                try { Storage(context).log("UPDATE: установка не удалась: $msg") } catch (_: Throwable) { }
                Toast.makeText(context, tr("Не удалось установить обновление: {}", msg), Toast.LENGTH_LONG).show()
            }
        }
    }
}
