package com.phoenix.app

/** Карточка «Цели» первого запуска (шаг 38, п. 4): готовые галочки поверх существующих целей, новых сервисов нет. */
object OnboardTargets {
    /** [apps] — пары (пакет, название); адрес проверки берётся из [KnownApps] так же, как при добавлении цели вручную. */
    data class Choice(val id: String, val title: String, val apps: List<Pair<String, String>>)

    val ALL = listOf(
        Choice("telegram", "Telegram", listOf("org.telegram.messenger" to "Telegram")),
        Choice("youtube", "YouTube", listOf("com.google.android.youtube" to "YouTube")),
        Choice("ai", "ChatGPT / Claude", listOf("com.openai.chatgpt" to "ChatGPT", "com.anthropic.claude" to "Claude")),
        Choice("discord", "Discord", listOf("com.discord" to "Discord")),
    )

    /** В Lite цели отключены (задачи целей сняты, переключение по приложению не работает): галочек нет, только пояснение. */
    fun visible(lite: Boolean): List<Choice> = if (lite) emptyList() else ALL
}

/** Итог первого запуска (шаг 38, п. 5) и метрика «от первой карточки до первого подключения». */
object OnboardResult {
    /** «Найдено 12 живых серверов» с правильным склонением. */
    fun headline(alive: Int): String {
        val n = alive.coerceAtLeast(0)
        val word = when {
            n % 100 in 11..14 -> "живых серверов"
            n % 10 == 1 -> "живой сервер"
            n % 10 in 2..4 -> "живых сервера"
            else -> "живых серверов"
        }
        return "Найдено $n $word"
    }

    /** «Telegram: 7, YouTube: 3»; пусто, если целей нет. */
    fun perTarget(counts: List<Pair<String, Int>>): String = counts.joinToString(", ") { "${it.first}: ${it.second}" }

    /** Ход сбора на карточке «Первые серверы»: «скачано N источников · проверено M · живых K». */
    fun progress(downloaded: Int, checked: Int, alive: Int): String = "скачано $downloaded источников · проверено $checked · живых $alive"

    /** Строка журнала: секунды от первой карточки до первого подключения. */
    fun line(startedAt: Long, connectedAt: Long): String? =
        if (startedAt <= 0L || connectedAt < startedAt) null else "ONBOARD: от первой карточки до первого подключения ${(connectedAt - startedAt + 500) / 1000} с"

    /** Итоговая карточка нужна тем, кто проходит весь первый запуск (есть приветствие или карточка серверов), а не тем, кому добавили одну новую карточку. */
    fun showFinal(steps: List<Onboarding.Step>): Boolean = steps.any { it == Onboarding.Step.WELCOME || it == Onboarding.Step.SERVERS }

    /** Что показывает итоговая карточка. */
    enum class FinalState { SEARCHING, READY, FAILED }

    fun finalState(alive: Int, checking: Boolean, collectFailed: Boolean): FinalState = when {
        alive > 0 -> FinalState.READY
        checking -> FinalState.SEARCHING
        collectFailed -> FinalState.FAILED
        else -> FinalState.SEARCHING
    }
}

/** Ход сбора на карточке SERVERS: кнопка «Собрать» не нужна, пока сбор идёт сам; «Повторить» — только после неудачи. */
object OnboardCollect {
    enum class Card { PROGRESS, RETRY, DONE }

    fun card(running: Boolean, failedReason: String, alive: Int, hasServers: Boolean): Card = when {
        running -> Card.PROGRESS
        failedReason.isNotBlank() && !hasServers -> Card.RETRY
        hasServers || alive > 0 -> Card.DONE
        else -> Card.PROGRESS
    }

    /** Короткая причина неудачи для человека. */
    fun reason(summary: String): String = when {
        summary.contains("Нет сети", ignoreCase = true) || summary.contains("нет сети") -> "нет сети"
        summary.contains("список источников недоступен") -> "список источников не открылся"
        summary.isBlank() -> ""
        else -> summary.take(80)
    }
}
