package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Step40BatteryTest {
    @Test fun recheckCapOnlyOnMobileScreenOffNotCharging() {
        assertEquals(50, MobileEconomy.recheckCap(manual = false, mobile = true, screenOn = false, charging = false))
        assertEquals(Int.MAX_VALUE, MobileEconomy.recheckCap(false, true, false, true))  // зарядка
        assertEquals(Int.MAX_VALUE, MobileEconomy.recheckCap(false, false, false, false)) // Wi-Fi
        assertEquals(Int.MAX_VALUE, MobileEconomy.recheckCap(false, true, true, false))  // экран включён
        assertEquals(Int.MAX_VALUE, MobileEconomy.recheckCap(true, true, false, false))  // ручная не меняется
    }

    @Test fun confirmDelayLongerOnlyWhenSaving() {
        assertEquals(20_000L, MobileEconomy.confirmDelayMs(mobile = true, screenOn = false))
        assertEquals(4_000L, MobileEconomy.confirmDelayMs(mobile = true, screenOn = true))
        assertEquals(4_000L, MobileEconomy.confirmDelayMs(mobile = false, screenOn = false))
        assertEquals(4_000L, MobileEconomy.confirmDelayMs(mobile = true, screenOn = false, charging = true))
        assertTrue(MobileEconomy.CONFIRM_SLOW_MS in 15_000L..30_000L)
    }

    @Test fun radioCounterSumsMobileAndWifiSeparately() {
        val c = RadioCounter()
        c.add(RadioCounter.Kind.COLLECT, mobile = true, byteCount = 1_048_576L)
        c.add(RadioCounter.Kind.COLLECT, mobile = true, byteCount = 1_048_576L)
        c.add(RadioCounter.Kind.HEALTH, mobile = false, byteCount = 500L)
        c.add(RadioCounter.Kind.RECHECK, mobile = true, byteCount = 0L, requestCount = 30)
        val s = c.snapshot()
        assertEquals(2_097_152L, s.mobileBytes)
        assertEquals(32L, s.mobileRequests)
        assertEquals(500L, s.wifiBytes)
        assertEquals(1L, s.wifiRequests)
        assertTrue(s.byKind.contains("collect 2/0"))
        assertTrue(s.byKind.contains("recheck 30/0"))
    }

    @Test fun hourlyResetClearsCounters() {
        val c = RadioCounter()
        assertFalse(c.due(1_000L)) // счёт начат
        c.add(RadioCounter.Kind.TARGETS, true, 100L)
        c.addTime(screenOn = false, charging = true, ms = 20 * 60_000L)
        assertFalse(c.due(1_000L + 59 * 60_000L))
        assertTrue(c.due(1_000L + 60 * 60_000L))
        val s = c.takeAndReset(1_000L + 60 * 60_000L)
        assertEquals(100L, s.mobileBytes)
        assertEquals(20L, s.screenOffMin)
        assertEquals(20L, s.chargingMin)
        val after = c.snapshot()
        assertEquals(0L, after.mobileBytes + after.wifiBytes + after.mobileRequests)
        assertEquals(0L, after.screenOffMin)
        assertFalse(c.due(1_000L + 61 * 60_000L))
    }

    @Test fun linesHaveExpectedShape() {
        val c = RadioCounter()
        c.add(RadioCounter.Kind.DETECT, true, 2_097_152L, 3)
        val l = RadioCounter.line(c.snapshot(), 12.34, null)
        assertTrue(l, l.contains("мобильная 3 запр / 2.0 МБ"))
        assertTrue(l.contains("трафик приложения 12.3 МБ"))
        assertEquals("заряд 80 %, не заряжается, температура 31.5 °C", RadioCounter.battLine(80, false, 315))
        assertEquals("заряд 100 %, заряжается", RadioCounter.battLine(100, true, 0))
    }
}
