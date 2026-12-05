package com.phoenix.desktop

/** Команды, которые второй запуск (или `--quit`) передаёт работающему экземпляру. */
enum class IpcCommand(val wire: String) {
    SHOW("show"), QUIT("quit"), COLLECT("collect");

    companion object {
        /** Строка с канала → команда; лишние пробелы и регистр не важны, неизвестное — null. */
        fun parse(line: String?): IpcCommand? = line?.trim()?.lowercase()?.let { w -> entries.firstOrNull { it.wire == w } }
    }
}

/** Что запросили из командной строки. */
enum class StartMode { WINDOW, COLLECT, QUIT }

/** Что делать этому процессу. */
enum class StartAction {
    /** Мы первые: работаем (окно или сбор без окна). */
    RUN,
    /** Команда передана работающему экземпляру, он ответил: выходим с кодом 0. */
    FORWARDED,
    /** Работающий экземпляр есть, передавать нечего (`--minimized`): выходим с кодом 0. */
    ALREADY_RUNNING,
    /** `--quit`, но экземпляра нет: сообщить и выйти с кодом 0. */
    NOT_RUNNING,
    /** Замок занят, а экземпляр не ответил за отведённое время: сказать в stderr, ничего не ломать, выйти с кодом 1. */
    NO_ANSWER;

    val exitCode: Int get() = if (this == NO_ANSWER) 1 else 0
}

/** Разбор запуска и решение «что делать». Чистая логика: замок и сокет — в [SingleInstance]. */
object IpcPlan {
    fun modeOf(args: Array<String>): StartMode = when {
        "--quit" in args -> StartMode.QUIT
        "--collect" in args -> StartMode.COLLECT
        else -> StartMode.WINDOW
    }

    /** Что отправить работающему экземпляру; null — ничего (второй запуск с `--minimized`, например из автозапуска). */
    fun commandFor(args: Array<String>): IpcCommand? = when (modeOf(args)) {
        StartMode.QUIT -> IpcCommand.QUIT
        StartMode.COLLECT -> IpcCommand.COLLECT
        StartMode.WINDOW -> if ("--minimized" in args) null else IpcCommand.SHOW
    }

    /**
     * [otherHoldsLock] — замок занят другим процессом; [command] — что отправлять (null — ничего); [answered] — экземпляр ответил на отправленное
     * (для `command == null` не используется).
     */
    fun decide(mode: StartMode, otherHoldsLock: Boolean, command: IpcCommand?, answered: Boolean): StartAction = when {
        !otherHoldsLock -> if (mode == StartMode.QUIT) StartAction.NOT_RUNNING else StartAction.RUN
        command == null -> StartAction.ALREADY_RUNNING
        answered -> StartAction.FORWARDED
        else -> StartAction.NO_ANSWER
    }

    fun message(action: StartAction, mode: StartMode): String? = when (action) {
        StartAction.RUN -> null
        StartAction.FORWARDED -> when (mode) {
            StartMode.WINDOW -> "Phoenix уже запущен: показываю его окно."
            StartMode.COLLECT -> "Phoenix уже запущен: сбор передан ему (итог — в его журнале)."
            StartMode.QUIT -> "Phoenix получил команду выйти."
        }
        StartAction.ALREADY_RUNNING -> "Phoenix уже запущен."
        StartAction.NOT_RUNNING -> "Phoenix не запущен."
        StartAction.NO_ANSWER -> "Phoenix уже запущен, но не отвечает (замок занят, сокет молчит 2 секунды). Ничего не изменено; если он завис — завершите процесс командой kill."
    }
}

/**
 * Что делает работающий экземпляр на каждую команду. Строка в журнал — на каждую; вернувшаяся строка — ответ второму запуску
 * (`ok` или `busy`). Сами действия передаются снаружи, поэтому класс проверяется без окна.
 */
class IpcHandler(
    private val log: (String) -> Unit,
    private val onShow: () -> Unit,
    private val onQuit: () -> Unit,
    private val onCollect: () -> Boolean,
) {
    fun handle(cmd: IpcCommand): String = when (cmd) {
        IpcCommand.SHOW -> { log("IPC: второй запуск попросил показать окно"); onShow(); "ok" }
        IpcCommand.QUIT -> { log("IPC: получена команда выйти"); onQuit(); "ok" }
        IpcCommand.COLLECT -> {
            if (onCollect()) { log("IPC: получена команда собрать — сбор запущен"); "ok" } else { log("IPC: получена команда собрать — уже выполняется другая задача"); "busy" }
        }
    }
}
