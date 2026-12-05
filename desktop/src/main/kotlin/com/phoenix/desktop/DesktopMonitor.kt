package com.phoenix.desktop

import com.phoenix.app.Baseline
import com.phoenix.app.LocalSocks
import com.phoenix.app.NetState
import com.phoenix.app.SocksAuth
import com.phoenix.app.Storage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Монитор подключения десктопа (вынесен из Engine в шаге 18, поведение то же): раз в 20 с проверяет связь через ядро, три неудачи подряд — берёт следующий сервер;
 * на время сна системы встаёт на паузу, после пробуждения ждёт сеть и проверяет ядро; пока сети нет или она устаивается, неудачи не считает.
 * Всё, что ему нужно от [Engine], передаётся явно: журнал, настройка автосмены, выбор запасного, переподключение, «ядро живо?», состояние и сообщение.
 * Именно его в шаге 22 заменит общая логика смены с телефона.
 */
class DesktopMonitor(
    private val scope: CoroutineScope,
    private val storage: () -> Storage,
    private val autoFailover: () -> Boolean,
    private val bestLink: (Set<String>) -> Pair<String, String>?,
    private val connectInternal: (String, String) -> String,
    private val coreAlive: () -> Boolean,
    private val connection: MutableStateFlow<Connection?>,
    private val message: MutableStateFlow<String>,
) {
    private var monitor: Job? = null
    /** Система спит (между «засыпаю» и «проснулась»): монитор на паузе. */
    @Volatile private var sleeping = false
    /** Только что проснулись: монитор должен подождать сеть и проверить ядро. */
    @Volatile private var wakePending = false
    @Volatile private var wakeAt = 0L

    /** Остановить цикл (при отключении и перед новым подключением). */
    fun stop() {
        monitor?.cancel()
        monitor = null
    }

    fun onSleep() {
        sleeping = true
        storage().log("SLEEP: система засыпает")
    }

    fun onWake(sleptMs: Long) {
        val now = System.currentTimeMillis()
        wakeAt = now
        storage().log(SleepParse.wakeLine(sleptMs))
        NetState.shake(now) // после сна сеть и соединения устаиваются: неудачи не считаем
        LinuxNet.invalidate()
        wakePending = true
        sleeping = false
    }

    fun start(healthPort: Int, auth: SocksAuth, link: String) {
        monitor?.cancel()
        monitor = scope.launch(Dispatchers.Default) {
            var bad = 0
            val tried = HashSet<String>().apply { add(link) }
            delay(3_000)
            while (isActive) {
                if (sleeping) { delay(1_000); continue } // система спит: не опрашиваем и неудачи не считаем
                if (wakePending) {
                    wakePending = false
                    bad = 0
                    LinuxSleep.awaitNetworkAfterWake(wakeAt)
                    val c = connection.value
                    if (!coreAlive() && c != null) {
                        // ядро не пережило сон: тот же сервер, без смены
                        storage().log("SLEEP: ядро после сна не работает — подключаюсь заново к тому же серверу [${c.name}]")
                        message.value = "После сна: " + connectInternalFromMonitor(c.link, c.name)
                        return@launch
                    }
                }
                if (LinuxNet.isOffline()) {
                    // сети нет совсем: виноват не сервер, менять его не нужно
                    message.value = "Нет сети — сервер не меняю"
                    connection.value = connection.value?.copy(healthy = false)
                    bad = 0
                    monitorDelay(20_000)
                    continue
                }
                val ok = try {
                    LocalSocks.get(healthPort, auth, Baseline.PRIMARY, connectTimeoutMs = 6_000, readTimeoutMs = 6_000).use { it.code == 200 || it.code == 204 }
                } catch (_: Exception) {
                    false
                }
                if (sleeping || wakePending) { bad = 0; continue } // заснули или проснулись во время проверки: результат не считаем
                connection.value = connection.value?.copy(healthy = ok)
                // сразу после смены сети неудачи не считаем (как на телефоне): виновата сеть, а не сервер
                bad = if (ok) 0 else if (NetState.isSettling(System.currentTimeMillis())) bad else bad + 1
                if (!ok && !coreAlive()) bad = 3
                if (bad >= 3 && autoFailover()) {
                    val st = storage()
                    st.log("DESK: сервер не отвечает, ищу другой")
                    val next = bestLink(tried)
                    if (next == null) {
                        message.value = "Сервер перестал отвечать, запасного нет. Нажмите «Собрать и проверить»."
                        bad = 0
                    } else {
                        tried += next.first
                        val m = connectInternalFromMonitor(next.first, next.second)
                        message.value = "Переключился на «${next.second}». $m"
                        return@launch
                    }
                }
                monitorDelay(20_000)
            }
        }
    }

    /** Пауза между проверками, которую прерывают сон и пробуждение (ждём шагами по полсекунды). */
    private suspend fun monitorDelay(ms: Long) {
        var left = ms
        while (left > 0 && !sleeping && !wakePending) { delay(500); left -= 500 }
    }

    /** Переключение изнутри монитора: старый монитор завершается сам (return@launch), новый запускается в connectInternal. */
    private fun connectInternalFromMonitor(link: String, name: String): String = connectInternal(link, name)
}
