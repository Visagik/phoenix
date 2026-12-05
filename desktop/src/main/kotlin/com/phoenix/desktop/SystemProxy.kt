package com.phoenix.desktop

import java.io.File

/**
 * Включает системный прокси при подключении и возвращает прежние настройки при отключении. Среда — по `XDG_CURRENT_DESKTOP`:
 * KDE → [SystemProxyKde], семейство GNOME → [SystemProxyGnome], иначе ничего не меняет и говорит об этом.
 *
 * Прежние значения до изменения записываются в файл ([stateFile]); если Phoenix завершили аварийно (kill -9, потеря питания),
 * при следующем запуске окна [recoverLeftover] возвращает их. Одинаково для обеих сред.
 */
class ProxyController(
    val env: ProxyEnv,
    private val backend: ProxyBackend?,
    private val stateFile: File,
) {
    private var before: Map<String, String?>? = null
    private var active = false

    val available: Boolean get() = backend?.available() == true

    /** Снимок, запись файла отката, включение. При неудаче сразу возвращает прежнее: наполовину включённый прокси хуже выключенного. */
    fun enable(socksPort: Int, httpPort: Int): Boolean {
        val b = backend ?: return false
        if (!active) recoverLeftover()
        val snap = b.snapshot()
        before = snap
        if (snap != null) ProxyPlan.encodeBackup(env, snap)?.let { runCatching { stateFile.writeText(it) } }
        active = b.enable(socksPort, httpPort)
        if (!active) {
            b.restore(snap)
            stateFile.delete()
        }
        return active
    }

    /** Возвращает настройки как были (без снимка — выключает прокси) и удаляет файл отката, если всё записалось. */
    fun restore(): Boolean {
        val b = backend ?: return false
        val ok = b.restore(before)
        if (ok) stateFile.delete()
        active = false
        before = null
        return ok
    }

    /** Остался файл отката от прошлого запуска, который не вернул настройки: вернуть. Возвращает строку для журнала или null. */
    fun recoverLeftover(): String? {
        val b = backend ?: return null
        if (active || !stateFile.isFile) return null
        val text = runCatching { stateFile.readText() }.getOrNull() ?: return null
        val parsed = ProxyPlan.decodeBackup(text)
        if (parsed == null) {
            stateFile.delete()
            return "PROXY: файл отката испорчен — удалён, настройки прокси не менял"
        }
        if (parsed.first != env) {
            stateFile.delete()
            return "PROXY: файл отката от другой среды (${parsed.first}) — удалён, настройки не менял"
        }
        val ok = b.restore(parsed.second)
        if (ok) stateFile.delete()
        return if (ok) "PROXY: прошлый запуск не вернул системный прокси — вернул прежние настройки" else "PROXY: не удалось вернуть прежние настройки прокси после прошлого запуска — повторю при следующем запуске"
    }
}

object SystemProxy {
    private val desktop: String? get() = System.getenv("XDG_CURRENT_DESKTOP")

    private val controller: ProxyController by lazy {
        val env = ProxyPlan.envOf(desktop)
        val backend: ProxyBackend? = when (env) {
            ProxyEnv.KDE -> SystemProxyKde()
            ProxyEnv.GNOME -> SystemProxyGnome()
            ProxyEnv.UNSUPPORTED -> null
        }
        ProxyController(env, backend, File(Paths.dataDir, "proxy-before.txt"))
    }

    /** gsettings «'manual'» → manual */
    fun unquote(v: String): String = v.trim().removeSurrounding("'")

    /** Подпись для окна: какая среда найдена. */
    fun describe(): String = ProxyPlan.describe(controller.env, desktop)

    val available: Boolean get() = controller.available

    /** Что сказать, если системный прокси включить нельзя (для сообщения при подключении). */
    fun unavailableNote(socksPort: Int, httpPort: Int): String = when (controller.env) {
        ProxyEnv.UNSUPPORTED -> " Системный прокси не поддерживается (${describe()}): укажите в программах SOCKS 127.0.0.1:$socksPort или HTTP 127.0.0.1:$httpPort."
        ProxyEnv.KDE -> " kreadconfig6/kwriteconfig6 не найдены: укажите в программах SOCKS 127.0.0.1:$socksPort или HTTP 127.0.0.1:$httpPort."
        ProxyEnv.GNOME -> " gsettings не найден: укажите в программах SOCKS 127.0.0.1:$socksPort или HTTP 127.0.0.1:$httpPort."
    }

    fun enable(socksPort: Int, httpPort: Int): Boolean = controller.enable(socksPort, httpPort)

    fun restore(): Boolean = controller.restore()

    fun recoverLeftover(): String? = controller.recoverLeftover()
}
