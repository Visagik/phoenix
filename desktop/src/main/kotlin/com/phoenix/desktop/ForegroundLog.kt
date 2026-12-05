package com.phoenix.desktop

import java.nio.file.Files
import java.nio.file.Paths

/** Откуда приходят сообщения «окно стало активным» (на KDE — D-Bus из скрипта KWin, см. DbusActive.kt). Отдельный интерфейс, чтобы Engine не зависел от dbus-java. */
interface ActiveSource {
    /** Начать приём; [onActivated] получает класс приложения и номер процесса строкой (заголовок окна не передаётся). Возвращает текст ошибки или null. */
    fun start(onActivated: (resourceClass: String, pid: String) -> Unit): String?
    fun stop()
}

/** Недавнее приложение: идентификатор и время последней активации (мс). */
data class RecentApp(val id: String, val at: Long)

/** Что считать приложением и как долго помнить (как на телефоне: окно 20 минут, оболочка системы приложением не считается). */
object ForegroundIds {
    const val WINDOW_MS = 20 * 60_000L
    /** Не чаще раза в столько мс пишем в журнал «открыто» про одно и то же приложение. */
    const val LOG_GAP_MS = 10_000L
    private const val KEEP = 50

    /** Оболочка рабочего стола и системные окна: приложением не считаются (сравнение по имени исполняемого файла или классу окна, нижний регистр). */
    val SHELL = setOf(
        "plasmashell", "org.kde.plasmashell", "krunner", "org.kde.krunner", "kwin_wayland", "kwin_x11", "ksplashqml",
        "org.kde.polkit-kde-authentication-agent-1", "polkit-kde-authentication-agent-1", "xdg-desktop-portal-kde",
        "org.freedesktop.impl.portal.desktop.kde", "kscreenlocker_greet", "org.kde.kscreenlocker_greet", "ksmserver-logout-greeter",
        "kded6", "plasma-emojier", "org.kde.plasma.emojier", "org.kde.kdeconnect.daemon", "kdeconnectd", "sddm-greeter", "sddm-greeter-qt6",
    )

    /** Исполняемые файлы-«обёртки»: по ним приложение не узнать, берём класс окна. */
    val GENERIC_EXE = setOf("java", "python", "python3", "node", "bash", "sh", "bwrap", "flatpak", "wine", "wine64", "wine-preloader", "electron")

    /** Имя исполняемого файла процесса из `/proc/<pid>/exe` (или null). */
    fun procExe(pid: Int): String? = try {
        Paths.get("/proc/$pid/exe").let { Files.readSymbolicLink(it).fileName?.toString()?.removeSuffix(" (deleted)") }
    } catch (_: Exception) {
        null
    }

    /** pid → идентификатор: имя исполняемого файла (нижний регистр); если его нет или это обёртка — класс окна в нижнем регистре; иначе пусто. */
    fun appId(resourceClass: String, pid: Int, exeOf: (Int) -> String?): String {
        val exe = (if (pid > 0) exeOf(pid) else null)?.trim()?.lowercase().orEmpty()
        if (exe.isNotEmpty() && exe !in GENERIC_EXE) return exe
        return resourceClass.trim().lowercase()
    }

    fun isShell(id: String): Boolean = id in SHELL

    internal fun keep() = KEEP
}

/**
 * Что сейчас открыто, без заголовков окон. [onActivated] получает класс окна и pid строкой (не число — работаем по классу окна), возвращает строку журнала `APP: открыто <id>`
 * (только при смене приложения и не чаще раза в [ForegroundIds.LOG_GAP_MS] мс на одно и то же) или null. Сам Phoenix ([ownPid]) и оболочка не учитываются.
 * [recent] — недавние приложения за [ForegroundIds.WINDOW_MS], свежие первыми, без повторов подряд; для будущего выбора сервера по открытому приложению.
 */
class ForegroundLog(private val ownPid: Int, private val exeOf: (Int) -> String? = ForegroundIds::procExe) {
    private val lock = Any()
    private val entries = ArrayList<RecentApp>() // старые первыми
    private var lastId: String? = null
    private val lastLogged = HashMap<String, Long>()

    fun onActivated(resourceClass: String, pidText: String, now: Long): String? = synchronized(lock) {
        val pid = pidText.trim().toIntOrNull()?.takeIf { it > 0 }
        if (pid != null && pid == ownPid) return null
        val id = ForegroundIds.appId(resourceClass, pid ?: 0, exeOf)
        if (id.isEmpty() || ForegroundIds.isShell(id) || ForegroundIds.isShell(resourceClass.trim().lowercase())) return null
        val last = entries.lastOrNull()
        if (last != null && last.id == id) entries[entries.size - 1] = RecentApp(id, now) else entries += RecentApp(id, now)
        while (entries.size > ForegroundIds.keep()) entries.removeAt(0)
        val changed = id != lastId
        lastId = id
        if (!changed) return null
        val prev = lastLogged[id]
        if (prev != null && now - prev in 0 until ForegroundIds.LOG_GAP_MS) return null
        lastLogged[id] = now
        "APP: открыто $id"
    }

    fun recent(now: Long): List<RecentApp> = synchronized(lock) {
        entries.filter { now - it.at in 0..ForegroundIds.WINDOW_MS }.asReversed()
    }
}
