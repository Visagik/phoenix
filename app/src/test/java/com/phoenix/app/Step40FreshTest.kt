package com.phoenix.app

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 40, п. 3: свежесть по времени (≤ 24 ч), переход через полночь. */
class Step40FreshTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test fun checkedAtEveningIsStillFreshAfterMidnight() {
        val r = CheckResult("2026-12-05", 100, mapOf("t" to 200L), atMs = ms(2026, 12, 5, 21, 0))
        assertTrue(Freshness.isFresh(r, ms(2026, 12, 6, 1, 38), zone)) // 01:38 — как в журнале: запас не обнуляется
        assertTrue(Freshness.isFresh(r, ms(2026, 12, 6, 20, 59), zone))
        assertFalse(Freshness.isFresh(r, ms(2026, 12, 6, 21, 1), zone))
    }

    @Test fun oldRecordWithDateOnlyIsReadAsNoon() {
        val r = CheckResult("2026-12-05", 100, mapOf("t" to 200L))
        assertEquals(ms(2026, 12, 5, 12, 0), Freshness.checkedAt(r, zone))
        assertTrue(Freshness.isFresh(r, ms(2026, 12, 6, 11, 59), zone))
        assertFalse(Freshness.isFresh(r, ms(2026, 12, 6, 12, 1), zone))
    }

    @Test fun badDateOrFutureIsNotFresh() {
        assertFalse(Freshness.isFresh(CheckResult("мусор", 100, emptyMap()), 1_000L, zone))
        assertFalse(Freshness.isFresh(CheckResult("2026-12-05", 100, emptyMap(), atMs = 5_000L), 1_000L, zone))
    }

    @Test fun stampKeepsTimeWhileResultsAreTheSame() {
        val old = CheckResult("2026-12-05", 100, mapOf("t" to 200L), atMs = 1_000L)
        // только задержка «живого» — свежесть сервисов не продлевается
        assertEquals(1_000L, Freshness.stamp(old, old.copy(baselineMs = 150), 9_000L))
        // другие результаты сервисов — время новое
        assertEquals(9_000L, Freshness.stamp(old, old.copy(services = mapOf("t" to -1L)), 9_000L))
        // нет прежней записи
        assertEquals(9_000L, Freshness.stamp(null, old.copy(atMs = 0L), 9_000L))
        assertEquals(7_000L, Freshness.stamp(null, old.copy(atMs = 7_000L), 9_000L))
    }
}
