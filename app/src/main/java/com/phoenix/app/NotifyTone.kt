package com.phoenix.app

/**
 * Уточнение состояния, которое раньше приходилось угадывать по тексту заметки (а текст переводится на язык
 * интерфейса, и угадывание ломалось): служба отдаёт его явно. NONE — обычное состояние, смысл несёт фаза.
 */
enum class VpnSub {
    NONE,
    /** Идёт поиск другого сервера (защита держится, туннель не рвётся или меняется). */
    SEARCHING,
    /** У телефона нет сети или у сети нет интернета: сервер ни при чём, подключусь, когда сеть появится. */
    NO_NETWORK,
    /** Связи нет именно через сервер: он не отвечает. */
    BROKEN,
    /** Защита от утечек держит интернет закрытым, пока не найден рабочий сервер. */
    BLOCKED,
}

/** Цвет уведомления службы по состоянию: зелёный — работает, жёлтый — подключение или поиск сервера, серый — нет сети, красный — сервер не отвечает или интернет перекрыт. */
enum class NotifyTone(val argb: Int, val mark: String) {
    GREEN(0xFF2E7D32.toInt(), "🟢"),
    YELLOW(0xFF9A5B00.toInt(), "🟡"),
    GREY(0xFF546E7A.toInt(), "⚪"),
    RED(0xFFC62828.toInt(), "🔴");

    companion object {
        /**
         * Нужно ли перерисовать уведомление: сменился цвет или текст. Раньше смотрели только на цвет, и после нажатия
         * кнопки строка «разбираюсь, что не работает…» появлялась лишь через ~10 секунд, когда цвет менялся.
         */
        fun needsRefresh(tone: NotifyTone, lastTone: NotifyTone?, text: String, lastText: String): Boolean =
            tone != lastTone || (text.isNotBlank() && text != lastText)

        /** Решает только фаза и уточнение: текст заметки не читается (он переводится на язык интерфейса). */
        fun of(phase: VpnPhase, sub: VpnSub = VpnSub.NONE): NotifyTone = when {
            sub == VpnSub.BROKEN || sub == VpnSub.BLOCKED -> RED
            sub == VpnSub.NO_NETWORK -> GREY
            sub == VpnSub.SEARCHING -> YELLOW
            phase == VpnPhase.CONNECTING -> YELLOW
            phase == VpnPhase.CONNECTED -> GREEN
            phase == VpnPhase.ERROR -> RED
            else -> YELLOW
        }

        fun of(status: VpnStatus): NotifyTone = of(status.phase, status.sub)

        /** Заголовок состояния (русский ключ для tr): один и тот же в уведомлении, плитке и виджете. */
        fun headline(phase: VpnPhase, sub: VpnSub = VpnSub.NONE): String = when {
            sub == VpnSub.BLOCKED -> "Интернет перекрыт"
            sub == VpnSub.BROKEN -> "Сервер не отвечает"
            sub == VpnSub.NO_NETWORK -> "Нет сети"
            sub == VpnSub.SEARCHING || phase == VpnPhase.CONNECTING -> "Ищу сервер"
            phase == VpnPhase.CONNECTED -> "Работает"
            phase == VpnPhase.ERROR -> "Сервер не отвечает"
            else -> "Ищу сервер"
        }
    }
}
