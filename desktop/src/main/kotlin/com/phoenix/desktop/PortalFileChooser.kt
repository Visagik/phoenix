package com.phoenix.desktop

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import java.io.File

/** `org.freedesktop.portal.FileChooser`: диалог открывает сама система (KDE, GNOME, Cinnamon), приложение получает только адрес файла. */
@DBusInterfaceName("org.freedesktop.portal.FileChooser")
interface PortalFileChooserApi : DBusInterface {
    fun OpenFile(parentWindow: String, title: String, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
    fun SaveFile(parentWindow: String, title: String, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
}

/** Ответ на запрос: сигнал `org.freedesktop.portal.Request.Response(u response, a{sv} results)`. */
@DBusInterfaceName("org.freedesktop.portal.Request")
interface PortalRequestApi : DBusInterface {
    class Response(path: String, val response: UInt32, val results: @JvmSuppressWildcards Map<String, Variant<*>>) :
        DBusSignal(path, response, results)
}

/**
 * Выбор файла через портал. Весь код, зависящий от dbus-java, — здесь; разбор адресов и токенов — в [FilePick].
 * Стенд `desktop/tools/check.sh` библиотеку не имеет и проверяет этот файл только на синтаксис, как [DbusActive].
 * Ответ ждём без времени (человек выбирает долго), но не на потоке окна.
 */
class PortalFileChooser : PortalChooser {
    private class Answer(val code: Int, val uris: List<String>)

    override suspend fun choose(save: Boolean, title: String, defaultName: String, startDir: String): PickResult =
        withContext(Dispatchers.IO) { run(save, title, defaultName, startDir) }

    private suspend fun run(save: Boolean, title: String, defaultName: String, startDir: String): PickResult {
        var conn: DBusConnection? = null
        var handler: AutoCloseable? = null
        try {
            val c = DBusConnectionBuilder.forSessionBus().build()
            conn = c
            val token = FilePick.newToken()
            val predicted = FilePick.predictRequestPath(c.uniqueName, token)
            val answer = CompletableDeferred<Answer>()
            val lock = Any()
            var actual: String? = null
            val early = HashMap<String, Answer>()   // ответ мог прийти раньше, чем вернулся вызов

            // подписка ДО вызова: портал может ответить до того, как мы получим путь запроса
            handler = c.addSigHandler(PortalRequestApi.Response::class.java, DBusSigHandler<PortalRequestApi.Response> { sig ->
                val a = Answer(sig.response.toInt(), uriList(sig.results["uris"]?.value))
                synchronized(lock) {
                    if (sig.path == predicted || sig.path == actual) answer.complete(a) else early[sig.path] = a
                }
            })

            val options = LinkedHashMap<String, Variant<*>>()
            options["handle_token"] = Variant(token)
            options["modal"] = Variant(true)
            if (!save) options["multiple"] = Variant(false)
            if (save && defaultName.isNotEmpty()) options["current_name"] = Variant(defaultName)
            if (startDir.isNotEmpty()) options["current_folder"] = Variant((startDir + "\u0000").toByteArray(Charsets.UTF_8), "ay")
            // фильтры a(sa(us)) не передаём: нужны структуры dbus-java; диалог работает и без них, файл проверяется при чтении

            val api = c.getRemoteObject("org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop", PortalFileChooserApi::class.java)
            val handle = (if (save) api.SaveFile("", title, options) else api.OpenFile("", title, options)).path
            synchronized(lock) {
                actual = handle   // старые порталы отвечают по своему пути, а не по предсказанному
                early[handle]?.let { answer.complete(it) }
            }

            val a = answer.await()
            return when (a.code) {
                0 -> {
                    val f: File? = a.uris.firstOrNull()?.let { FilePick.uriToFile(it) }
                    if (f != null) PickResult.Picked(f) else PickResult.Unavailable("портал вернул не файл")
                }
                1 -> PickResult.Cancelled
                else -> PickResult.Unavailable("портал ответил кодом ${a.code}")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            return PickResult.Unavailable(reason(e))
        } finally {
            try { handler?.close() } catch (_: Throwable) { }
            try { conn?.close() } catch (_: Throwable) { }
        }
    }

    private fun uriList(v: Any?): List<String> = when (v) {
        is Collection<*> -> v.filterIsInstance<String>()
        is Array<*> -> v.filterIsInstance<String>()
        else -> emptyList()
    }

    private fun reason(e: Throwable): String {
        val m = (e.message ?: "").lineSequence().firstOrNull()?.trim().orEmpty()
        return if (m.isEmpty()) e.javaClass.simpleName else "${e.javaClass.simpleName}: $m"
    }
}
