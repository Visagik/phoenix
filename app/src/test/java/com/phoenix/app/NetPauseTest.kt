package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetPauseTest {
    private val GO = NetGate.Verdict.GO
    private val NONE = NetGate.Verdict.NO_NETWORK

    @Test fun noNetworkStopsEverything() {
        // автоматическая проверка и ручное действие, экран включён и выключен: без сети всегда «нет сети»
        for (screen in listOf(true, false)) for (manual in listOf(true, false)) for (needs in listOf(true, false))
            assertEquals(NONE, NetGate.decide(true, screen, manual, needs))
    }

    @Test fun networkPresentAllowsChecks() {
        assertEquals(GO, NetGate.decide(false, true, false, false))
        assertEquals(GO, NetGate.decide(false, true, false, true))
        assertEquals(GO, NetGate.decide(false, false, true, true)) // ручное действие экран не ждёт
        assertEquals(GO, NetGate.decide(false, false, false, false)) // проверка связи идёт и с выключенным экраном
    }

    @Test fun screenOffBlocksOnlyScreenBoundAutomatic() {
        assertEquals(NetGate.Verdict.SCREEN_OFF, NetGate.decide(false, false, false, true))
    }

    @Test fun pauseLogsOnceOnEnterAndOnceOnLeave() {
        val p = NetPause()
        assertFalse(p.active)
        assertTrue(p.enter(1_000L))
        assertFalse(p.enter(5_000L)) // повторы не пишутся
        assertTrue(p.active)
        assertEquals(10L, p.leave(1_000L + 10 * 60_000L))
        assertNull(p.leave(2_000_000L)) // второй выход молчит
        assertFalse(p.active)
    }

    @Test fun shortPauseShowsAtLeastOneMinute() {
        val p = NetPause(); p.enter(100L)
        assertEquals(1L, p.leave(20_100L))
    }

    @Test fun pauseCanBeEnteredAgain() {
        val p = NetPause(); p.enter(100L); p.leave(200L)
        assertTrue(p.enter(300L))
    }

    @Test fun healthLoopSleepsLongOnPause() {
        assertEquals(HealthPace.NO_NETWORK_MS, HealthPace.nextDelay(true, 3, 0, noNetwork = true))
        assertEquals(30_000L, HealthPace.nextDelay(true, 0, 0)) // ритм без паузы не тронут
        assertEquals(120_000L, HealthPace.nextDelay(false, 0, 0))
    }

    // --- интервал определения режима (А3) ---

    @Test fun intervalGrowsFiveTenTwenty() {
        val s = DetectPace.State()
        assertEquals(DetectPace.BASE_MS, s.current())
        assertEquals(DetectPace.BASE_MS, s.record("wifi#a", "BLACK")) // первый замер
        assertEquals(DetectPace.MID_MS, s.record("wifi#a", "BLACK")) // два подряд одинаковых
        assertEquals(DetectPace.MAX_MS, s.record("wifi#a", "BLACK"))
        assertEquals(DetectPace.MAX_MS, s.record("wifi#a", "BLACK")) // потолок 20 минут
        assertEquals(20 * 60_000L, s.current())
    }

    @Test fun networkChangeResets() {
        val s = DetectPace.State()
        repeat(3) { s.record("wifi#a", "BLACK") }
        assertEquals(DetectPace.BASE_MS, s.record("mobile:мтс", "BLACK"))
    }

    @Test fun modeChangeResets() {
        val s = DetectPace.State()
        repeat(3) { s.record("wifi#a", "BLACK") }
        assertEquals(DetectPace.BASE_MS, s.record("wifi#a", "WHITE"))
    }

    @Test fun explicitResetOnFailureOrManualAction() {
        val s = DetectPace.State()
        repeat(3) { s.record("wifi#a", "BLACK") }
        s.reset()
        assertEquals(DetectPace.BASE_MS, s.current())
        assertEquals(DetectPace.BASE_MS, s.record("wifi#a", "BLACK"))
    }

    @Test fun peekDoesNotChangeState() {
        val s = DetectPace.State()
        s.record("w", "BLACK")
        assertEquals(DetectPace.MID_MS, s.peek("w", "BLACK"))
        assertEquals(DetectPace.MID_MS, s.peek("w", "BLACK"))
        assertEquals(DetectPace.BASE_MS, s.current())
    }
}
