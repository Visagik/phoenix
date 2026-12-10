package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Шаг 39: запас на цель, витринные сервисы, значки, страна выхода, мелочи. */
class Step39Test {
    private fun target(servers: List<String> = emptyList(), verifiedAt: String = "", policy: Policy = Policy.DEFAULT, id: String = "t1", url: String = "https://x.org/") =
        Target(id, TargetKind.APP, "pkg.$id", "Цель $id", url, policy, servers, verifiedAt)

    private val alive80 = (1..80).map { "c$it" }

    @Test fun saturatedTargetIsSkipped() {
        val p = TargetQuota.plan(target(listOf("a"), "2026-12-05"), 10, alive80)
        assertEquals(TargetQuota.Action.SKIP, p.action)
        assertTrue(p.toCheck.isEmpty())
        assertEquals(TargetQuota.Action.SKIP, TargetQuota.plan(target(listOf("a"), "d"), 14, alive80).action)
        assertEquals("TARGET: Telegram — насыщена (10), пропуск", TargetQuota.line("Telegram", p.copy(fresh = 10)).replace("Цель t1", "Telegram"))
    }

    @Test fun lowTargetChecksCandidatesUntilTen() {
        val p = TargetQuota.plan(target(listOf("a"), "2026-12-04"), 2, alive80.take(25))
        assertEquals(TargetQuota.Action.CHECK, p.action)
        assertEquals(25, p.toCheck.size)
        assertEquals("TARGET: YouTube — запас 2, проверяю 25", TargetQuota.line("YouTube", p))
    }

    @Test fun reserveFiveToNineIsEnough() {
        listOf(5, 7, 9).forEach { assertEquals(TargetQuota.Action.ENOUGH, TargetQuota.plan(target(listOf("a"), "d"), it, alive80).action) }
        assertEquals(TargetQuota.Action.CHECK, TargetQuota.plan(target(listOf("a"), "d"), 4, alive80).action)
    }

    @Test fun newTargetChecksBestFiftyOnly() {
        val t = target()
        assertTrue(TargetQuota.isNew(t))
        val p = TargetQuota.plan(t, 0, alive80)
        assertEquals(TargetQuota.Action.CHECK_NEW, p.action)
        assertEquals(TargetQuota.NEW_MAX, p.toCheck.size)
        assertEquals(alive80.take(50), p.toCheck) // лучшие по рейтингу — первые
        assertTrue(TargetQuota.NEW_MIN <= p.toCheck.size)
        assertEquals(12, TargetQuota.plan(t, 0, alive80.take(12)).toCheck.size)
        assertFalse(TargetQuota.isNew(target(listOf("a"))))
    }

    @Test fun noAliveMeansNothingToCheck() {
        val p = TargetQuota.plan(target(), 0, emptyList<String>())
        assertEquals(TargetQuota.Action.NO_ALIVE, p.action)
        assertTrue(p.toCheck.isEmpty())
        // насыщенность важнее: нечего проверять, но и не нужно
        assertEquals(TargetQuota.Action.SKIP, TargetQuota.plan(target(listOf("a"), "d"), 10, emptyList<String>()).action)
    }

    @Test fun freshMeansWithin24HoursAliveAndServiceOpened() {
        val now = 2_000_000_000_000L
        val ok = CheckResult("2026-12-05", 120, mapOf("t1" to 300L), atMs = now - 3_600_000L)
        assertTrue(TargetQuota.freshOk(ok, "t1", now))
        assertFalse(TargetQuota.freshOk(ok.copy(atMs = now - Freshness.TTL_MS - 1), "t1", now))
        assertFalse(TargetQuota.freshOk(CheckResult("2026-12-05", -1, emptyMap(), atMs = now), "t1", now))
        assertFalse(TargetQuota.freshOk(CheckResult("2026-12-05", 120, mapOf("t1" to -1L), atMs = now), "t1", now))
        assertTrue(TargetQuota.freshOk(ok, null, now))
        assertFalse(TargetQuota.freshOk(null, null, now))
    }

    private fun svc(id: String) = CheckService(id, "Сервис $id", "https://$id.org/", id.take(2).uppercase(), "")

    @Test fun showcaseTakesFirstTwoServices() {
        assertEquals(listOf("a", "b"), ServiceShowcase.pick(listOf(svc("a"), svc("b"), svc("c"))).map { it.id })
        assertEquals(listOf("a"), ServiceShowcase.pick(listOf(svc("a"))).map { it.id })
    }

    @Test fun badgesAreOnlyTargetServices() {
        val selected = listOf(svc("a"), svc("b"), svc("old"))
        val targets = listOf(target(id = "a", url = "https://a.org/"), target(id = "b", url = "https://b.org/"))
        val check = CheckResult("2026-12-05", 100, mapOf("a" to 10L, "b" to 20L, "old" to 5L))
        assertEquals(listOf("a", "b"), ServiceShowcase.shown(selected, targets, check, selected).map { it.id })
    }

    @Test fun wholeVpnTargetShowsAllCheckedServices() {
        val known = listOf(svc("a"), svc("b"), svc("x"), svc("y"))
        val targets = listOf(target(id = "a", url = "https://a.org/", policy = Policy.SWITCH))
        val check = CheckResult("2026-12-05", 100, mapOf("a" to 10L, "x" to 20L, "y" to -1L))
        assertEquals(listOf("a", "x", "y"), ServiceShowcase.shown(listOf(svc("a")), targets, check, known).map { it.id })
        // без результатов проверки добавлять нечего
        assertEquals(listOf("a"), ServiceShowcase.shown(listOf(svc("a")), targets, null, known).map { it.id })
    }

    @Test fun noTargetsKeepsSelection() {
        val sel = listOf(svc("a"), svc("b"))
        assertEquals(sel, ServiceShowcase.shown(sel, emptyList(), null, sel))
    }

    @Test fun regionIsRememberedByExitCountryNotServerCountry() {
        val now = 1_000_000L
        // сервер «на Кипре», выход NL: запоминается NL
        val m = RegionMemory.add(emptyMap(), "https://notebooklm.google.com/", "nl", now)
        assertTrue(RegionMemory.blocked(m, "https://notebooklm.google.com/x", "NL", now + 1000))
        assertFalse(RegionMemory.blocked(m, "https://notebooklm.google.com/", "CY", now + 1000)) // страна сервера не при чём
        assertFalse(RegionMemory.blocked(m, "https://youtube.com/", "NL", now + 1000)) // другой сайт
        assertFalse(RegionMemory.blocked(m, "https://notebooklm.google.com/", null, now))
    }

    @Test fun regionMemoryExpiresAfterADay() {
        val m = RegionMemory.add(emptyMap(), "https://a.org/", "NL", 0L)
        assertTrue(RegionMemory.blocked(m, "https://www.a.org/", "NL", RegionMemory.TTL_MS))
        assertFalse(RegionMemory.blocked(m, "https://a.org/", "NL", RegionMemory.TTL_MS + 1))
        assertTrue(RegionMemory.add(m, "https://b.org/", "DE", RegionMemory.TTL_MS + 5).keys.none { it.startsWith("a.org") })
    }

    @Test fun regionMemoryRoundTrips() {
        val m = mapOf("a.org|NL" to 5L, "b.org|DE" to 9L)
        assertEquals(m, RegionMemory.decode(RegionMemory.encode(m)))
    }

    @Test fun atMostTwoAutoSwapsPerFifteenMinutes() {
        val g = AutoVetoGate()
        assertTrue(g.allow(0)); assertTrue(g.allow(60_000))
        assertFalse(g.allow(120_000))
        assertTrue(g.allow(16 * 60_000L)) // окно прошло
        g.reset()
        assertTrue(g.allow(16 * 60_000L + 1)); assertTrue(g.allow(16 * 60_000L + 2))
        assertFalse(g.allow(16 * 60_000L + 3))
    }

    @Test fun zeroPssIsNotShownAsZero() {
        assertEquals("PSS н/д", MemText.pss(0))
        assertEquals("PSS н/д", MemText.pss(-5))
        assertEquals("всего PSS 150 МБ", MemText.pss(150 * 1024L))
    }

    @Test fun secondRecheckLineHiddenUntilFirstResults() {
        assertEquals("", RecheckSummary.text(true, 0, "553 · живых 0"))
        assertEquals("553 · живых 3", RecheckSummary.text(true, 7, "553 · живых 3"))
        assertEquals("553 · живых 0", RecheckSummary.text(false, 0, "553 · живых 0")) // без перепроверки строка нужна всегда
    }

    @Test fun whiteEmptyWarningUsesNumbersNotText() {
        val h = WhiteReserve.WARN_GAP_MS
        val done = RecheckOutcome(Mode.WHITELIST, 120, 0, interrupted = false)
        assertTrue(WhiteEmpty.shouldWarn(done, 0L, 10_000L))
        assertFalse(WhiteEmpty.shouldWarn(done.copy(interrupted = true), 0L, 10_000L)) // прервана: «живых 0» ничего не значит
        assertFalse(WhiteEmpty.shouldWarn(done.copy(alive = 3), 0L, 10_000L))
        assertFalse(WhiteEmpty.shouldWarn(done, 10_000L, 10_000L + h - 1))
        assertTrue(WhiteEmpty.shouldWarn(done, 10_000L, 10_000L + h))
        assertFalse(WhiteEmpty.shouldWarn(done.copy(mode = Mode.BLACKLIST), 0L, 10_000L))
        assertTrue(WhiteEmpty.shouldWarn(RecheckOutcome(Mode.WHITELIST, 0, 0, false), 0L, 1L)) // конфигов нет вовсе
    }
}
