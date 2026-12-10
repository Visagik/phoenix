package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Таблица состояний уведомления (шаг 37, Б1): цвет и заголовок решают только фаза и VpnSub, текст заметки не читается. */
class NotifyToneSubTest {
    @Test fun connectedWorkingIsGreen() {
        assertEquals(NotifyTone.GREEN, NotifyTone.of(VpnPhase.CONNECTED, VpnSub.NONE))
        assertEquals("Работает", NotifyTone.headline(VpnPhase.CONNECTED, VpnSub.NONE))
    }

    @Test fun connectingIsYellow() {
        assertEquals(NotifyTone.YELLOW, NotifyTone.of(VpnPhase.CONNECTING, VpnSub.NONE))
        assertEquals("Ищу сервер", NotifyTone.headline(VpnPhase.CONNECTING, VpnSub.NONE))
    }

    @Test fun searchingAndSwitchingIsYellow() {
        assertEquals(NotifyTone.YELLOW, NotifyTone.of(VpnPhase.CONNECTED, VpnSub.SEARCHING))
        assertEquals(NotifyTone.YELLOW, NotifyTone.of(VpnPhase.CONNECTING, VpnSub.SEARCHING))
        assertEquals("Ищу сервер", NotifyTone.headline(VpnPhase.CONNECTED, VpnSub.SEARCHING))
    }

    @Test fun noNetworkIsGreyNotGreen() {
        // «умная смена: нет сети» раньше показывалась зелёной
        assertEquals(NotifyTone.GREY, NotifyTone.of(VpnPhase.CONNECTED, VpnSub.NO_NETWORK))
        assertTrue(NotifyTone.GREEN != NotifyTone.of(VpnPhase.CONNECTED, VpnSub.NO_NETWORK))
        assertEquals("Нет сети", NotifyTone.headline(VpnPhase.CONNECTED, VpnSub.NO_NETWORK))
    }

    @Test fun serverSilentIsRed() {
        assertEquals(NotifyTone.RED, NotifyTone.of(VpnPhase.CONNECTED, VpnSub.BROKEN))
        assertEquals("Сервер не отвечает", NotifyTone.headline(VpnPhase.CONNECTED, VpnSub.BROKEN))
    }

    @Test fun internetBlockedIsRed() {
        assertEquals(NotifyTone.RED, NotifyTone.of(VpnPhase.CONNECTED, VpnSub.BLOCKED))
        assertEquals("Интернет перекрыт", NotifyTone.headline(VpnPhase.CONNECTED, VpnSub.BLOCKED))
    }

    @Test fun errorPhaseIsRedAndIdleIsYellow() {
        assertEquals(NotifyTone.RED, NotifyTone.of(VpnPhase.ERROR))
        assertEquals(NotifyTone.YELLOW, NotifyTone.of(VpnPhase.IDLE))
    }

    @Test fun colourDoesNotDependOnNoteText() {
        // один и тот же sub с русским и английским текстом (и с «обманными» словами) даёт один цвет и один заголовок
        val texts = listOf("нет связи через этот сервер", "no connection through this server", "ищу сервер", "всё хорошо", "заблокирован", "")
        for (sub in VpnSub.entries) for (phase in listOf(VpnPhase.CONNECTED, VpnPhase.CONNECTING)) {
            val colours = texts.map { NotifyTone.of(VpnStatus(phase, "s", note = it, sub = sub)) }.toSet()
            assertEquals("$phase/$sub", 1, colours.size)
            assertEquals(NotifyTone.of(phase, sub), colours.single())
        }
    }

    @Test fun everyToneHasItsOwnColour() {
        assertEquals(NotifyTone.entries.size, NotifyTone.entries.map { it.argb }.toSet().size)
    }
}
