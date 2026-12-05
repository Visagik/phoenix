package com.phoenix.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Сон и пробуждение системы через logind. Слушает `gdbus monitor --system --dest org.freedesktop.login1 --object-path /org/freedesktop/login1`
 * (без root; `gdbus` из glib2), строки разбирает [SleepParse]. Запасной `busctl monitor` не используется: на системной шине без root он не проверен.
 * Сну не мешает (никаких inhibit).
 */
object LinuxSleep {
    const val RESTART_MS = 5_000L
    @Volatile internal var restartMs = RESTART_MS // в тестах короче
    private const val FAST_FAIL_MS = 3_000L
    private const val MAX_FAST_FAILS = 3

    /** Запуск слушателя; подменяется в тестах. */
    @Volatile internal var starter: () -> Process? = {
        try {
            ProcessBuilder("gdbus", "monitor", "--system", "--dest", "org.freedesktop.login1", "--object-path", "/org/freedesktop/login1")
                .redirectErrorStream(true).also { it.environment()["LC_ALL"] = "C" }.start()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Слушатель: [onSleep] перед сном, [onWake] после пробуждения (с длительностью сна в мс, -1 если неизвестна). Нет `gdbus` — одна строка в [log], null.
     * Процесс умер — перезапуск через [RESTART_MS], не чаще; если он три раза подряд падает сразу (нет системной шины и т. п.) — одна строка в [log] и слежение выключается.
     */
    fun watch(scope: CoroutineScope, log: (String) -> Unit, onSleep: () -> Unit, onWake: (sleptMs: Long) -> Unit): Job? {
        val first = starter()
        if (first == null) {
            log("SLEEP: gdbus не найден — за сном системы не слежу")
            return null
        }
        return scope.launch(Dispatchers.IO) {
            val tracker = SleepTracker()
            var p: Process? = first
            var fast = 0
            while (isActive) {
                val proc = p ?: starter() ?: break
                p = null
                val started = System.currentTimeMillis()
                val hook = Thread { proc.destroy() }
                try { Runtime.getRuntime().addShutdownHook(hook) } catch (_: Exception) { }
                coroutineContext[Job]?.invokeOnCompletion { proc.destroyForcibly() }
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            when (val s = tracker.feed(line)) {
                                SleepStep.Slept -> onSleep()
                                is SleepStep.Woke -> onWake(s.sleptMs)
                                null -> {}
                            }
                        }
                    }
                } catch (_: Exception) { }
                proc.destroyForcibly()
                try { Runtime.getRuntime().removeShutdownHook(hook) } catch (_: Exception) { }
                fast = if (System.currentTimeMillis() - started < FAST_FAIL_MS) fast + 1 else 0
                if (fast >= MAX_FAST_FAILS) {
                    log("SLEEP: gdbus monitor сразу завершается (нет системной шины?) — за сном системы не слежу")
                    break
                }
                delay(restartMs)
            }
        }
    }

    /**
     * После пробуждения ждёт, пока появится сеть, и ещё [SleepParse.AFTER_NET_MS] мс — но не дольше [SleepParse.WAKE_LIMIT_MS] с момента пробуждения [wakeAt].
     * Возвращается, когда связь пора проверять.
     */
    suspend fun awaitNetworkAfterWake(wakeAt: Long) {
        while (true) {
            val up = !LinuxNet.isOffline()
            val d = SleepParse.wakeDelayMs(System.currentTimeMillis() - wakeAt, up)
            if (d > 0) delay(d)
            if (up || d == 0L) return
            LinuxNet.invalidate()
        }
    }
}
