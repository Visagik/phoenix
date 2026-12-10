package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Step42WhiteTest {
    private data class S(val id: Int, val worked: Boolean = false, val proven: Boolean = false, val ru: Boolean = false, val longQ: Boolean = false, val quarantined: Boolean = false)

    private fun grp(s: S) = WhiteOrder.group(s.worked, s.proven, s.ru, s.longQ)

    @Test fun journalScenarioWorkingServerInQuarantineIsInFirstTen() {
        // 8491 конфигов, закрытых зарубежных почти все; рабочий в карантине с одной неудачей стоит глубоко в исходном порядке
        val all = (1..8491).map { S(it) } .toMutableList()
        all[5000] = S(5001, worked = true, quarantined = true)
        all[7000] = S(7001, proven = true, quarantined = true)
        val ordered = WhiteOrder.order(all, ::grp) { it.quarantined }
        val pos = ordered.indexOfFirst { it.id == 5001 }
        assertTrue("позиция $pos", pos < 10)
        assertTrue(ordered.indexOfFirst { it.id == 7001 } < 10)
    }

    @Test fun groupsGoWorkedThenRussianThenRest() {
        val list = listOf(S(1), S(2, ru = true), S(3, worked = true), S(4, proven = true), S(5, ru = true, worked = true))
        val ordered = WhiteOrder.order(list, ::grp) { it.quarantined }
        assertEquals(listOf(3, 4, 5, 2, 1), ordered.map { it.id })
    }

    @Test fun quarantineLowersInsideGroupButDoesNotExclude() {
        val list = listOf(S(1, worked = true, quarantined = true), S(2, worked = true), S(3, worked = true, quarantined = true))
        assertEquals(listOf(2, 1, 3), WhiteOrder.order(list, ::grp) { it.quarantined }.map { it.id })
    }

    @Test fun longQuarantineGoesToTheRest() {
        assertEquals(WhiteOrder.G_REST, WhiteOrder.group(workedHere = true, provenWhite = true, russian = true, longQuarantine = true))
    }

    @Test fun narrowSearchTakesAtMostThirtyFromGroupOne() {
        val list = (1..100).map { S(it, worked = true) } + (101..200).map { S(it) }
        val n = WhiteOrder.narrow(list, ::grp)
        assertEquals(WhiteOrder.NARROW_MAX, n.size)
        assertTrue(n.all { it.worked })
    }

    @Test fun workedRecentlyNeedsSuccessReliabilityAndFreshness() {
        val now = 100_000_000L
        assertTrue(WhiteOrder.workedRecently(3, 0.8, now - 3_600_000L, now))
        assertFalse(WhiteOrder.workedRecently(0, 0.8, now - 3_600_000L, now))
        assertFalse(WhiteOrder.workedRecently(3, 0.3, now - 3_600_000L, now))
        assertFalse(WhiteOrder.workedRecently(3, 0.8, now - 25 * 3_600_000L, now))
    }

    @Test fun russianHostingsAndZones() {
        assertTrue(WhiteOrder.russianSource("https://hub.mos.ru/rkp/sub-roskompozor/raw/main/wl"))
        assertTrue(WhiteOrder.russianSource("https://gitverse.ru/api/repos/a/b/raw/c.txt"))
        assertFalse(WhiteOrder.russianSource("https://raw.githubusercontent.com/a/b/main/c.txt"))
        assertTrue(WhiteOrder.russianHost("vpn.example.ru"))
        assertFalse(WhiteOrder.russianHost("example.com"))
    }

    @Test fun earlySignAfterOneHundredFiftyFailuresWithoutAnyOpenTcp() {
        assertFalse(EarlySign.shouldProbe(149, 0, false))
        assertTrue(EarlySign.shouldProbe(150, 0, false))
        assertFalse(EarlySign.shouldProbe(150, 1, false)) // хоть один TCP открылся — это не оно
        assertFalse(EarlySign.shouldProbe(300, 0, true)) // одна проба за поиск
        assertTrue(EarlySign.foreignBlocked(1))
        assertFalse(EarlySign.foreignBlocked(0))
    }

    @Test fun narrowRetryAfterEarlyFallThenBackToBackoff() {
        val p = NarrowPlan.afterEmpty(white = true, fellEarly = true, wasNarrow = false, backoffMs = 360_000L)
        assertEquals(75_000L, p.delayMs); assertTrue(p.nextNarrow); assertFalse(p.growBackoff)
        val q = NarrowPlan.afterEmpty(true, true, wasNarrow = true, backoffMs = 360_000L)
        assertEquals(360_000L, q.delayMs); assertFalse(q.nextNarrow); assertTrue(q.growBackoff)
        val b = NarrowPlan.afterEmpty(white = false, fellEarly = true, wasNarrow = false, backoffMs = 30_000L) // чёрные не меняются
        assertEquals(30_000L, b.delayMs); assertFalse(b.nextNarrow)
        assertTrue(NarrowPlan.NARROW_DELAY_MS in 60_000L..90_000L)
    }

    @Test fun deadWaitChecksOncePerMinute() {
        assertTrue(DeadWait.active(true, 1_000_000L, 900_000L))
        assertFalse(DeadWait.active(false, 1_000_000L, 900_000L))
        assertFalse(DeadWait.active(true, 1_000_000L, 1_000_000L))
        assertTrue(DeadWait.skipCheck(false, 100L, 60_100L))
        assertFalse(DeadWait.skipCheck(true, 100L, 60_100L))
        assertFalse(DeadWait.skipCheck(false, 60_100L, 60_100L))
    }

    @Test fun recheckAfterSearchWaitsOnMobileScreenOff() {
        assertFalse(SearchRecheck.runNow(mobile = true, screenOn = false))
        assertTrue(SearchRecheck.runNow(true, true))
        assertTrue(SearchRecheck.runNow(false, false))
        assertFalse(SearchRecheck.runDeferred(false, false, true))
        assertFalse(SearchRecheck.runDeferred(true, true, false))
        assertTrue(SearchRecheck.runDeferred(true, false, false)) // Wi-Fi
        assertTrue(SearchRecheck.runDeferred(true, true, true))   // экран включили
    }

    @Test fun dailyMobileLimitDoesNotBlockServerSwitch() {
        assertFalse(BudgetPolicy.blocked(BudgetPolicy.Work.FAILOVER_SEARCH, exhausted = true))
        assertFalse(BudgetPolicy.blocked(BudgetPolicy.Work.NARROW_SEARCH, exhausted = true))
        assertTrue(BudgetPolicy.blocked(BudgetPolicy.Work.RECHECK, true))
        assertTrue(BudgetPolicy.blocked(BudgetPolicy.Work.TARGETS, true))
        assertTrue(BudgetPolicy.blocked(BudgetPolicy.Work.SPEED, true))
        assertFalse(BudgetPolicy.blocked(BudgetPolicy.Work.RECHECK, false))
    }

    @Test fun whiteLineShape() {
        assertEquals("найден за 12 с, из группы 1, проверено 7", WhiteOrder.line(12, 1, 7))
    }
}
