package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 38: перепроверка не смешивает режимы; «перелом»; источники с малой долей живых. */
class Step38RecheckTest {
    @Test fun blackRecheckSkipsWhiteOnlyConfigs() {
        val groups = listOf(Mode.BLACKLIST to listOf("b1", "b2"), Mode.WHITELIST to listOf("w1", "w2", "w3"))
        val r = RecheckScope.apply(Mode.BLACKLIST, groups)
        assertEquals(listOf(Mode.BLACKLIST to listOf("b1", "b2")), r.groups)
        assertEquals(3, r.skippedForeign)
    }

    @Test fun whiteRecheckSkipsBlackOnlyConfigs() {
        val groups = listOf(Mode.BLACKLIST to listOf("b1", "b2"), Mode.WHITELIST to listOf("w1"))
        val r = RecheckScope.apply(Mode.WHITELIST, groups)
        assertEquals(listOf(Mode.WHITELIST to listOf("w1")), r.groups)
        assertEquals(2, r.skippedForeign)
    }

    @Test fun configFromBothModesIsCheckedInEach() {
        val groups = listOf(Mode.BLACKLIST to listOf("both", "b"), Mode.WHITELIST to listOf("both", "w"))
        assertTrue(RecheckScope.apply(Mode.BLACKLIST, groups).groups.single().second.contains("both"))
        assertTrue(RecheckScope.apply(Mode.WHITELIST, groups).groups.single().second.contains("both"))
    }

    @Test fun logLineNamesModeCountAndSkipped() {
        assertEquals("режим Чёрные списки, конфигов 120 (белых 40 пропущено)", RecheckScope.line(Mode.BLACKLIST, 120, 40))
        assertEquals("режим Белые списки, конфигов 7 (чёрных 90 пропущено)", RecheckScope.line(Mode.WHITELIST, 7, 90))
    }

    @Test fun breakNeedsFindsToFallAndEnoughAlive() {
        // 300 проверено в окне, найден 0 (< 1 на 100), живых 60 — перелом
        assertTrue(RecheckBreak.decide(600, 60, 300, 60, 0))
        // 300 проверено, найдено 2 (< 1 на 100) — перелом; найдено 3 (1 на 100) — нет
        assertTrue(RecheckBreak.decide(600, 62, 300, 60, 0))
        assertFalse(RecheckBreak.decide(600, 63, 300, 60, 0))
        // живых мало — рано
        assertFalse(RecheckBreak.decide(600, 49, 300, 49, 0))
        // окно ещё не набралось
        assertFalse(RecheckBreak.decide(450, 60, 300, 60, 0))
    }

    @Test fun breakHappensOncePerRound() {
        assertTrue(RecheckBreak.decide(600, 60, 300, 60, 0))
        assertFalse(RecheckBreak.decide(600, 60, 300, 60, RecheckBreak.MAX_PER_ROUND))
    }

    @Test fun firstRunWaitsThirtySecondsOtherwiseNot() {
        assertEquals(30_000L, RecheckBreak.waitMs(true))
        assertEquals(0L, RecheckBreak.waitMs(false))
    }

    @Test fun sourceMarkedAfterThreeLowRoundsInARow() {
        var s = emptyMap<String, Int>()
        val low = mapOf("u" to (1 to 100)) // 1 % живых
        repeat(2) { s = LowShare.update(s, low) }
        assertTrue(LowShare.flagged(s).isEmpty())
        s = LowShare.update(s, low)
        assertEquals(setOf("u"), LowShare.flagged(s))
    }

    @Test fun markRemovedWhenShareRisesAboveThreePercent() {
        var s = mapOf("u" to 3)
        s = LowShare.update(s, mapOf("u" to (10 to 100)))
        assertTrue(LowShare.flagged(s).isEmpty())
        assertFalse(s.containsKey("u"))
    }

    @Test fun tooFewCheckedKeepsSeries() {
        val s = LowShare.update(mapOf("u" to 2), mapOf("u" to (0 to 5)))
        assertEquals(2, s["u"])
    }

    @Test fun lowIdsExcludeConfigsAlsoInGoodSources() {
        val members = mapOf("bad" to setOf("1", "2"), "good" to setOf("2", "3"))
        assertEquals(setOf("1"), LowShare.lowIds(members, setOf("bad")))
    }

    @Test fun reorderPutsLowAtTheEndKeepingOrder() {
        val out = LowShare.reorder(listOf("a", "b", "c", "d"), setOf("a", "c")) { it }
        assertEquals(listOf("b", "d", "a", "c"), out)
        assertEquals(listOf("a", "b"), LowShare.reorder(listOf("a", "b"), emptySet()) { it })
    }

    @Test fun streakFileRoundTrips() {
        val m = mapOf("https://x.org/a" to 2, "https://y.org/b" to 3)
        assertEquals(m, LowShare.decode(LowShare.encode(m)))
    }
}
