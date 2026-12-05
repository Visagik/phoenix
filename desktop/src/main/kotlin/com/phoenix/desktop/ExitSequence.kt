package com.phoenix.desktop

/**
 * Шаги выхода по порядку, один раз за жизнь процесса. Вторая попытка (трей, кнопка, команда `quit`, хук SIGTERM) ничего не повторяет:
 * она ждёт, пока первая закончит, и возвращает false — чтобы JVM не оборвала выход на полпути. Сбой шага не мешает следующим.
 */
class ExitSequence(private val steps: List<Pair<String, () -> Unit>>, private val log: (String) -> Unit = {}) {
    private var started = false

    /** true — этот вызов выполнил шаги; false — выход уже был (или идёт в другом потоке и теперь закончен). */
    @Synchronized
    fun run(): Boolean {
        if (started) return false
        started = true
        for ((name, step) in steps) {
            try {
                step()
            } catch (e: Throwable) {
                log("EXIT: шаг «$name» не удался: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        return true
    }
}

/** Что делать, когда окно закрывают крестиком. */
enum class CloseAction(val wire: String, val title: String) {
    ASK("ask", "Спросить"), TRAY("tray", "Сворачивать в трей"), QUIT("quit", "Выходить");

    companion object {
        fun parse(s: String?): CloseAction = entries.firstOrNull { it.wire == s?.trim()?.lowercase() } ?: ASK
    }
}

/** Решение при закрытии окна. */
enum class CloseDecision { ASK_USER, HIDE, QUIT }

object CloseRules {
    /** Без трея прятать окно нельзя (программа «исчезнет»): выход. Значок трея AWT может не показываться на KDE, поэтому по умолчанию спрашиваем. */
    fun decide(action: CloseAction, trayOk: Boolean): CloseDecision = when {
        !trayOk -> CloseDecision.QUIT
        action == CloseAction.ASK -> CloseDecision.ASK_USER
        action == CloseAction.TRAY -> CloseDecision.HIDE
        else -> CloseDecision.QUIT
    }
}
