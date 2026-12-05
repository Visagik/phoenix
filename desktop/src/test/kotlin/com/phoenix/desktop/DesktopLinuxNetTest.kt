package com.phoenix.desktop

import com.phoenix.app.NetHooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Источник сети без настоящего nmcli: команды подменены (адреса в образцах вымышленные). */
class DesktopLinuxNetTest {
    private val wifi = "GENERAL.DEVICE:wlp3s0\nGENERAL.TYPE:wifi\nGENERAL.STATE:100 (connected)\nGENERAL.METERED:no\nIP4.ADDRESS[1]:192.0.2.15/24\nIP4.GATEWAY:192.0.2.1\nIP4.DNS[1]:192.0.2.1\n"
    private val gsm = "GENERAL.DEVICE:cdc-wdm0\nGENERAL.TYPE:gsm\nGENERAL.STATE:100 (connected)\nGENERAL.METERED:yes\nIP4.ADDRESS[1]:198.51.100.77/30\nIP4.GATEWAY:198.51.100.78\n"
    private val down = "GENERAL.DEVICE:wlp3s0\nGENERAL.TYPE:wifi\nGENERAL.STATE:30 (disconnected)\nIP4.GATEWAY:\n"

    private fun <T> fake(show: () -> String?, hasNmcli: Boolean = true, clockAt: () -> Long, body: (calls: IntArray) -> T): T {
        val calls = IntArray(1)
        val prevRunner = LinuxNet.runner; val prevClock = LinuxNet.clock
        LinuxNet.runner = { cmd ->
            if (cmd.getOrNull(1) == "-v") (if (hasNmcli) "nmcli tool, version 1.x" else null)
            else { calls[0]++; show() }
        }
        LinuxNet.clock = { clockAt() }
        LinuxNet.reset()
        try { return body(calls) } finally { LinuxNet.runner = prevRunner; LinuxNet.clock = prevClock; LinuxNet.reset() }
    }

    @Test fun labelAndPlaceFromNmcli() {
        fake({ wifi }, clockAt = { 0L }) {
            assertEquals("wifi", LinuxNet.label())
            assertTrue(LinuxNet.place().startsWith("wifi#"))
            assertFalse(LinuxNet.isOffline())
            assertFalse(LinuxNet.isMobile())
        }
        fake({ gsm }, clockAt = { 0L }) {
            assertTrue(LinuxNet.isMobile())
            assertEquals("mobile:?", LinuxNet.label())
        }
        fake({ down }, clockAt = { 0L }) {
            assertTrue(LinuxNet.isOffline())
            assertEquals("none", LinuxNet.label())
        }
    }

    @Test fun cacheHoldsForTwoAndAHalfSeconds() {
        var now = 1_000L
        fake({ wifi }, clockAt = { now }) { calls ->
            LinuxNet.label(); LinuxNet.place(); LinuxNet.isOffline()
            assertEquals(1, calls[0])
            now += 2_000; LinuxNet.label()
            assertEquals(1, calls[0])
            now += 600; LinuxNet.label()
            assertEquals(2, calls[0])
            LinuxNet.net(force = true)
            assertEquals(3, calls[0])
        }
    }

    @Test fun withoutNmcliKeepsLinuxLabelAndNeverOffline() {
        fake({ wifi }, hasNmcli = false, clockAt = { 0L }) { calls ->
            assertEquals("linux", LinuxNet.label())
            assertEquals("linux", LinuxNet.place())
            assertFalse(LinuxNet.isOffline())
            assertFalse(LinuxNet.isMobile())
            assertEquals(0, calls[0])
        }
    }

    @Test fun failedReadKeepsLastKnownNetwork() {
        var answer: String? = wifi
        var now = 0L
        fake({ answer }, clockAt = { now }) {
            assertEquals("wifi", LinuxNet.label())
            answer = null; now += 10_000
            assertEquals("wifi", LinuxNet.label())
        }
    }

    @Test fun installSetsHooksAndLogsOnceWithoutNmcli() {
        val prev = Triple(NetHooks.label, NetHooks.offline, NetHooks.mobile)
        try {
            fake({ down }, clockAt = { 0L }) {
                val log = ArrayList<String>()
                LinuxNet.install { log += it }
                assertTrue(log.isEmpty())
                assertEquals("none", NetHooks.label())
                assertTrue(NetHooks.offline())
                assertFalse(NetHooks.mobile())
            }
            fake({ wifi }, hasNmcli = false, clockAt = { 0L }) {
                val log = ArrayList<String>()
                LinuxNet.install { log += it }
                assertEquals(1, log.size)
                assertTrue(log[0].startsWith("NET: nmcli не найден"))
                assertEquals("linux", NetHooks.label())
            }
        } finally {
            NetHooks.label = prev.first; NetHooks.offline = prev.second; NetHooks.mobile = prev.third
        }
    }

    @Test fun changeLineMatchesPhoneFormat() {
        assertEquals("NET: сеть сменилась: wifi#a1b2c3 → cable (лимитная: нет)", LinuxNet.changeLine("wifi#a1b2c3", "cable", false))
        assertEquals("NET: сеть сменилась: ? → mobile:? (лимитная: да)", LinuxNet.changeLine("", "mobile:?", true))
    }
}
