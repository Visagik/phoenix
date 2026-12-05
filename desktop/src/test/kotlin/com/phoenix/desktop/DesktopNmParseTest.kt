package com.phoenix.desktop

import com.phoenix.app.WifiId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Образцы вывода `nmcli -t -f … device show` (адреса вымышленные: 192.0.2.0/24, 198.51.100.0/24). */
class DesktopNmParseTest {
    private val lo = "GENERAL.DEVICE:lo\nGENERAL.TYPE:loopback\nGENERAL.STATE:10 (unmanaged)\nGENERAL.METERED:unknown\nIP4.ADDRESS[1]:127.0.0.1/8\nIP4.GATEWAY:\n"
    private val wifi = "GENERAL.DEVICE:wlp3s0\nGENERAL.TYPE:wifi\nGENERAL.STATE:100 (connected)\nGENERAL.METERED:no (guessed)\n" +
        "IP4.ADDRESS[1]:192.0.2.15/24\nIP4.GATEWAY:192.0.2.1\nIP4.DNS[1]:192.0.2.1\nIP4.DNS[2]:198.51.100.53\nIP4.DOMAIN[1]:lan.example\n"
    private val cable = "GENERAL.DEVICE:enp2s0\nGENERAL.TYPE:ethernet\nGENERAL.STATE:100 (connected)\nGENERAL.METERED:no\n" +
        "IP4.ADDRESS[1]:198.51.100.20/24\nIP4.GATEWAY:198.51.100.1\nIP4.DNS[1]:198.51.100.1\n"
    private val usbPhone = "GENERAL.DEVICE:enp0s20f0u2\nGENERAL.TYPE:ethernet\nGENERAL.STATE:100 (connected)\nGENERAL.METERED:yes (guessed)\n" +
        "IP4.ADDRESS[1]:192.0.2.100/24\nIP4.GATEWAY:192.0.2.129\nIP4.DNS[1]:192.0.2.129\n"
    private val gsm = "GENERAL.DEVICE:cdc-wdm0\nGENERAL.TYPE:gsm\nGENERAL.STATE:100 (connected)\nGENERAL.METERED:guess-yes\n" +
        "IP4.ADDRESS[1]:198.51.100.77/30\nIP4.GATEWAY:198.51.100.78\nIP4.DNS[1]:198.51.100.2\n"
    private val tun = "GENERAL.DEVICE:tun0\nGENERAL.TYPE:tun\nGENERAL.STATE:100 (connected (externally))\nGENERAL.METERED:unknown\n" +
        "IP4.ADDRESS[1]:198.51.100.200/24\nIP4.GATEWAY:198.51.100.201\nIP4.DNS[1]:198.51.100.201\n"
    private val wifiDown = "GENERAL.DEVICE:wlp3s0\nGENERAL.TYPE:wifi\nGENERAL.STATE:30 (disconnected)\nGENERAL.METERED:unknown\nIP4.GATEWAY:\n"

    @Test fun wifiGivesKindFingerprintAndPlace() {
        val n = NmParse.parse(lo + wifi)
        assertEquals(NmKind.WIFI, n.kind)
        assertEquals("192.0.2.1", n.gateway)
        assertEquals(listOf("192.0.2.1", "198.51.100.53"), n.dns)
        assertEquals("lan.example", n.domains)
        assertEquals(listOf("192.0.2.0/24"), n.subnets)
        assertFalse(n.metered)
        assertEquals("wifi", NmParse.label(n))
        val id = WifiId.of("192.0.2.1", listOf("192.0.2.1", "198.51.100.53"), "lan.example", listOf("192.0.2.0/24"))
        assertEquals("wifi#$id", NmParse.place(n))
    }

    @Test fun cableIsCableAndBeatsWifi() {
        val n = NmParse.parse(wifi + cable)
        assertEquals(NmKind.ETHERNET, n.kind)
        assertEquals("cable", NmParse.label(n))
        assertEquals("cable", NmParse.place(n))
    }

    @Test fun usbPhoneIsCableMarkedMetered() {
        val n = NmParse.parse(usbPhone)
        assertEquals(NmKind.ETHERNET, n.kind)
        assertTrue(n.metered)
    }

    @Test fun gsmModemIsMobileWithoutOperator() {
        val n = NmParse.parse(lo + gsm)
        assertEquals(NmKind.MOBILE, n.kind)
        assertNull(n.operator)
        assertTrue(n.metered)
        assertEquals("mobile:?", NmParse.label(n))
    }

    @Test fun noNetworkGivesNone() {
        assertEquals(NmKind.NONE, NmParse.parse(lo + wifiDown).kind)
        assertEquals(NmKind.NONE, NmParse.parse("").kind)
        assertEquals("none", NmParse.label(NmNet.NONE))
    }

    @Test fun vpnOverWifiIsStillWifi() {
        val n = NmParse.parse(tun + wifi)
        assertEquals(NmKind.WIFI, n.kind)
        assertEquals("192.0.2.1", n.gateway)
        assertEquals(NmKind.NONE, NmParse.parse(tun).kind)
    }

    @Test fun escapesAndMeteredWords() {
        assertEquals("a:b\\c", NmParse.unescape("a\\:b\\\\c"))
        assertEquals("IP4.DNS" to "x", NmParse.splitLine("IP4.DNS[2]:x"))
        assertTrue(NmParse.isMetered("yes")); assertTrue(NmParse.isMetered("guess-yes")); assertTrue(NmParse.isMetered("yes (guessed)"))
        assertFalse(NmParse.isMetered("no (guessed)")); assertFalse(NmParse.isMetered("unknown")); assertFalse(NmParse.isMetered(""))
    }

    @Test fun differentWifiNetworksGiveDifferentPlaces() {
        val other = wifi.replace("192.0.2.1", "198.51.100.1").replace("192.0.2.15/24", "198.51.100.15/24")
        assertFalse(NmParse.place(NmParse.parse(wifi)) == NmParse.place(NmParse.parse(other)))
    }
}
