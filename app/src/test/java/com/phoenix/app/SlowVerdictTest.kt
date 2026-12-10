package com.phoenix.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowVerdictTest {
    private fun o(id: String, mbps: Double) = SlowVerdict.Option("vless://$id", id, mbps)

    @Test fun slowNetworkByTypeDoesNotSwitch() {
        // 2G/слабая 3G: система оценивает сеть в 1 Мбит/с — сервер ни при чём, даже если есть «быстрый» в истории
        val r = SlowVerdict.decide(linkKbps = 1_000, currentMbps = 0.5, options = listOf(o("a", 30.0)), minMbps = 3.0)
        assertEquals(SlowVerdict.Kind.SLOW_NETWORK, r.kind)
        assertNull(r.target)
    }

    @Test fun slowServersOnFastNetworkAreNotSlowNetwork() {
        // шаг 40: оценка Android высокая (60 Мбит/с), а все замеренные серверы медленные — это не «медленная сеть»
        val r = SlowVerdict.decide(60_000, 0.8, listOf(o("a", 1.2), o("b", 1.0), o("c", 0.9)), 3.0)
        assertEquals(SlowVerdict.Kind.NO_FASTER, r.kind)
        val r2 = SlowVerdict.decide(32_514, 1.0, listOf(o("a", 1.2), o("b", 1.0), o("c", 0.9), o("d", 1.1), o("e", 0.7)), 3.0)
        assertEquals(SlowVerdict.Kind.NO_FASTER, r2.kind)
    }

    @Test fun directMeasureWithoutVpnDecidesSlowNetwork() {
        val r = SlowVerdict.decide(60_000, 0.8, listOf(o("a", 1.2)), 3.0, directMbps = 0.9)
        assertEquals(SlowVerdict.Kind.SLOW_NETWORK, r.kind)
        // быстрый прямой замер — сеть ни при чём
        assertEquals(SlowVerdict.Kind.NO_FASTER, SlowVerdict.decide(60_000, 0.8, listOf(o("a", 1.2)), 3.0, directMbps = 40.0).kind)
    }

    @Test fun nothingMeasuredPlansQuickMeasure() {
        assertEquals(4, SlowVerdict.measurePlan(0, 20))
        assertEquals(2, SlowVerdict.measurePlan(0, 2))
        assertEquals(0, SlowVerdict.measurePlan(0, 0))
        assertEquals(0, SlowVerdict.measurePlan(3, 20)) // замеры уже есть
        assertTrue(SlowVerdict.MEASURE_COUNT in 3..5)
    }

    @Test fun fastNetworkSwitchesToFastestMeasured() {
        val r = SlowVerdict.decide(100_000, 2.5, listOf(o("a", 12.0), o("b", 30.0), o("c", 6.0)), 3.0)
        assertEquals(SlowVerdict.Kind.SWITCH, r.kind)
        assertEquals("b", r.target?.identity)
    }

    @Test fun notNoticeablyFasterMeansNoSwitch() {
        // 4 против 5 Мбит/с — меньше полуторного выигрыша: перезапуск ядра не стоит того
        val r = SlowVerdict.decide(100_000, 4.0, listOf(o("a", 5.0)), 3.0)
        assertEquals(SlowVerdict.Kind.NO_FASTER, r.kind)
        assertNull(r.target)
    }

    @Test fun nothingMeasuredGivesMessage() {
        val r = SlowVerdict.decide(100_000, 2.0, listOf(o("a", -1.0), o("b", -1.0)), 3.0)
        assertEquals(SlowVerdict.Kind.NO_FASTER, r.kind)
        assertTrue(r.text.isNotBlank())
    }

    @Test fun unknownCurrentSpeedStillNeedsMinimum() {
        assertEquals(SlowVerdict.Kind.SWITCH, SlowVerdict.decide(0, -1.0, listOf(o("a", 8.0)), 3.0).kind)
        assertEquals(SlowVerdict.Kind.NO_FASTER, SlowVerdict.decide(0, -1.0, listOf(o("a", 2.5)), 3.0).kind)
    }

    @Test fun unknownLinkEstimateIsNotSlow() {
        // 0 — система ничего не сказала: решаем по данным
        assertEquals(SlowVerdict.Kind.SWITCH, SlowVerdict.decide(0, 2.5, listOf(o("a", 20.0)), 3.0).kind)
    }

    @Test fun markExpires() {
        SlowMarks.clear()
        SlowMarks.mark("id1", "wifi", nowMs = 1_000L, ttlMs = 10_000L)
        assertTrue(SlowMarks.isMarked("id1", "wifi", 5_000L))
        assertFalse(SlowMarks.isMarked("id1", "mobile:мтс", 5_000L)) // другая сеть — метка не действует
        assertFalse(SlowMarks.isMarked("id2", "wifi", 5_000L))
        assertFalse(SlowMarks.isMarked("id1", "wifi", 11_000L)) // истекла
        assertFalse(SlowMarks.isMarked("id1", "wifi", 5_000L)) // и больше не возвращается
    }

    @Test fun defaultMarkLastsFewHours() {
        SlowMarks.clear()
        SlowMarks.mark("x", "wifi", 0L)
        assertTrue(SlowMarks.isMarked("x", "wifi", 3 * 3_600_000L))
        assertFalse(SlowMarks.isMarked("x", "wifi", 5 * 3_600_000L))
    }

    @Test fun slowSmartVerdictSubsAreExplicit() {
        assertEquals(VpnSub.NO_NETWORK, SmartVerdict.sub(SmartVerdict.Kind.NO_NETWORK))
        assertEquals(VpnSub.NO_NETWORK, SmartVerdict.sub(SmartVerdict.Kind.NO_INTERNET))
        assertEquals(VpnSub.SEARCHING, SmartVerdict.sub(SmartVerdict.Kind.SERVER_DEAD))
    }
}
