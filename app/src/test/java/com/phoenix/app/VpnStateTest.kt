package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnStateTest {
    @Test fun setChangesStatus() {
        val before = VpnState.status.value
        try {
            val s = VpnStatus(phase = VpnPhase.CONNECTED, title = "сервер", note = "переключился", sub = VpnSub.NONE)
            VpnState.set(s)
            assertEquals(s, VpnState.status.value)
            assertEquals(VpnPhase.CONNECTED, VpnState.status.value.phase)
        } finally {
            VpnState.set(before)
        }
    }

    @Test fun noLinkNoteRecognisesRussianTexts() {
        assertTrue(isNoLinkNote("нет связи через этот сервер"))
        assertTrue(isNoLinkNote("нет связи: у телефона нет сети"))
        assertTrue(isNoLinkNote("нет связи: у сети нет интернета"))
        assertTrue(isNoLinkNote("нет связи, запасных конфигов нет"))
        assertTrue(isNoLinkNote("нет связи — повторю позже"))
    }

    @Test fun noLinkNoteIgnoresOtherNotes() {
        assertFalse(isNoLinkNote("подключено"))
        assertFalse(isNoLinkNote(""))
        assertFalse(isNoLinkNote("ищу запасной сервер"))
    }
}
