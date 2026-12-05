package com.phoenix.desktop

import com.phoenix.app.NetHooks
import com.phoenix.app.NetState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Источник сети для рабочего стола Linux: вид, метка и «место» (как `NetInfo` на телефоне) по выводу NetworkManager.
 * Разбор — [NmParse]; здесь запуск `nmcli`, кеш на 2,5 с и слежение процессом `nmcli monitor`.
 *
 * Команды: `nmcli -v` (есть ли), `nmcli -t -f [NmParse.DEVICE_FIELDS] device show` (состояние), `nmcli monitor` (события; одна строка — одно событие).
 * Нет `nmcli` или NetworkManager не отвечает — всё работает как раньше: метка «linux», сеть «не известна» (не offline, не mobile).
 */
object LinuxNet {
    const val FALLBACK = "linux"
    const val CACHE_MS = 2_500L
    const val RESTART_MS = 5_000L
    private const val DEBOUNCE_MS = 800L

    /** Запуск команды: вывод или null (нет программы, ошибка, таймаут). Подменяется в тестах. */
    @Volatile internal var runner: (List<String>) -> String? = ::runProcess
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    private val lock = Any()
    private var present: Boolean? = null
    private var cached: Pair<Long, NmNet>? = null

    internal fun reset() = synchronized(lock) { present = null; cached = null }

    /** Забыть последнее чтение (после пробуждения): следующий вызов прочитает сеть заново. */
    fun invalidate() = synchronized(lock) { cached = null }

    private fun runProcess(cmd: List<String>): String? = try {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment()["LC_ALL"] = "C"
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else if (p.exitValue() == 0) out else null
    } catch (_: Exception) {
        null
    }

    /** nmcli есть и отвечает (результат запоминается; перепроверяется при сбросе). */
    fun available(): Boolean = synchronized(lock) {
        present ?: (runner(listOf("nmcli", "-v")) != null).also { present = it }
    }

    /** Текущая сеть или null, если определить нельзя. Кеш [CACHE_MS]; [force] читает заново. */
    fun net(force: Boolean = false): NmNet? = synchronized(lock) {
        if (!available()) return null
        val now = clock()
        val c = cached
        if (!force && c != null && now - c.first in 0 until CACHE_MS) return c.second
        val out = runner(listOf("nmcli", "-t", "-f", NmParse.DEVICE_FIELDS, "device", "show"))
        if (out == null) return c?.second // NetworkManager не ответил: остаёмся при прежнем значении, если оно было
        NmParse.parse(out).also { cached = now to it }
    }

    fun label(): String = net()?.let { NmParse.label(it) } ?: FALLBACK
    fun place(): String = net()?.let { NmParse.place(it) } ?: FALLBACK
    fun isOffline(): Boolean = net()?.kind == NmKind.NONE
    fun isMobile(): Boolean = net()?.kind == NmKind.MOBILE

    /** Строка журнала о смене сети: тот же вид, что на телефоне (`NET: сеть сменилась: A → B`), плюс признак лимитной сети. */
    fun changeLine(old: String, new: String, metered: Boolean): String =
        "NET: сеть сменилась: ${old.ifEmpty { "?" }} → $new (лимитная: ${if (metered) "да" else "нет"})"

    /**
     * Ставит крючки `NetHooks` (метка, offline, mobile) на источник nmcli. Без nmcli оставляет метку «linux» и пишет одну строку в журнал.
     * Вызывать один раз при старте.
     */
    fun install(log: (String) -> Unit) {
        reset()
        NetHooks.label = { label() }
        NetHooks.offline = { isOffline() }
        NetHooks.mobile = { isMobile() }
        if (!available()) log("NET: nmcli не найден или NetworkManager не отвечает — метка сети «$FALLBACK», за сетью не слежу")
    }

    /**
     * Слежение: `nmcli monitor`, на событие сеть перечитывается; если место изменилось — [log] получает строку смены, [NetState.shake] ставится на сейчас.
     * Процесс умер — перезапуск через [RESTART_MS], не чаще. Без nmcli ничего не делает. Возвращает задачу (отмена закрывает процесс).
     */
    fun watch(scope: CoroutineScope, log: (String) -> Unit): Job? {
        if (!available()) return null
        var last = place()
        net()?.let { log("NET: сеть при запуске: $last (лимитная: ${if (it.metered) "да" else "нет"})") }
        val events = Channel<Unit>(Channel.CONFLATED)
        val job = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            launch {
                for (e in events) {
                    delay(DEBOUNCE_MS)
                    events.tryReceive() // события пачкой — читаем сеть один раз
                    val n = net(force = true) ?: continue
                    val now = NmParse.place(n)
                    if (now != last) {
                        log(changeLine(last, now, n.metered))
                        NetState.shake(clock())
                        last = now
                    }
                }
            }
            while (isActive) {
                val p = try { ProcessBuilder("nmcli", "monitor").redirectErrorStream(true).also { it.environment()["LC_ALL"] = "C" }.start() } catch (_: Exception) { null }
                if (p != null) {
                    val hook = Thread { p.destroy() }
                    try { Runtime.getRuntime().addShutdownHook(hook) } catch (_: Exception) { }
                    coroutineContext[Job]?.invokeOnCompletion { p.destroyForcibly() }
                    try {
                        p.inputStream.bufferedReader().use { r -> while (true) { r.readLine() ?: break; events.trySend(Unit) } }
                    } catch (_: Exception) { }
                    p.destroyForcibly()
                    try { Runtime.getRuntime().removeShutdownHook(hook) } catch (_: Exception) { }
                }
                delay(RESTART_MS)
            }
        }
        return job
    }
}
