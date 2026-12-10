package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectGateTest {
    private val t0 = 1_000_000L

    @Test fun runningDetectionBlocksNewOne() {
        assertEquals(DetectGate.Verdict.ALREADY_RUNNING, DetectGate.decide(true, t0, 0L, "", "wifi:A"))
    }

    @Test fun afterWarningWaitsTwoMinutesInSameNetwork() {
        assertEquals(DetectGate.Verdict.WARNED, DetectGate.decide(false, t0 + 60_000, t0, "wifi:A", "wifi:A"))
        assertEquals(DetectGate.Verdict.GO, DetectGate.decide(false, t0 + DetectGate.QUIET_MS, t0, "wifi:A", "wifi:A"))
    }

    @Test fun networkChangeLiftsThePause() {
        assertEquals(DetectGate.Verdict.GO, DetectGate.decide(false, t0 + 10_000, t0, "wifi:A", "mobile:B"))
    }

    @Test fun noWarningMeansGo() {
        assertEquals(DetectGate.Verdict.GO, DetectGate.decide(false, t0, 0L, "", "wifi:A"))
    }

    @Test fun newWarningExtendsThePause() {
        val second = t0 + 100_000
        assertTrue(DetectGate.warned(second + 100_000, second, "wifi:A", "wifi:A"))
        assertFalse(DetectGate.warned(t0 + 3 * 60_000, t0, "wifi:A", "wifi:A"))
    }

    @Test fun failureAfterWarningKeepsIntervalGrowth() {
        assertFalse(DetectGate.resetsPace(t0 + 30_000, t0, "wifi:A", "wifi:A"))
        assertTrue(DetectGate.resetsPace(t0 + 30_000, 0L, "", "wifi:A"))
        assertTrue(DetectGate.resetsPace(t0 + 30_000, t0, "wifi:A", "mobile:B"))
    }
}
