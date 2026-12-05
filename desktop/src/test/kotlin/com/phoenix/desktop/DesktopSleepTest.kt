package com.phoenix.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class DesktopSleepTest {
    private val sig = "/org/freedesktop/login1: org.freedesktop.login1.Manager.PrepareForSleep"

    @Test fun parsesBothFormsOfPrepareForSleep() {
        assertEquals(SleepEvent.SLEEP, SleepParse.parse("$sig (true,)"))
        assertEquals(SleepEvent.WAKE, SleepParse.parse("$sig (false,)"))
        assertEquals(SleepEvent.SLEEP, SleepParse.parse("$sig (true,)\r"))
        assertEquals(SleepEvent.WAKE, SleepParse.parse("$sig  ( false , )"))
    }

    @Test fun ignoresOtherSignalsAndGarbage() {
        assertNull(SleepParse.parse("/org/freedesktop/login1: org.freedesktop.login1.Manager.SessionNew ('3', objectpath '/org/freedesktop/login1/session/_33')"))
        assertNull(SleepParse.parse("/org/freedesktop/login1: org.freedesktop.login1.Manager.SessionRemoved ('3', objectpath '/x')"))
        assertNull(SleepParse.parse("/org/freedesktop/login1: org.freedesktop.login1.Manager.PrepareForShutdown (true,)"))
        assertNull(SleepParse.parse("/org/freedesktop/login1: org.freedesktop.DBus.Properties.PropertiesChanged ('org.freedesktop.login1.Manager', {'IdleHint': <true>}, @as [])"))
        assertNull(SleepParse.parse("Monitoring signals on object /org/freedesktop/login1 owned by org.freedesktop.login1"))
        assertNull(SleepParse.parse("The name org.freedesktop.login1 is owned by :1.5"))
        assertNull(SleepParse.parse("$sig ()"))
        assertNull(SleepParse.parse("$sig (maybe,)"))
        assertNull(SleepParse.parse(""))
        assertNull(SleepParse.parse("ошибка: нет связи"))
    }

    @Test fun wakeLineAndDelays() {
        assertEquals("SLEEP: проснулся после 42 мин", SleepParse.wakeLine(42 * 60_000L + 5_000))
        assertEquals("SLEEP: проснулся после сна меньше минуты", SleepParse.wakeLine(20_000))
        assertTrue(SleepParse.wakeLine(-1).startsWith("SLEEP: проснулся"))
        // сети нет: смотрим каждую секунду; сеть есть: ждём 3 с; не позже 60 с после пробуждения
        assertEquals(1_000L, SleepParse.wakeDelayMs(0, false))
        assertEquals(3_000L, SleepParse.wakeDelayMs(5_000, true))
        assertEquals(2_000L, SleepParse.wakeDelayMs(58_000, true))
        assertEquals(500L, SleepParse.wakeDelayMs(59_500, false))
        assertEquals(0L, SleepParse.wakeDelayMs(60_000, true))
        assertEquals(0L, SleepParse.wakeDelayMs(90_000, false))
    }

    @Test fun trackerNamesSleepLengthAndIgnoresRepeats() {
        var now = 1_000L
        val t = SleepTracker { now }
        assertEquals(SleepStep.Slept, t.feed("$sig (true,)"))
        assertNull(t.feed("$sig (true,)"))
        assertNull(t.feed("не про сон"))
        now += 125_000
        assertEquals(SleepStep.Woke(125_000), t.feed("$sig (false,)"))
        assertEquals(SleepStep.Woke(-1), t.feed("$sig (false,)")) // пробуждение без «сна»: длительность неизвестна
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Test fun listenerReportsSleepAndWakeFromProcess() {
        val prev = LinuxSleep.starter; val prevR = LinuxSleep.restartMs
        val sleeps = CopyOnWriteArrayList<String>(); val wakes = CopyOnWriteArrayList<Long>(); val log = CopyOnWriteArrayList<String>()
        var launched = 0
        LinuxSleep.restartMs = 50
        LinuxSleep.starter = {
            launched++
            ProcessBuilder("sh", "-c", "printf '%s\\n' 'Monitoring signals on object /org/freedesktop/login1' '$sig (true,)' '$sig (false,)'; sleep 4").start()
        }
        val sc = scope()
        try {
            val job = LinuxSleep.watch(sc, { log += it }, { sleeps += "s" }, { wakes += it })
            assertNotNull(job)
            val end = System.currentTimeMillis() + 5_000
            while ((sleeps.isEmpty() || wakes.isEmpty()) && System.currentTimeMillis() < end) Thread.sleep(20)
            assertEquals(1, sleeps.size)
            assertEquals(1, wakes.size)
            assertTrue(wakes[0] >= 0)
            assertTrue(log.isEmpty())
        } finally {
            sc.cancel(); LinuxSleep.starter = prev; LinuxSleep.restartMs = prevR
        }
    }

    @Test fun noGdbusGivesOneLogLineAndNoJob() {
        val prev = LinuxSleep.starter
        val log = ArrayList<String>()
        LinuxSleep.starter = { null }
        try {
            val sc = scope()
            assertNull(LinuxSleep.watch(sc, { log += it }, { }, { }))
            sc.cancel()
            assertEquals(1, log.size)
            assertTrue(log[0].startsWith("SLEEP: gdbus не найден"))
        } finally {
            LinuxSleep.starter = prev
        }
    }

    @Test fun listenerThatDiesAtOnceIsSwitchedOffWithOneLine() {
        val prev = LinuxSleep.starter; val prevR = LinuxSleep.restartMs
        val log = CopyOnWriteArrayList<String>()
        var launched = 0
        LinuxSleep.restartMs = 20
        LinuxSleep.starter = { launched++; ProcessBuilder("sh", "-c", "exit 1").start() }
        val sc = scope()
        try {
            val job = LinuxSleep.watch(sc, { log += it }, { }, { })!!
            runBlocking { kotlinx.coroutines.withTimeout(5_000) { job.join() } }
            assertEquals(1, log.size)
            assertTrue(log[0].contains("не слежу"))
            assertEquals(3, launched)
        } finally {
            sc.cancel(); LinuxSleep.starter = prev; LinuxSleep.restartMs = prevR
        }
    }
}
