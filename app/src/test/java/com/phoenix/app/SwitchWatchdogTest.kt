package com.phoenix.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchWatchdogTest {
    private val budget = FailoverBudget.WIFI_MS

    @Test fun silentWhileSwitchIsWithinBudgetAndGrace() {
        assertFalse(SwitchWatchdog.due(1_000L, 1_000L, budget))
        assertFalse(SwitchWatchdog.due(1_000L, 1_000L + budget, budget))
        assertFalse(SwitchWatchdog.due(1_000L, 1_000L + budget + SwitchWatchdog.GRACE_MS, budget))
    }

    @Test fun duePastBudgetPlusMinute() {
        assertTrue(SwitchWatchdog.due(1_000L, 1_000L + budget + SwitchWatchdog.GRACE_MS + 1, budget))
    }

    /** Журнал 29.11: смена начата в 19:30:49, в 19:38 — восемь минут. */
    @Test fun eightMinuteSwitchIsDue() {
        assertTrue(SwitchWatchdog.due(0L, 8 * 60_000L, budget))
        assertTrue(SwitchWatchdog.due(0L, 8 * 60_000L, FailoverBudget.FORCED_MS))
    }

    @Test fun clockGoingBackIsNotDue() {
        assertFalse(SwitchWatchdog.due(10_000L, 5_000L, budget))
    }
}
