package com.phoenix.desktop

import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface

/** Интерфейс приёма: имя на сессионной шине `org.phoenix.Desktop`, объект `/Active`, метод `Activated(s resourceClass, s pid)`; pid строкой, потому что число из JavaScript KWin может уйти как double. Заголовка окна в нём нет. */
@DBusInterfaceName("org.phoenix.Desktop.Active")
interface PhoenixActive : DBusInterface {
    fun Activated(resourceClass: String, pid: String)
}

private class ActiveObject(private val cb: (String, String) -> Unit) : PhoenixActive {
    override fun getObjectPath(): String = "/Active"
    override fun isRemote(): Boolean = false
    override fun Activated(resourceClass: String, pid: String) = cb(resourceClass, pid)
}

/**
 * Приём сообщений скрипта KWin по D-Bus (dbus-java). Весь код, зависящий от библиотеки, — здесь; разбор и учёт — в [ForegroundLog].
 * Стенд `desktop/tools/check.sh` библиотеку не имеет и проверяет этот файл только на синтаксис, как окно.
 */
class DbusActive : ActiveSource {
    private var conn: DBusConnection? = null

    override fun start(onActivated: (String, String) -> Unit): String? = try {
        stop()
        val c = DBusConnectionBuilder.forSessionBus().build()
        c.requestBusName("org.phoenix.Desktop")
        c.exportObject(ActiveObject(onActivated))
        conn = c
        null
    } catch (e: Throwable) {
        conn = null
        "D-Bus недоступен: ${e.message ?: e.javaClass.simpleName}"
    }

    override fun stop() {
        try { conn?.close() } catch (_: Throwable) { }
        conn = null
    }
}
