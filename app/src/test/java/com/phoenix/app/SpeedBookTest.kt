package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedBookTest {
    private val now = 1_000_000_000_000L
    private fun cand(id: String, host: String = id, mbps: Double = -1.0, alive: Boolean = true) =
        Candidate(link = "vless://u@$host:443?x=1#$id", identity = id, days = 1, mbps = mbps, latencyMs = 100, alive = alive)

    @Test fun bookRoundTripAndSeparateNets() {
        var b = SpeedBook.put(emptyMap(), "a", "Wi-Fi", 8.5, now)
        b = SpeedBook.put(b, "a", "МТС", 1.2, now)
        b = SpeedBook.put(b, "b", "Wi-Fi", 3.0, now - 1000)
        val back = SpeedBook.parse(SpeedBook.encode(b, now))
        assertEquals(3, back.size)
        assertEquals(mapOf("a" to 8.5, "b" to 3.0), SpeedBook.view(back, "Wi-Fi", now))
        assertEquals(mapOf("a" to 1.2), SpeedBook.view(back, "МТС", now))
    }

    @Test fun staleAndForeignNetAreNotKnown() {
        val b = SpeedBook.put(emptyMap(), "a", "Wi-Fi", 5.0, now - SpeedBook.FRESH_MS - 1)
        assertTrue(SpeedBook.view(b, "Wi-Fi", now).isEmpty())
        val old = SpeedBook.put(emptyMap(), "a", "Wi-Fi", 5.0, now - SpeedBook.KEEP_MS - 1)
        assertEquals("", SpeedBook.encode(old, now))
    }

    @Test fun failedMeasureIsRetriedAfterTwoHours() {
        val b = SpeedBook.putAt(emptyMap(), "a", "Wi-Fi", 0.0, now - SpeedBook.FRESH_MS + SpeedBook.RETRY_MS)
        assertEquals(0.0, SpeedBook.view(b, "Wi-Fi", now)["a"]!!, 0.0)
        assertTrue(SpeedBook.view(b, "Wi-Fi", now + SpeedBook.RETRY_MS + 1).isEmpty())
    }

    @Test fun brokenLinesAreSkipped() {
        assertEquals(1, SpeedBook.parse("x\tn\t1.5\t$now\nbad\nq\tn\tabc\t1\n\tn\t2\t3\n").size)
    }

    @Test fun overlayDropsForeignSpeed() {
        val l = SpeedBook.overlay(listOf(cand("a", mbps = 9.0), cand("b", mbps = 2.0), cand("c")), mapOf("b" to 4.0))
        assertEquals(listOf(-1.0, 4.0, -1.0), l.map { it.mbps })
    }

    @Test fun toMeasureTakesTopWithoutFreshSpeedAndOneHostOnce() {
        val r = listOf(cand("a"), cand("b", host = "a"), cand("c"), cand("d"), cand("e"))
        val got = SpeedBook.toMeasure(r, mapOf("c" to 5.0), 10)
        assertEquals(listOf("a", "d", "e"), got.map { it.identity })
        assertEquals(listOf("a"), SpeedBook.toMeasure(r, emptyMap(), 1).map { it.identity })
        assertEquals(listOf("d", "e"), SpeedBook.toMeasure(r, mapOf("c" to 1.0), 5, exclude = setOf("a")).map { it.identity })
    }

    @Test fun toMeasureLooksOnlyAtTopN() {
        val many = (1..40).map { cand("s$it") }
        val known = (1..SpeedBook.TOP_N).associate { "s$it" to 3.0 }
        assertTrue(SpeedBook.toMeasure(many, known, 5).isEmpty())
    }

    @Test fun backgroundOnlyOnCheapNetworkAndIdlePhone() {
        assertTrue(SpeedBook.fillAllowed(unmetered = true, charging = true, screenOn = true, forced = false))
        assertTrue(SpeedBook.fillAllowed(true, false, false, false))
        assertFalse(SpeedBook.fillAllowed(true, false, true, false))
        assertFalse(SpeedBook.fillAllowed(false, true, false, false))
        assertTrue(SpeedBook.fillAllowed(false, false, true, forced = true))
    }

    @Test fun dailyTrafficLimit() {
        assertEquals(5, SpeedBook.allowedCount(5, 0))
        assertEquals(1, SpeedBook.allowedCount(5, SpeedBook.DAY_BYTES - SpeedBook.ONE_BYTES))
        assertEquals(0, SpeedBook.allowedCount(5, SpeedBook.DAY_BYTES))
        assertEquals(0, SpeedBook.allowedCount(5, SpeedBook.DAY_BYTES * 3))
    }

    @Test fun searchPauseGrowsAndResets() {
        assertEquals(0L, SpeedBook.searchPause(0))
        assertEquals(30L * 60_000, SpeedBook.searchPause(1))
        assertEquals(60L * 60_000, SpeedBook.searchPause(2))
        assertEquals(120L * 60_000, SpeedBook.searchPause(7))
    }

    @Test fun knownFasterPicksBestNotCurrentAndNeedsGain() {
        val r = listOf(cand("cur"), cand("a"), cand("b"), cand("c"))
        val known = mapOf("cur" to 0.4, "a" to 0.6, "b" to 3.0, "c" to 2.0)
        assertEquals("b", SpeedBook.knownFaster(r, known, 0.4, 0.5, setOf("cur"))!!.identity)
        assertNull(SpeedBook.knownFaster(r, known, 5.0, 0.5, setOf("cur"))) // быстрее нет: не дёргаем
        assertNull(SpeedBook.knownFaster(r, emptyMap(), 0.4, 0.5, emptySet()))
    }

    @Test fun dayCounterResetsOnNewDate() {
        val d1 = SpeedBook.addBytes(null, "2026-12-10", 100)
        val d2 = SpeedBook.addBytes(d1, "2026-12-10", 50)
        assertEquals(150L, d2.bytes)
        assertEquals(150L, SpeedBook.spentToday(d2, "2026-12-10"))
        assertEquals(0L, SpeedBook.spentToday(d2, "2026-12-11"))
        assertEquals(30L, SpeedBook.addBytes(d2, "2026-12-11", 30).bytes)
        assertEquals(d2, SpeedBook.parseDay(SpeedBook.encodeDay(d2)))
        assertTrue(SpeedBook.dailyDue(d2, "2026-12-10"))
        assertFalse(SpeedBook.dailyDue(d2.copy(logged = true), "2026-12-10"))
        assertTrue(SpeedBook.dailyDue(d2.copy(logged = true), "2026-12-11"))
        assertTrue(SpeedBook.dailyDue(null, "2026-12-10"))
    }

    @Test fun dailyLineHasCountsMedianTopThreeAndTraffic() {
        val sp = mapOf("a" to 8.0, "b" to 2.0, "c" to 4.0, "d" to 1.0)
        val l = SpeedBook.dailyLine(19, sp, mapOf("a" to "РКП"), 3L * 1048576)
        assertTrue(l, l.startsWith("SPEED: живых 19, скорость известна у 4, медиана 3.0 Мбит/с"))
        assertTrue(l, l.contains("[РКП] 8.0") && l.contains("c".let { "] 4.0" }))
        assertFalse(l.contains("1.0,")) // в тройку не входит
        assertTrue(l.endsWith("на замеры ушло 3.0 МБ за сутки"))
        assertTrue(SpeedBook.dailyLine(5, emptyMap(), emptyMap(), 0).contains("известна у 0, медиана —"))
        assertEquals(2.5, SpeedBook.median(listOf(1.0, 2.0, 3.0, 4.0)), 0.0)
    }

    @Test fun rankingPutsKnownSlowBelowUnknownAndFastFirst() {
        val r = Ranking.rank(listOf(cand("slow", mbps = 0.3), cand("unknown"), cand("fast", mbps = 6.0), cand("mid", mbps = 2.0)))
        assertEquals(listOf("fast", "mid", "unknown", "slow"), r.map { it.identity })
    }
}
