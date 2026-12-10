package com.phoenix.app

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 38: очередь источников, оба режима, запас белых, «проверенные в белых». */
class Step38CollectTest {
    @Test fun currentModeGoesFirstThenTheOther() {
        assertEquals(listOf(Mode.BLACKLIST, Mode.WHITELIST), CollectPlan.modes(Mode.BLACKLIST, false))
        assertEquals(listOf(Mode.WHITELIST, Mode.BLACKLIST), CollectPlan.modes(Mode.WHITELIST, false))
    }

    @Test fun liteCollectsOnlyCurrent() {
        assertEquals(listOf(Mode.BLACKLIST), CollectPlan.modes(Mode.BLACKLIST, true))
    }

    @Test fun russianHostsComeFirstInWhiteQueueAndOrderIsStable() {
        val urls = listOf(
            "https://raw.githubusercontent.com/a/b/main/x.txt",
            "https://translate.yandex.ru/p",
            "https://example.org/z",
            "https://hub.mos.ru/u/r/raw/1",
            "https://gitverse.ru/u/r/raw/2",
            "https://gitflic.ru/project/u/r/blob/raw",
        )
        val q = CollectPlan.whiteQueue(urls)
        assertEquals(urls.size, q.size)
        assertTrue(q.take(4).all { CollectPlan.isRussianHost(it) })
        assertEquals("https://translate.yandex.ru/p", q[0]) // порядок внутри группы сохраняется
        assertEquals("https://raw.githubusercontent.com/a/b/main/x.txt", q[4])
        assertEquals("https://example.org/z", q[5])
    }

    @Test fun blackQueueIsUntouched() {
        val urls = listOf("https://a.org/1", "https://hub.mos.ru/x")
        assertEquals(urls, CollectPlan.queue(Mode.BLACKLIST, urls))
        assertEquals(listOf("https://hub.mos.ru/x", "https://a.org/1"), CollectPlan.queue(Mode.WHITELIST, urls))
    }

    @Test fun similarHostIsNotRussianHost() {
        assertFalse(CollectPlan.isRussianHost("https://evilhub.mos.ru.example.com/x"))
    }

    @Test fun githubGoesThroughTunnelOnlyInWhiteWhenTunnelUsable() {
        val gh = "https://raw.githubusercontent.com/a/b/main/x.txt"
        assertTrue(CollectPlan.githubViaVpnFirst(Mode.WHITELIST, gh, true))
        assertFalse(CollectPlan.githubViaVpnFirst(Mode.WHITELIST, gh, false))
        assertFalse(CollectPlan.githubViaVpnFirst(Mode.BLACKLIST, gh, true))
        assertFalse(CollectPlan.githubViaVpnFirst(Mode.WHITELIST, "https://hub.mos.ru/x", true))
    }

    @Test fun whiteReserveOncePerDayInBlackOnly() {
        val day = WhiteReserve.EVERY_MS
        assertTrue(WhiteReserve.due(Mode.BLACKLIST, false, 0L, 1000L))
        assertFalse(WhiteReserve.due(Mode.BLACKLIST, false, 1000L, 1000L + day - 1))
        assertTrue(WhiteReserve.due(Mode.BLACKLIST, false, 1000L, 1000L + day))
        assertFalse(WhiteReserve.due(Mode.WHITELIST, false, 0L, 1000L))
        assertFalse(WhiteReserve.due(Mode.BLACKLIST, true, 0L, 1000L))
    }

    @Test fun whiteWarningAtMostOncePerHour() {
        val h = WhiteReserve.WARN_GAP_MS
        assertTrue(WhiteReserve.shouldWarn(Mode.WHITELIST, 0, 0L, 5000L))
        assertFalse(WhiteReserve.shouldWarn(Mode.WHITELIST, 0, 5000L, 5000L + h - 1))
        assertTrue(WhiteReserve.shouldWarn(Mode.WHITELIST, 0, 5000L, 5000L + h))
        assertFalse(WhiteReserve.shouldWarn(Mode.WHITELIST, 3, 0L, 5000L))
        assertFalse(WhiteReserve.shouldWarn(Mode.BLACKLIST, 0, 0L, 5000L))
    }

    @Test fun provenMergeKeepsOldAndCapsSize() {
        assertEquals(setOf("a", "b", "c"), WhiteReserve.mergeProven(setOf("a", "b"), listOf("b", "c")))
        val big = (1..WhiteReserve.PROVEN_CAP).map { "k$it" }.toSet()
        val out = WhiteReserve.mergeProven(big, listOf("new"))
        assertEquals(WhiteReserve.PROVEN_CAP, out.size)
        assertTrue("new" in out)
        assertFalse("k1" in out)
    }

    @Test fun provenConfigsSurviveAgeAndDisabledCarry() {
        val today = LocalDate.of(2026, 12, 5)
        val key: (String) -> String = { it.substringBefore('#') }
        val seen = mapOf("vless://old" to today.minusDays(30), "vless://fresh" to today.minusDays(1))
        val lines = listOf("vless://old#a", "vless://fresh#b")
        val out = CarryOver.select(lines, emptySet(), seen, today, 3, key, pinned = { it == "vless://old" }) { true }
        assertEquals(lines, out)
        val noPin = CarryOver.select(lines, emptySet(), seen, today, 3, key) { true }
        assertEquals(listOf("vless://fresh#b"), noPin)
        // перенос выключен (0 дней): проверенный остаётся, остальные нет
        assertEquals(listOf("vless://old#a"), CarryOver.select(lines, emptySet(), seen, today, 0, key, pinned = { it == "vless://old" }) { true })
    }

    @Test fun provenButDeadByChecksIsDropped() {
        val today = LocalDate.of(2026, 12, 5)
        val out = CarryOver.select(listOf("vless://x#a"), emptySet(), emptyMap(), today, 3, { it.substringBefore('#') }, pinned = { true }) { false }
        assertTrue(out.isEmpty())
    }
}
