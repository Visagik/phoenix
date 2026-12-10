package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryNoticeTest {
    private val day = BatteryNotice.PERIOD_MS

    @Test fun lostOnlyWhenWasThenGone() {
        assertTrue(BatteryNotice.lost(1, 0))
        assertFalse(BatteryNotice.lost(0, 0))
        assertFalse(BatteryNotice.lost(-1, 0))
        assertFalse(BatteryNotice.lost(1, -1))
        assertFalse(BatteryNotice.lost(0, 1))
    }

    @Test fun neverGivenMeansNoWarning() {
        assertFalse(BatteryNotice.showOnMain(everHad = false, ignoringNow = 0))
        assertFalse(BatteryNotice.shouldNotify(false, 0, 0L, 1_000L))
    }

    @Test fun givenThenLostShowsLineAndNotifiesOncePerDay() {
        assertTrue(BatteryNotice.showOnMain(true, 0))
        assertTrue(BatteryNotice.shouldNotify(true, 0, 0L, 5_000_000L))
        assertFalse(BatteryNotice.shouldNotify(true, 0, 5_000_000L, 5_000_000L + day - 1))
        assertTrue(BatteryNotice.shouldNotify(true, 0, 5_000_000L, 5_000_000L + day))
    }

    @Test fun exemptionActiveOrUnknownShowsNothing() {
        assertFalse(BatteryNotice.showOnMain(true, 1))
        assertFalse(BatteryNotice.showOnMain(true, -1))
        assertFalse(BatteryNotice.shouldNotify(true, 1, 0L, 1_000L))
    }

    @Test fun everHadIsSticky() {
        assertTrue(BatteryNotice.everHad(false, 1))
        assertTrue(BatteryNotice.everHad(true, 0))
        assertEquals(false, BatteryNotice.everHad(false, 0))
    }
}
