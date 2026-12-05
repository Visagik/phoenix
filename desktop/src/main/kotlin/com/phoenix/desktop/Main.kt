package com.phoenix.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/** Значок приложения: оранжевый круг с буквой P (рисуется в коде, отдельных файлов не нужно). */
private fun makeIcon(): BitmapPainter {
    val img = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = java.awt.Color(0xFF, 0x8A, 0x3D)
    g.fillOval(2, 2, 60, 60)
    g.color = java.awt.Color(0x33, 0x12, 0x00)
    g.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 40)
    val fm = g.fontMetrics
    g.drawString("P", (64 - fm.stringWidth("P")) / 2, (64 - fm.height) / 2 + fm.ascent)
    g.dispose()
    return BitmapPainter(img.toComposeImageBitmap())
}

/** Передать команду уже работающему экземпляру (или сообщить, что его нет) и выйти. */
private fun forwardAndExit(mode: StartMode, cmd: IpcCommand?): Nothing {
    val running = SingleInstance.isRunning()
    val answered = running && cmd != null && SingleInstance.send(cmd) is SendResult.Answered
    val action = IpcPlan.decide(mode, running, cmd, answered)
    IpcPlan.message(action, mode)?.let { if (action == StartAction.NO_ANSWER) System.err.println(it) else println(it) }
    exitProcess(action.exitCode)
}

fun main(args: Array<String>) {
    val mode = IpcPlan.modeOf(args)
    val cmd = IpcPlan.commandFor(args)
    // phoenix --quit: попросить работающий экземпляр выйти (его нет — сказать и выйти с кодом 0)
    if (mode == StartMode.QUIT) forwardAndExit(mode, cmd)
    // phoenix --collect: без окна собрать и проверить, вывести итог и выйти (для systemd-таймера или cron).
    // Окно уже запущено — второй сбор параллельно не начинаем: команда `collect` уходит ему.
    if (mode == StartMode.COLLECT) {
        if (SingleInstance.isRunning()) forwardAndExit(mode, cmd)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = Engine(scope)
        engine.init()
        runBlocking { engine.refreshAll().join() }
        println(engine.message.value)
        engine.quit()
        exitProcess(0)
    }
    // Окно: один экземпляр. Замок занят — показать окно первого и выйти.
    val handlerRef = AtomicReference<IpcHandler?>(null)
    val instance = SingleInstance.acquire { c -> handlerRef.get()?.handle(c) ?: "ok" } ?: forwardAndExit(mode, cmd)
    val minimized = "--minimized" in args
    application {
        val scope = rememberCoroutineScope()
        val engine = remember {
            Engine(scope).also {
                it.releaseInstance = { instance.release() }
                it.init()
                it.recoverProxy()
                instance.ipcError?.let { e -> it.storage().log("IPC: $e — второй запуск не сможет показать это окно") }
                it.startScheduler()
                it.startNetWatch()
                it.startSleepWatch()
                it.activeSourceFactory = { DbusActive() }
                it.startForegroundWatch()
                // если процесс завершат снаружи (logout, SIGTERM), выход всё равно пройдёт по порядку; повторно ничего не выполняется
                Runtime.getRuntime().addShutdownHook(Thread { it.quit() })
            }
        }
        val trayOk = isTraySupported
        var visible by remember { mutableStateOf(!(minimized || engine.settings.startMinimized) || !trayOk) }
        var showTick by remember { mutableStateOf(0) }
        var closeDialog by remember { mutableStateOf(false) }
        val icon = remember { makeIcon() }
        val state = rememberWindowState(width = 1100.dp, height = 740.dp)

        val quitApp: () -> Unit = {
            scope.launch {
                withContext(Dispatchers.IO) { engine.quit() }
                exitApplication()
            }
        }
        engine.onQuitRequest = quitApp
        LaunchedEffect(Unit) {
            handlerRef.set(
                IpcHandler(
                    log = { line -> engine.storage().log(line) },
                    onShow = { visible = true; state.isMinimized = false; showTick++ },
                    onQuit = quitApp,
                    onCollect = { engine.collectFromIpc() },
                ),
            )
        }

        if (trayOk) {
            Tray(
                icon = icon,
                tooltip = "Phoenix",
                onAction = { visible = true },
                menu = {
                    Item("Открыть окно", onClick = { visible = true })
                    Item("Подключить лучший сервер", onClick = { engine.connectBest() })
                    Item("Отключить", onClick = { engine.disconnect() })
                    Item("Собрать и проверить", onClick = { engine.refreshAll() })
                    Separator()
                    Item("Выход", onClick = { engine.requestQuit() })
                },
            )
        }
        Window(
            onCloseRequest = {
                when (CloseRules.decide(engine.settings.closeAction, trayOk)) {
                    CloseDecision.ASK_USER -> closeDialog = true
                    CloseDecision.HIDE -> visible = false
                    CloseDecision.QUIT -> engine.requestQuit()
                }
            },
            state = state,
            visible = visible,
            title = "Phoenix",
            icon = icon,
        ) {
            LaunchedEffect(showTick) {
                if (showTick > 0) {
                    window.toFront()
                    window.requestFocus()
                }
            }
            PhoenixWindow(engine)
            if (closeDialog) {
                CloseChoiceDialog(
                    onTray = { keep ->
                        closeDialog = false
                        if (keep) engine.settings.closeAction = CloseAction.TRAY
                        visible = false
                    },
                    onQuit = { keep ->
                        closeDialog = false
                        if (keep) engine.settings.closeAction = CloseAction.QUIT
                        engine.requestQuit()
                    },
                    onCancel = { closeDialog = false },
                )
            }
        }
    }
    // окно закрыто через exitApplication: выход уже выполнен, остальные потоки не должны держать процесс
    exitProcess(0)
}
