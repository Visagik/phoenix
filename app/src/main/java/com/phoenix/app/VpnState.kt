package com.phoenix.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Состояние VPN для интерфейса (шаг 4 этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения).

enum class VpnPhase { IDLE, CONNECTING, CONNECTED, ERROR }

/** Это сообщение «нет связи…»? Тексты переводятся, поэтому сравниваем и с переводом, и с русским началом. */
fun isNoLinkNote(note: String): Boolean =
    note.startsWith("нет связи") || listOf(
        "нет связи через этот сервер",
        "нет связи: у телефона нет сети",
        "нет связи: у сети нет интернета",
        "нет связи, запасных конфигов нет",
        "нет связи — повторю позже",
    ).any { note == tr(it) }

data class VpnStatus(
    val phase: VpnPhase = VpnPhase.IDLE,
    val title: String = "",
    val error: String = "",
    /** Пояснение к состоянию: «ищу запасной сервер», «переключился на сервер Telegram» и т. п. */
    val note: String = "",
    /** Ссылка конфига, через который работает VPN (нужна экрану, чтобы считать запасные). */
    val link: String = "",
    /** Уточнение состояния (поиск сервера, нет сети, нет связи через сервер): см. [VpnSub]. */
    val sub: VpnSub = VpnSub.NONE,
)

/** Состояние VPN для интерфейса. Меняется из сервиса. */
object VpnState {
    internal val _status = MutableStateFlow(VpnStatus())
    val status: StateFlow<VpnStatus> = _status.asStateFlow()

    /** Текущий сервер закреплён вручную (автоперебор его не трогает) — для кнопки «Открепить». */
    val pinned = MutableStateFlow(false)

    fun set(status: VpnStatus) {
        _status.value = status
    }
}
